package lab.modelcore;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * A single entity-scheduler sampler per connection. A Player crossing the boundary
 * is an opaque identity token only. All player reads and sends stay in sample().
 * Each display producer owns its own encoding cache and relative movement baseline.
 */
final class RegionalViewers {
    private static final int MAX_PENDING_IDS=4096;
    final Plugin plugin;
    private final PackPublisher packs;
    private final DisplayPackets wire;
    private final ConcurrentMap<UUID,Connection> connections=new ConcurrentHashMap<>();
    private final ConcurrentMap<Chunk,Integer> interests=new ConcurrentHashMap<>();
    private final ConcurrentMap<Chunk,Set<Connection>> members=new ConcurrentHashMap<>();
    record Stats(int connections,int ids,long rejected,long resets,long failures) {}
    Stats stats() {
        int ids=0;
        for(var c:connections.values()) ids+=c.ids.get();
        return new Stats(connections.size(),ids,rejected.sum(),resets.sum(),failures.sum());
    }
    volatile boolean closed;
    final LongAdder rejected=new LongAdder(),resets=new LongAdder(),failures=new LongAdder();
    RegionalViewers(Plugin plugin,PackPublisher packs,DisplayPackets wire) {
        this.plugin=plugin;
        this.packs=packs;
        this.wire=wire;
    }
    // Never invoke World.equals/hashCode/getUID outside an owning task.
    record Chunk(World world,long key) {
        @Override public int hashCode() { return System.identityHashCode(world)*31+Long.hashCode(key); }
        @Override public boolean equals(Object o) { return o instanceof Chunk c && c.world==world && c.key==key; }
    }
    static final class Interest {
        volatile Set<Chunk> chunks=Set.of();
        volatile boolean closed;
    }
    Interest register() { return new Interest(); }
    // Interest and membership indexes contain identity tokens and numbers only.
    // No scheduler or live entity call is made while updating them.
    void publish(Interest interest,Set<Chunk> chunks) {
        if(interest.chunks.equals(chunks)) return;
        synchronized(interest) {
            if(interest.closed) return;
            replace(interest,chunks);
        }
    }
    private void replace(Interest interest,Set<Chunk> chunks) {
        for(var key:interest.chunks) if(!chunks.contains(key))
            interests.computeIfPresent(key,(ignored,count)->count==1?null:count-1);
        for(var key:chunks) if(!interest.chunks.contains(key)) interests.merge(key,1,Integer::sum);
        interest.chunks=Set.copyOf(chunks);
    }
    void release(Interest interest) {
        synchronized(interest) {
            interest.closed=true;
            replace(interest,Set.of());
        }
    }
    record Snapshot(World world,double x,double y,double z,Set<Chunk> sent,long epoch) {}
    record Message(Chunk chunk,long serial,Object packet) {}
    // One owner writes a stream. One connection consumes. Relative deltas cannot
    // be dropped independently. Overflow requests a destroy and one fresh baseline.
    static final class Stream {
        final Interest interest;
        final Object destroy;
        final World world;
        final long epoch;
        final int ids;
        final ArrayBlockingQueue<Message> pending=new ArrayBlockingQueue<>(4);
        volatile boolean cancel,done;
        long submitted,applied;
        boolean started;
        Chunk last;
        int backoff=1;
        long retry;
        Stream(Interest interest,Object destroy,World world,long epoch,int ids) {
            this.interest=interest;
            this.destroy=destroy;
            this.world=world;
            this.epoch=epoch;
            this.ids=ids;
        }
        boolean active() { return !cancel && !done && !interest.closed; }
        boolean offer(Chunk chunk,Object packet) {
            if(!active()) return false;
            if(pending.offer(new Message(chunk,++submitted,packet))) return true;
            cancel=true;
            return false;
        }
    }
    final class Connection {
        final Player player;
        final UUID id;
        final Set<Stream> streams=ConcurrentHashMap.newKeySet();
        final AtomicInteger ids=new AtomicInteger();
        final AtomicLong epoch=new AtomicLong();
        volatile Snapshot sample;
        volatile ScheduledTask task;
        volatile boolean retired;
        volatile Set<Chunk> indexed=Set.of();
        long tick;
        Connection(Player player) { this.player=player; id=player.getUniqueId(); }
        Stream open(Interest producer,Object destroy,Snapshot view,int count) {
            if(ids.addAndGet(count)>MAX_PENDING_IDS) {
                ids.addAndGet(-count);
                rejected.increment();
                return null;
            }
            var s=new Stream(producer,destroy,view.world,view.epoch,count);
            streams.add(s);
            if(retired || closed || epoch.get()!=view.epoch || producer.closed) s.cancel=true;
            return s;
        }
        void invalidate() {
            epoch.incrementAndGet();
            sample=null;
        }
        synchronized void index(Snapshot next) {
            if(next!=null && (retired || closed || next.epoch!=epoch.get())) next=null;
            var visible=next==null?Set.<Chunk>of():next.sent;
            for(var key:indexed) if(!visible.contains(key)) members.computeIfPresent(key,(ignored,set)->{
                set.remove(this);
                return set.isEmpty()?null:set;
            });
            for(var key:visible) if(!indexed.contains(key)) members.compute(key,(ignored,set)->{
                if(set==null) set=ConcurrentHashMap.newKeySet();
                set.add(this);
                return set;
            });
            indexed=visible;
            sample=next;
        }
        void stop() {
            retired=true;
            index(null);
            var current=task;
            if(current!=null) current.cancel();
        }
        void sample() {
            if(closed || retired || !plugin.isEnabled()) return;
            try {
                RuntimeThreads.requireEntity(player);
                tick++;
                if(interests.isEmpty() && streams.isEmpty()) {
                    if(sample!=null || !indexed.isEmpty()) index(null);
                    return;
                }
                if(!RuntimeThreads.connected(plugin,player)) { retired=true; return; }
                long gen=epoch.get();
                var world=player.getWorld();
                Set<Chunk> sent=new HashSet<>();
                if(packs.ready(player)) for(var chunk:interests.keySet())
                    if(chunk.world==world && player.isChunkSent(chunk.key)) sent.add(chunk);
                if(!sent.isEmpty()) {
                    var at=player.getLocation();
                    index(new Snapshot(world,at.getX(),at.getY(),at.getZ(),Set.copyOf(sent),gen));
                } else index(null);
                for(var stream:streams) drain(stream,world,sent);
            } catch(RuntimeException | LinkageError failure) {
                failures.increment();
                invalidate();
                if(tick%200==1) plugin.getLogger().warning("Viewer sampler failed for "+id+": "+failure);
            }
        }
        private void drain(Stream s,World world,Set<Chunk> sent) {
            if(s.retry>tick || retired || closed) return;
            try {
                if(s.world!=world || s.epoch!=epoch.get()) s.cancel=true;
                for(int budget=4;budget>0 && s.active();budget--) {
                    var message=s.pending.poll();
                    if(message==null) {
                        if(s.last==null || sent.contains(s.last)) return;
                        s.cancel=true;
                        break;
                    }
                    if(message.serial!=s.applied+1 || !sent.contains(message.chunk)
                            || !packs.ready(player) || s.epoch!=epoch.get()) {
                        resets.increment();
                        s.cancel=true;
                        break;
                    }
                    if(retired || closed || !s.active()) return;
                    s.started=true; // A failed network write may have reached the client.
                    wire.send(player,message.packet);
                    s.last=message.chunk;
                    s.applied=message.serial;
                }
                if(s.active()) return;
                if(s.started && world==s.world && !retired && !closed) wire.send(player,s.destroy);
                s.pending.clear();
                streams.remove(s);
                ids.addAndGet(-s.ids);
                s.done=true;
            } catch(RuntimeException | LinkageError failure) {
                failures.increment();
                s.cancel=true;
                s.retry=tick+s.backoff;
                s.backoff=Math.min(40,s.backoff*2);
                if(s.backoff==2) plugin.getLogger().warning("Packet delivery failed for "+id+": "+failure);
            }
        }
    }
    Collection<Connection> online(Chunk key) { return members.getOrDefault(key,Set.of()); }
    void reap() {
        for(var c:connections.values()) if(c.retired && connections.remove(c.id,c)) c.stop();
    }
    void joined(Player player) {
        RuntimeThreads.requireEntity(player);
        if(closed) return;
        var c=new Connection(player);
        var prior=connections.get(c.id);
        if(prior!=null && prior.player==player && !prior.retired) return;
        try {
            c.task=player.getScheduler().runAtFixedRate(plugin,ignored->c.sample(),()->c.retired=true,1,1);
        } catch(IllegalStateException | org.bukkit.plugin.IllegalPluginAccessException error) {
            rejected.increment();
            return;
        }
        if(c.task==null) { rejected.increment(); return; }
        prior=connections.put(c.id,c);
        if(prior!=null) prior.stop();
        if(closed && connections.remove(c.id,c)) c.stop();
    }
    void quit(Player player) {
        var c=connections.get(player.getUniqueId());
        if(c!=null && c.player==player && connections.remove(c.id,c)) c.stop();
    }
    void invalidate(Player player) {
        var c=connections.get(player.getUniqueId());
        if(c!=null && c.player==player) c.invalidate();
    }
    void close() {
        closed=true;
        for(var c:connections.values()) c.stop();
        connections.clear();
        interests.clear();
        members.clear();
    }
}

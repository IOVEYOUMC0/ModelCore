package lab.modelcore;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.IntFunction;
import lab.modelcore.api.NativeDisplay.Reason;
import lab.modelcore.DisplayPackets.State;
import lab.modelcore.NativeDisplays.Band;
import static lab.modelcore.DisplayPackets.*;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;

/** One interest calculation per occupied chunk, shared movement deltas and per-connection poses.
 * All access is on the server thread. The network may retain published packets. */
final class PacketDisplays {
    private final Plugin plugin;
    private final PackPublisher packs;
    private final DisplayPackets wire;
    private final Set<Group> groups=new LinkedHashSet<>();
    private final List<Group> frame=new ArrayList<>();
    // Coalesce adjacent groups with exactly the same audience. A bundle adds two
    // delimiter packets per connection. Never split a model's spawn or update.
    static final int BATCH_LIMIT=2048;
    // Parallel queues retain coalescing across adjacent models with mixed audiences.
    private final Batch normal=new Batch(), distant=new Batch(), held=new Batch();
    private long tick;
    private final Map<World,Map<Long,Audience>> chunks=new IdentityHashMap<>();
    private final Map<Player,Location> locations=new IdentityHashMap<>();
    // Storage limits, never visibility limits. Don't retain large arrays or
    // player references when a busy scene is gone.
    private static final int SHARE_AT=4, REUSE_CHUNKS=256, REUSE_PLAYERS=256;
    private final Audience[] reusable=new Audience[REUSE_CHUNKS];
    private int used;

    private Audience borrow() {
        if(used==reusable.length) return new Audience();
        if(reusable[used]==null) reusable[used]=new Audience();
        return reusable[used++];
    }
    private void release() {
        for(int i=0;i<used;i++) {
            var audience=reusable[i];
            int size=audience.members.size();
            if(size>REUSE_PLAYERS || audience.peak>Math.max(32,4*size)) {
                reusable[i]=null;
                continue;
            }
            audience.peak=Math.max(size,audience.peak);
            audience.members.clear();
            audience.verified=null;
            audience.count=0;
            audience.pointsReady=false;
        }
        used=0;
    }

    // Only the opaque membership label survives a frame. One unrestricted
    // group proves it by comparing its actual connections with this tick's
    // audience. A UUID match alone does not prove connection identity.
    private final class Audience {
        final Map<UUID,Player> members=new HashMap<>();
        Object verified;
        int count,peak;
        boolean pointsReady;
        double[] points=new double[0];

        // Retain per-group nearest distances and resample current positions
        // every tick. Only build a dense list if another group can use it.
        double nearest(Location at) {
            int limit=3*members.size();
            if(!pointsReady) {
                if(points.length<limit) points=new double[limit];
                int index=0;
                for(var viewer:members.values()) {
                    var loc=locations.get(viewer);
                    points[index++]=loc.getX();
                    points[index++]=loc.getY();
                    points[index++]=loc.getZ();
                }
                pointsReady=true;
            }
            double x=at.getX(),y=at.getY(),z=at.getZ(),min=Double.POSITIVE_INFINITY;
            for(int i=0;i<limit;i+=3) {
                double dx=points[i]-x,dy=points[i+1]-y,dz=points[i+2]-z;
                min=Math.min(min,dx*dx+dy*dy+dz*dz);
            }
            return Math.sqrt(min);
        }
    }

    PacketDisplays(Plugin plugin,PackPublisher packs,DisplayPackets wire) {
        this.plugin=plugin;
        this.packs=packs;
        this.wire=wire;
    }

    Group create(Location location,BiConsumer<Group,Reason> lost,Runnable wake) {
        location.checkFinite();
        if(!loaded(location)) throw new IllegalArgumentException("Packet display needs a loaded chunk");
        return new Group(location.clone(),lost,wake);
    }
    static boolean loaded(Location location) {
        return location.getWorld().isChunkLoaded(location.getBlockX()>>4,location.getBlockZ()>>4);
    }
    private Audience audience(Location at) {
        World world=at.getWorld();
        int x=at.getBlockX()>>4,z=at.getBlockZ()>>4;
        long key=(x&0xffffffffL) | ((long)z<<32);
        var byChunk=chunks.computeIfAbsent(world,w->new HashMap<>());
        var result=byChunk.get(key);
        if(result!=null) return result;
        if(!world.isChunkLoaded(x,z)) return null;
        result=borrow();
        for(Player viewer:world.getPlayersSeeingChunk(x,z)) {
            if(!viewer.isOnline() || viewer.getWorld()!=world || !viewer.isChunkSent(key) || !packs.ready(viewer)) continue;
            locations.computeIfAbsent(viewer,p->p.getLocation());
            result.members.put(viewer.getUniqueId(),viewer);
        }
        byChunk.put(key,result);
        return result;
    }
    void begin() {
        tick++;
        retryRemovals(false);
        if(groups.isEmpty()) return;
        for(var group:groups) frame.add(group);
        for(var group:frame) if(!group.closed) try {
            var watching=audience(group.at);
            if(watching==null) group.retire(Reason.PART_LOST);
            else {
                double previous=group.nearest;
                group.observe(watching);
                if(group.wake!=null && (!group.entering.isEmpty() || group.motion!=null &&
                    previous>group.motion.limit && group.nearest<=group.motion.limit)) group.wake.run();
            }
        } catch(RuntimeException | LinkageError e) { group.fail(e); }
    }
    void flush() {
        try {
            for(var group:frame) if(!group.closed) try { group.flush(); }
            catch(RuntimeException | LinkageError e) { group.fail(e); }
            normal.dispatch();
            distant.dispatch();
            held.dispatch();
        } finally {
            normal.clear();
            distant.clear();
            held.clear();
            frame.clear();
            chunks.clear();
            locations.clear();
            release();
            wire.endFrame();
        }
    }
    private final class Batch {
        final ArrayList<Object> pending=new ArrayList<>();
        final List<Player> recipients=new ArrayList<>();
        final List<Group> owners=new ArrayList<>();
        int[] ends=new int[16];
        void append(Group group,Collection<Player> viewers,List<Object> messages) {
            if(!pending.isEmpty() && (pending.size()+messages.size()>BATCH_LIMIT || !sameConnections(viewers)))
                dispatch();
            if(group.closed) return;
            if(pending.isEmpty()) recipients.addAll(viewers);
            // ArrayList.addAll(Collection) materializes an intermediate array
            // for each logical model. Keep the only copy in the reusable batch.
            pending.ensureCapacity(pending.size()+messages.size());
            for(int i=0;i<messages.size();i++) pending.add(messages.get(i));
            if(owners.size()==ends.length) ends=Arrays.copyOf(ends,ends.length*2);
            ends[owners.size()]=pending.size();
            owners.add(group);
        }
        boolean sameConnections(Collection<Player> viewers) {
            if(viewers.size()!=recipients.size()) return false;
            int i=0;
            for(var player:viewers) if(player!=recipients.get(i++)) return false;
            return true;
        }
        void clear() {
            pending.clear();
            recipients.clear();
            owners.clear();
        }
        void dispatch() {
            if(pending.isEmpty()) return;
            try {
                // Encoding another lane may have retired a model. Never send
                // stale deltas or spawns after its destroy packet.
                for(int i=owners.size()-1;i>=0;i--) if(owners.get(i).closed) {
                    pending.subList(i==0?0:ends[i-1],ends[i]).clear();
                    owners.remove(i);
                }
                if(pending.isEmpty()) return;
                Object packet=pending.size()==1 ? pending.getFirst() : wire.bundle(pending);
                for(var viewer:recipients) {
                    try { wire.send(viewer,packet); }
                    catch(RuntimeException | LinkageError error) {
                        // Other connections retain their own valid baselines.
                        plugin.getLogger().warning("Packet display send failed for "+viewer.getUniqueId()+": "+error);
                        for(var owner:owners) owner.drop(viewer,true);
                    }
                }
            } catch(RuntimeException | LinkageError error) {
                for(var owner:owners) owner.fail(error);
            } finally { clear(); }
        }
    }

    // Only failed synchronous writes reach this queue. Keep the immutable remove
    // packet, never the retired group, item stacks, or animation. Retry even if no
    // models remain. A new connection or world has no old client entities.
    private static final int MAX_PENDING_IDS=4096, MAX_RETRIES_PER_TICK=32;
    private final Map<Player,RemovalQueue> removals=new IdentityHashMap<>();
    private static final class RemovalQueue {
        final World world;
        final Map<Object,Integer> packets=new IdentityHashMap<>();
        int ids,backoff=1;
        long due,nextWarning;
        boolean overflow;
        RemovalQueue(World world,long tick) { this.world=world; due=tick+1; }
    }
    private void remove(Player viewer,Object packet,int ids) {
        if(!viewer.isOnline()) return;
        try { wire.send(viewer,packet); }
        catch(RuntimeException | LinkageError error) {
            var queue=removals.get(viewer);
            if(queue==null || queue.world!=viewer.getWorld()) {
                queue=new RemovalQueue(viewer.getWorld(),tick);
                removals.put(viewer,queue);
            }
            if(queue.packets.containsKey(packet)) return;
            if(queue.ids+ids>MAX_PENDING_IDS) {
                if(!queue.overflow) plugin.getLogger().severe("Packet display cleanup queue exhausted for "+
                    viewer.getUniqueId()+". Some displays may remain until the next client world reset.");
                queue.overflow=true;
                return;
            }
            queue.packets.put(packet,ids);
            queue.ids+=ids;
            if(tick>=queue.nextWarning) {
                queue.nextWarning=tick+200;
                plugin.getLogger().warning("Retrying display cleanup for "+viewer.getUniqueId()+": "+error);
            }
        }
    }
    private void retryRemovals(boolean shutdown) {
        if(removals.isEmpty()) return;
        for(var it=removals.entrySet().iterator();it.hasNext();) {
            var entry=it.next();
            var viewer=entry.getKey();
            var queue=entry.getValue();
            if(!viewer.isOnline() || viewer.getWorld()!=queue.world) { it.remove(); continue; }
            if(!shutdown && queue.due>tick) continue;
            int remaining=shutdown ? Integer.MAX_VALUE : MAX_RETRIES_PER_TICK;
            for(var items=queue.packets.entrySet().iterator();items.hasNext() && remaining-- > 0;) {
                var item=items.next();
                try { wire.send(viewer,item.getKey()); }
                catch(RuntimeException | LinkageError error) {
                    queue.backoff=Math.min(40,2*queue.backoff);
                    queue.due=tick+queue.backoff;
                    if(shutdown || tick>=queue.nextWarning) {
                        queue.nextWarning=tick+200;
                        plugin.getLogger().warning("Display cleanup pending for "+viewer.getUniqueId()+
                            " ("+queue.ids+" IDs): "+error);
                    }
                    break;
                }
                queue.ids-=item.getValue();
                items.remove();
                queue.backoff=1;
            }
            if(queue.packets.isEmpty() || shutdown) it.remove();
        }
    }
    void forget(Player viewer,boolean destroy) {
        if(!destroy) removals.remove(viewer);
        for(var group:groups) group.drop(viewer,destroy);
    }
    void unload(World world) {
        for(var group:List.copyOf(groups)) if(group.at.getWorld()==world) group.retire(Reason.PART_LOST);
    }
    void craftEngineDisabled() {
        if(wire instanceof CraftEnginePackets ce) ce.disable();
    }
    void close() {
        for(var group:List.copyOf(groups)) group.retire(Reason.SHUTDOWN);
        retryRemovals(true);
        if(wire instanceof CraftEnginePackets ce)
            plugin.getLogger().info("ModelCore packet submissions: CraftEngine="+ce.submittedPackets()+", Paper fallback="+ce.fallbackPackets());
    }
    int size() { return groups.size(); }

    static long coordinate(double x) { return Math.round(x*4096.0); }
    static byte angle(float angle) { return (byte)Math.floor(angle*256f/360f); }
    static boolean fits(long n) { return n>=Short.MIN_VALUE && n<=Short.MAX_VALUE; }

    private static final int POSE=TRANSFORM|DURATION|START;
    private static int poseDelta(State old,State value) {
        if(old==value) return 0;
        var a=old.transform();
        var b=value.transform();
        int mask=0;
        if(a!=b) {
            if(!a.getTranslation().equals(b.getTranslation())) mask|=TRANSLATION;
            if(!a.getLeftRotation().equals(b.getLeftRotation())) mask|=LEFT;
            if(!a.getScale().equals(b.getScale())) mask|=SCALE;
            if(!a.getRightRotation().equals(b.getRightRotation())) mask|=RIGHT;
        }
        if(mask!=0 && value.duration()>0) mask|=START;
        if(old.duration()!=value.duration()) mask|=DURATION;
        return mask;
    }
    private static State pose(State fields,Transformation transform,int duration) {
        return new State(fields.item(),transform,duration,fields.teleport(),fields.range(),
            fields.width(),fields.height(),fields.brightness());
    }
    // A connection retains a reference to its last immutable pose, never a copy
    // per bone per viewer. Identical updates share encoding and wire packets.
    private static final class Stream {
        State[] sent;
        Band band;
        long due;
        boolean behind;
    }
    private static final class Recipients {
        final List<Player> players=new ArrayList<>();
        State[] from,to;
    }

    final class Group {
        final Location at;
        private final BiConsumer<Group,Reason> lost;
        private final Runnable wake;
        private final List<DisplayPart> parts=new ArrayList<>();
        private final Set<UUID> exceptions=new HashSet<>();
        private final Map<UUID,Player> tracked=new HashMap<>();
        private final List<Player> entering=new ArrayList<>();
        private boolean restricted;
        private Motion motion;
        private Object membership;
        private Object destroy;
        private long x,y,z;
        private byte yaw,pitch;
        private boolean moved;
        boolean closed,dirty;
        double nearest=Double.POSITIVE_INFINITY;

        private Group(Location at,BiConsumer<Group,Reason> lost,Runnable wake) {
            this.at=at;
            this.lost=lost;
            this.wake=wake;
        }
        DisplayPart add(ItemStack item,Transformation transform) {
            var part=new DisplayPart(this,wire.nextId(at.getWorld()),item,transform);
            parts.add(part);
            return part;
        }
        UUID firstId() { return parts.getFirst().getUniqueId(); }
        boolean watching() { return !tracked.isEmpty() || !entering.isEmpty(); }
        void privateAudience() {
            if(destroy!=null) throw new IllegalStateException("Display is already tracked");
            restricted=true;
        }
        void motion(double limit,double margin) {
            if(destroy!=null) throw new IllegalStateException("Display is already tracked");
            motion=new Motion(limit,margin);
        }
        void sample(int farTicks) { sample(farTicks,null); }
        void sample(int farTicks,IntFunction<Transformation> farTarget) {
            if(motion==null) return;
            motion.farTicks=farTicks;
            motion.farTarget=farTarget;
        }
        void syncPose() { if(motion!=null) motion.sync=true; }
        void track() {
            if(parts.isEmpty() || closed || destroy!=null) throw new IllegalStateException("Invalid display group");
            if(motion!=null) motion.init();
            int[] ids=new int[parts.size()];
            for(int i=0;i<ids.length;i++) ids[i]=parts.get(i).wireId;
            destroy=wire.remove(ids);
            groups.add(this);
        }
        boolean move(Location target) {
            target.checkFinite();
            if(!loaded(target)) return false;
            moveLoaded(target);
            return true;
        }
        void moveLoaded(Location target) {
            if(at.getWorld()!=target.getWorld()) {
                clearViewers();
                at.setWorld(target.getWorld());
            }
            at.setX(target.getX()); at.setY(target.getY()); at.setZ(target.getZ());
            at.setYaw(target.getYaw()); at.setPitch(target.getPitch());
            moved=true;
        }
        void visible(Player viewer,boolean show) {
            var id=viewer.getUniqueId();
            if(show==restricted ? exceptions.add(id) : exceptions.remove(id)) membership=null;
            if(!show) drop(viewer,true);
        }
        private boolean excluded(UUID id) { return restricted!=exceptions.contains(id); }
        void drop(Player viewer,boolean destroy) {
            membership=null;
            // A reconnect may reuse the UUID, never the connection's baseline.
            var key=viewer.getUniqueId();
            if(tracked.get(key)==viewer) {
                tracked.remove(key);
                if(motion!=null) motion.streams.remove(viewer);
                if(destroy) removeFrom(viewer);
            }
            for(int i=entering.size()-1;i>=0;i--) if(entering.get(i)==viewer) entering.remove(i);
        }
        private void observe(Audience audience) {
            boolean shared=++audience.count>=SHARE_AT;
            if(shared && membership!=null && membership==audience.verified) {
                nearest=audience.nearest(at);
                return;
            }
            var watching=audience.members;
            var previous=membership;
            membership=null;
            double min=Double.POSITIVE_INFINITY;
            for(var iterator=tracked.entrySet().iterator();iterator.hasNext();) {
                var pair=iterator.next();
                Player viewer=pair.getValue();
                if(watching.get(pair.getKey())!=viewer || excluded(pair.getKey())) {
                    previous=null;
                    iterator.remove();
                    if(motion!=null) motion.streams.remove(viewer);
                    removeFrom(viewer);
                }
            }
            for(var entry:watching.entrySet()) {
                if(excluded(entry.getKey())) continue;
                var viewer=entry.getValue();
                if(!tracked.containsKey(entry.getKey())) {
                    // The replacement may be an entirely different packet group
                    // (e.g. parts -> a single frame display). Keep existing
                    // streams running, but never overlay a stale representation.
                    if(!removals.isEmpty() && removals.containsKey(viewer)) continue;
                    entering.add(viewer);
                }
                min=Math.min(min,locations.get(viewer).distanceSquared(at));
            }
            nearest=Math.sqrt(min);
            // A failed spawn or client reset invokes drop() before the next
            // begin(), invalidating the provisional label for that group.
            if(shared && !restricted && exceptions.isEmpty() && tracked.size()+entering.size()==watching.size()) {
                if(audience.verified==null)
                    audience.verified=previous!=null && entering.isEmpty()?previous:new Object();
                membership=audience.verified;
            }
        }
        private void flush() {
            try { publish(); }
            finally { if(motion!=null) motion.clearFrame(); }
        }
        private void publish() {
            if(entering.isEmpty() && (tracked.isEmpty() || !moved && !dirty &&
                (motion==null || !motion.pending()))) return;
            dirty=false;
            long nextX=coordinate(at.getX()),nextY=coordinate(at.getY()),nextZ=coordinate(at.getZ());
            long dx=nextX-x,dy=nextY-y,dz=nextZ-z;
            byte nextYaw=angle(at.getYaw()),nextPitch=angle(at.getPitch());
            boolean position=moved && (dx!=0 || dy!=0 || dz!=0);
            boolean rotation=moved && (nextYaw!=yaw || nextPitch!=pitch);
            boolean absolute=position && !(fits(dx) && fits(dy) && fits(dz));
            List<Object> changes=null;
            List<Object> spawn=entering.isEmpty()?null:new ArrayList<>(2*parts.size());
            int combined=0;
            for(int i=0;i<parts.size();i++) {
                var part=parts.get(i);
                int mask=part.publish();
                if(motion!=null) {
                    motion.masks[i]=mask;
                    combined|=mask;
                }
                if(spawn!=null) {
                    spawn.add(wire.spawn(part.wireId,part.getUniqueId(),at));
                    spawn.add(wire.metadata(part.wireId,part.snapshot(),DisplayPackets.INITIAL));
                }
                if(tracked.isEmpty() || (mask==0 && !position && !rotation)) continue;
                Object move=absolute ? wire.teleport(part.wireId,at) :
                    position || rotation ? wire.relative(part.wireId,(short)dx,(short)dy,(short)dz,
                        nextYaw,nextPitch,position,rotation) : null;
                if(motion!=null) {
                    motion.moves[i]=move;
                    continue;
                }
                if(changes==null) changes=new ArrayList<>(2*parts.size());
                // Teleport interpolation duration must reach the client before its move.
                if(mask!=0) changes.add(wire.metadata(part.wireId,part.snapshot(),mask));
                if(move!=null) changes.add(move);
            }
            moved=false;
            x=nextX; y=nextY; z=nextZ; yaw=nextYaw; pitch=nextPitch;
            if(motion!=null) motion.publish(combined);
            if(changes!=null) normal.append(this,tracked.values(),changes);
            if(spawn!=null) {
                normal.append(this,entering,spawn);
                if(closed) return;
                for(var viewer:entering) {
                    tracked.put(viewer.getUniqueId(),viewer);
                    if(motion!=null) motion.spawn(viewer);
                }
                entering.clear();
            }
        }
        /** Opt-in Native playback. Movement, item, lighting, culling and explicit
         * controls always reach every tracked connection, including sleepers. */
        private final class Motion {
            final double limit,margin;
            final Map<Player,Stream> streams=new IdentityHashMap<>();
            final List<Recipients> buckets=new ArrayList<>();
            final ArrayList<Object> messages=new ArrayList<>();
            int[] masks;
            Object[] moves;
            State[] current,far;
            int used,farTicks;
            IntFunction<Transformation> farTarget;
            boolean sync,lagged;

            Motion(double limit,double margin) { this.limit=limit; this.margin=margin; }
            void init() {
                masks=new int[parts.size()];
                moves=new Object[parts.size()];
            }
            boolean pending() { return sync || farTicks>0 || lagged && nearest<=limit+margin; }
            void clearFrame() {
                farTarget=null;
                far=null;
                farTicks=0;
                sync=false;
                if(used==0) return;
                Arrays.fill(moves,null);
                for(int i=0;i<used;i++) {
                    var bucket=buckets.get(i);
                    bucket.players.clear();
                    bucket.from=bucket.to=null;
                }
                used=0;
                messages.clear();
            }
            Band band(Player viewer,Band previous) {
                return NativeDisplays.band(locations.get(viewer).distance(at),limit,margin,previous);
            }
            void spawn(Player viewer) {
                var stream=new Stream();
                stream.band=band(viewer,null);
                stream.sent=current;
                streams.put(viewer,stream);
            }
            State[] distantPose() {
                if(far!=null) return far;
                if(farTarget==null) {
                    boolean same=true;
                    for(var value:current) if(value.duration()>0 && value.duration()!=farTicks) { same=false; break; }
                    if(same) return current;
                }
                far=current.clone();
                for(int i=0;i<far.length;i++) {
                    State value=parts.get(i).snapshot();
                    var target=farTarget==null ? value.duration()>0 ? value.transform() : null : farTarget.apply(i);
                    far[i]=target==null ? value : pose(value,target,farTicks);
                }
                return far;
            }
            void route(Player viewer,State[] from,State[] to) {
                for(int i=0;i<used;i++) {
                    var bucket=buckets.get(i);
                    if(bucket.from==from && bucket.to==to) { bucket.players.add(viewer); return; }
                }
                if(used==buckets.size()) buckets.add(new Recipients());
                var bucket=buckets.get(used++);
                bucket.from=from;
                bucket.to=to;
                bucket.players.add(viewer);
            }
            void publish(int combined) {
                State[] previous=current;
                boolean changed=(combined&POSE)!=0;
                if(changed || current==null) {
                    current=new State[parts.size()];
                    for(int i=0;i<current.length;i++) current[i]=parts.get(i).snapshot();
                }
                boolean force=sync || changed && farTicks==0;
                lagged=false;
                for(var viewer:tracked.values()) {
                    var stream=streams.get(viewer);
                    var band=stream.band=band(viewer,stream.band);
                    State[] target=null;
                    if(force) {
                        target=current;
                        stream.due=0;
                    } else if(band==Band.NEAR) {
                        if(farTicks!=0 || stream.behind) target=current;
                        stream.due=0;
                    } else if(band==Band.FAR && tick>=stream.due) {
                        if(farTicks!=0) {
                            target=distantPose();
                            stream.due=tick+farTicks;
                        } else if(stream.behind) target=current;
                    }
                    if(target==null) {
                        // A skipped update is retried even when the next tick has
                        // no dirty part. The comparison uses this viewer's baseline.
                        if(changed) stream.behind=true;
                        lagged|=stream.behind;
                        if((combined&~POSE)!=0 || moves[0]!=null) route(viewer,null,null);
                    } else {
                        route(viewer,stream.sent,target);
                        stream.sent=target;
                        stream.behind=false;
                    }
                }
                for(int j=0;j<used;j++) {
                    var bucket=buckets.get(j);
                    messages.clear();
                    for(int i=0;i<parts.size();i++) {
                        var part=parts.get(i);
                        var value=part.snapshot();
                        int mask=masks[i]&~POSE;
                        if(bucket.to!=null) {
                            if(bucket.to==current && bucket.from==previous) mask|=masks[i]&POSE;
                            else {
                                var target=bucket.to[i];
                                mask|=poseDelta(bucket.from[i],target);
                                if(bucket.to==far && (mask&POSE)!=0) value=target;
                            }
                        }
                        if(mask!=0) messages.add(wire.metadata(part.wireId,value,mask));
                        if(moves[i]!=null) messages.add(moves[i]);
                    }
                    if(!messages.isEmpty()) {
                        Batch batch=bucket.to==null ? held : bucket.to==current ? normal : distant;
                        batch.append(Group.this,bucket.players,messages);
                    }
                }
            }
        }
        private void removeFrom(Player viewer) {
            remove(viewer,destroy,parts.size());
        }
        private void clearViewers() {
            membership=null;
            for(var viewer:tracked.values()) removeFrom(viewer);
            tracked.clear();
            if(motion!=null) motion.streams.clear();
            entering.clear();
            nearest=Double.POSITIVE_INFINITY;
        }
        void close() {
            if(closed) return;
            closed=true;
            groups.remove(this);
            clearViewers();
        }
        private void retire(Reason reason) {
            if(closed) return;
            close();
            lost.accept(this,reason);
        }
        private void fail(Throwable e) {
            plugin.getLogger().warning("Retiring packet display group: "+e);
            retire(Reason.FAILURE);
        }
    }
}

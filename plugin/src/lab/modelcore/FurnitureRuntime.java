package lab.modelcore;

import java.util.*;
import lab.modelcore.api.*;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Paper-side boundary shared by optional furniture adapters. No CE symbols.
 * Network hooks only coalesce intent. Entity lookup and all rendering run in the
 * existing display ticker before its visibility pass. */
public final class FurnitureRuntime {
    public record Spec(String element,String model,String animation,DisplayAnimation.Speed speed,float scale,
                       BoneOverride.Rotation rotation,String path,boolean blueprint) {}
    public record Anchor(Entity host,Object variant,Location at) {}
    public interface Target {
        Object key();
        Spec spec();
        boolean active();
        long generation();
        /** Null while the host has not yet been entered into the platform registry. */
        Anchor resolve();
        default Set<Player> viewers() { return Set.of(); }
        /** Re-evaluate dynamic conditions during the bounded verification pass. */
        default boolean conditional() { return false; }
        default void quit(Player viewer) {}
    }
    private record Request(Target target,long generation,int retries) {}
    private final Plugin plugin;
    private final int limit,budget;
    // A mounted target already pays for a live display. Reserve a coalescing
    // slot for its updates, so a flood of new placements cannot drop a hide.
    private static final class Slot {
        Request request;
        boolean mounted;
    }
    private final IdentityHashMap<Object,Slot> requests=new IdentityHashMap<>();
    private final LinkedHashSet<Slot> ready=new LinkedHashSet<>(), updates=new LinkedHashSet<>();
    private final Map<Object,Live> live=new IdentityHashMap<>();
    private final Map<UUID,Map<String,Live>> hosts=new HashMap<>();
    private final LinkedHashSet<Live> checks=new LinkedHashSet<>();
    private final Set<String> warnings=new HashSet<>();
    private volatile boolean stopped;
    private ModelCoreServiceImpl api;
    private boolean waiting,failed;
    private long pass;
    private Runnable unregister;
    public FurnitureRuntime(Plugin plugin) {
        this.plugin=plugin;
        limit=Math.clamp(plugin.getConfig().getInt("craftengine.max-pending",1024),1,16384);
        budget=Math.clamp(plugin.getConfig().getInt("craftengine.checks-per-tick",32),1,1024);
    }
    void start(ModelCoreServiceImpl api,boolean waiting,Runnable unregister) {
        if(stopped) return;
        this.api=api;
        this.waiting=waiting;
        this.unregister=unregister;
        api.current().displays().furniture=this;
    }
    public boolean open() { return !stopped; }
    public void submit(Target target) { enqueue(new Request(target,target.generation(),0)); }
    private synchronized void enqueue(Request next) {
        if(stopped) return;
        var key=next.target.key();
        var slot=requests.get(key);
        if(slot==null) {
            if(!next.target.active()) return;
            if(ready.size()>=limit) { overflow=true; return; }
            requests.put(key,slot=new Slot());
        }
        var before=slot.request;
        if(before!=null && (next.retries>0 || before.target==next.target && before.generation>next.generation)) return;
        if(!slot.mounted && !next.target.active()) {
            ready.remove(slot);
            requests.remove(key);
            return;
        }
        slot.request=next;
        (slot.mounted?updates:ready).add(slot);
    }
    private volatile boolean overflow;
    synchronized int pending() { return updates.size()+ready.size(); }
    private synchronized Request poll(boolean fromLive) {
        var queue=fromLive?updates:ready;
        if(queue.isEmpty()) return null;
        var slot=queue.removeFirst();
        var next=slot.request;
        slot.request=null;
        if(!slot.mounted) requests.remove(next.target.key());
        return next;
    }
    private synchronized void mounted(Object key,boolean active) {
        if(stopped) return;
        var slot=requests.computeIfAbsent(key,k->new Slot());
        slot.mounted=active;
        if(active) {
            if(ready.remove(slot)) updates.add(slot);
        } else {
            if(updates.remove(slot)) {
                if(!slot.request.target.active()) slot.request=null;
                else if(ready.size()<limit) ready.add(slot);
                else { overflow=true; slot.request=null; }
            }
            if(slot.request==null) requests.remove(key);
        }
    }
    int active() { return live.size(); }
    public void report(String message) { plugin.getLogger().info(message); }
    public void warning(String message) { plugin.getLogger().warning(message); }
    private void warn(String text) {
        if(warnings.size()<128 && warnings.add(text)) warning(text);
    }
    void published() {
        waiting=failed=false;
        warnings.clear();
    }
    void unavailable() {
        if(!waiting || stopped) return;
        failed=true;
        warn("Initial ModelCore catalog validation failed. Furniture is suspended until a successful catalog reload.");
    }
    Map<String,NativeDisplay> models(UUID host) {
        var entries=hosts.get(host);
        if(entries==null) return Map.of();
        var result=new TreeMap<String,NativeDisplay>();
        entries.forEach((key,l)->{
            if(l.current()) {
                l.display.exported=true;
                result.put(key,l.display);
            }
        });
        return Collections.unmodifiableMap(result);
    }
    /** An input can arrive before the budgeted verification pass sees a variant change. */
    boolean interactionTarget(Entity host,NativeDisplays.Group display) {
        var entries=hosts.get(host.getUniqueId());
        if(entries==null) return false;
        for(var entry:entries.values()) if(entry.host==host && entry.display==display && entry.current()) {
            try {
                var anchor=entry.target.resolve();
                return anchor!=null && entry.matches(anchor);
            } catch(RuntimeException | LinkageError failure) {
                warn(entry.target.spec().path+": "+failure);
                return false;
            }
        }
        return false;
    }
    void quit(Player player) {
        // A new connection can leave while initial validation is still pending.
        // Snapshot targets before invoking their hooks to avoid taking the
        // element lock while a network callback is entering submit().
        List<Target> pending;
        synchronized(this) {
            pending=ready.stream().map(slot->slot.request.target).toList();
        }
        for(var target:pending) target.quit(player);
        for(var entry:List.copyOf(live.values())) if(!entry.ended && !entry.target.spec().blueprint) {
            entry.target.quit(player);
            entry.audience.remove(player);
            entry.hidden.remove(player);
        }
    }
    void removed(Entity entity) {
        var entries=hosts.get(entity.getUniqueId());
        if(entries!=null) for(var l:List.copyOf(entries.values())) if(l.host==entity) l.end();
    }
    void tick() {
        if(stopped || api==null || !plugin.isEnabled()) return;
        if(overflow) { overflow=false; warn("ModelCore furniture queue full ("+limit+"), check craftengine.max-pending"); }
        if(waiting || failed) return; // Pending work stays coalesced during asynchronous validation.
        pass++;
        drain(true);
        drain(false);
        verify();
    }
    private void drain(boolean fromLive) {
        int count;
        synchronized(this) { count=Math.min((fromLive?updates:ready).size(),budget); }
        for(int n=0;n<count;n++) {
            var job=poll(fromLive);
            if(job==null) break;
            try { process(job); }
            catch(RuntimeException | LinkageError e) {
                warn(job.target.spec().path+": "+e);
                var old=live.get(job.target.key());
                if(old!=null && old.target==job.target) old.end();
            }
        }
    }
    private void verify() {
        int visits=Math.min(checks.size(),budget);
        for(int i=0;i<visits && !checks.isEmpty();i++) {
            var entry=checks.removeFirst();
            if(entry.ended) continue;
            try {
                var anchor=entry.current()?entry.target.resolve():null;
                if(anchor==null || !entry.matches(anchor)) { entry.end(); continue; }
                entry.position(anchor);
                if(!entry.ended && entry.refreshed!=pass && entry.target.conditional()) entry.refresh();
                if(!entry.ended) checks.addLast(entry);
            } catch(RuntimeException | LinkageError e) {
                entry.end();
                warn(entry.target.spec().path+": "+e);
            }
        }
    }
    private void process(Request request) {
        var target=request.target;
        var key=target.key();
        var old=live.get(key);
        if(!target.active() || request.generation!=target.generation()) {
            if(old!=null && old.target==target && old.generation==request.generation) old.end();
            return;
        }
        var anchor=target.resolve();
        if(anchor==null) {
            if(old!=null && old.target==target) old.end();
            if(request.retries<40) enqueue(new Request(target,request.generation,request.retries+1));
            return;
        }
        Entity host=Objects.requireNonNull(anchor.host);
        RuntimeThreads.requireEntity(host);
        if(!host.isValid() || host.getWorld()!=anchor.at.getWorld() || !PacketDisplays.loaded(anchor.at)) {
            if(old!=null && old.target==target) old.end();
            return;
        }
        var spec=target.spec();
        if(old!=null && old.current() && old.matches(anchor) && old.target.spec().equals(spec) &&
                (spec.blueprint || old.target==target && old.generation==request.generation)) {
            old.position(anchor);
            old.refresh();
            return;
        }
        if(old!=null) old.end();
        var previous=hosts.getOrDefault(host.getUniqueId(),Map.of()).get(spec.element);
        if(previous!=null) {
            if(previous.current() && previous.matches(anchor)) {
                // A platform may wrap a single host in more than one Entity object.
                if(spec.blueprint && previous.target.spec().equals(spec)) return;
                throw new IllegalArgumentException("Duplicate active furniture element "+spec.element);
            }
            previous.end();
        }
        if(stopped || !target.active() || target.generation()!=request.generation) return;
        var s=api.current();
        var model=s.packs().nativeModel(spec.model);
        var action=spec.animation.isEmpty()?new PackPublisher.Action(model,DisplayAnimation.standard(0)):
            s.packs().action(model,spec.animation);
        var choice=new DisplayAnimation(action.choice().animation(),spec.speed,DisplayAnimation.Playback.DEFAULT,0);
        NativeDisplays.Group group;
        if(spec.blueprint) {
            group=(NativeDisplays.Group)api.attach(plugin,host,action.model().id(),ModelDisplay.Renderer.NATIVE,
                choice,spec.scale,new EntityAttachment(0,0,0,true,0));
        } else {
            if(s.packs().virtual==null) throw new UnsupportedOperationException("Furniture elements require private packet transport");
            group=s.displays().nativeDisplays.placeManaged(plugin.getName(),plugin,anchor.at,action.model(),
                s.packs().rig(action.model().id()),choice,spec.scale);
        }
        try {
            group.hosted=true;
            var q=spec.rotation;
            group.transform(new Vector3f(),new Quaternionf((float)q.x(),(float)q.y(),(float)q.z(),(float)q.w()),spec.scale,0);
            var entry=new Live(target,anchor,group,request.generation);
            if(!entry.current() || stopped) { group.remove(); return; }
            live.put(key,entry);
            mounted(key,true);
            hosts.computeIfAbsent(entry.uuid,id->new HashMap<>()).put(spec.element,entry);
            checks.addLast(entry);
            group.managedRetired=reason->{
                entry.end();
                if(reason==NativeDisplay.Reason.RESOURCE_CHANGED && target.active()) submit(target);
            };
            if(!spec.blueprint) {
                group.managedVisibility=entry::visibility;
                group.observeAudience=viewer->new RuntimeDiagnosis.Audience(RuntimeDiagnosis.Fact.UNKNOWN,
                    entry.hidden.contains(viewer)?RuntimeDiagnosis.Fact.NO:entry.audience.contains(viewer)?RuntimeDiagnosis.Fact.YES:
                    RuntimeDiagnosis.Fact.UNKNOWN);
            }
            entry.refresh();
        } catch(RuntimeException | Error error) { group.remove(); throw error; }
    }
    private final class Live {
        final Target target;
        final long generation;
        final Entity host;
        final UUID uuid;
        final Object variant;
        final NativeDisplays.Group display;
        final Set<Player> audience=Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Player> hidden=Collections.newSetFromMap(new IdentityHashMap<>());
        boolean ended;
        long refreshed;
        Live(Target target,Anchor anchor,NativeDisplays.Group display,long generation) {
            this.target=target; this.generation=generation;
            this.host=anchor.host; this.variant=anchor.variant; this.uuid=host.getUniqueId();
            this.display=display;
        }
        boolean current() {
            return !ended && target.active() && generation==target.generation() && display.isAlive() &&
                host.isValid() && host.getWorld()==display.world && uuid.equals(host.getUniqueId());
        }
        boolean matches(Anchor next) { return next.variant==variant && next.host==host && next.at.getWorld()==display.world; }
        void position(Anchor next) {
            if(!target.spec().blueprint && !next.at.equals(display.at)) display.follow(next.at,0);
        }
        void visibility(Player player,boolean show) {
            if(show) hidden.remove(player); else hidden.add(player);
            display.route(player,show && audience.contains(player) && current());
        }
        void refresh() {
            if(target.spec().blueprint) return;
            var next=target.viewers();
            if(!current()) { end(); return; }
            refreshed=pass;
            for(var it=audience.iterator();it.hasNext();) {
                Player player=it.next();
                if(!next.contains(player) || !player.isOnline()) { it.remove(); display.route(player,false); }
            }
            for(var player:next) if(player.isOnline() && player.getWorld()==display.world &&
                    plugin.getServer().getPlayer(player.getUniqueId())==player && audience.add(player))
                display.route(player,!hidden.contains(player));
        }
        void end() {
            if(ended) return;
            ended=true;
            if(live.remove(target.key(),this)) mounted(target.key(),false);
            checks.remove(this);
            var map=hosts.get(uuid);
            if(map!=null) {
                map.remove(target.spec().element,this);
                if(map.isEmpty()) hosts.remove(uuid);
            }
            audience.clear();
            hidden.clear();
            if(display.isAlive()) display.remove();
        }
    }
    void close() {
        synchronized(this) {
            if(stopped) return;
            stopped=true;
            requests.clear(); ready.clear(); updates.clear();
        }
        if(unregister!=null) unregister.run();
        unregister=null;
        for(var entry:List.copyOf(live.values())) entry.end();
        checks.clear();
        hosts.clear();
        warnings.clear();
        api=null;
    }
}

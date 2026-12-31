package lab.modelcore;

import java.util.*;
import java.util.function.ObjDoubleConsumer;
import lab.modelcore.api.*;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

/** Paper-side implementation of the public shared animation clock. */
final class AnimationSyncImpl implements AnimationSync {
    static double mapPhase(double sourcePosition, Binding binding, double clipSeconds) {
        return binding.phaseAt(sourcePosition,clipSeconds);
    }
    private final NativeDisplays displays;
    private final Map<Plugin,Map<String,Group>> owners=new IdentityHashMap<>();
    private final Map<NativeDisplays.Group,BoundMember> claimed=new IdentityHashMap<>();
    private final Set<AnimationDriver> sources=Collections.newSetFromMap(new IdentityHashMap<>());
    private static final int EVENT_BUDGET=4096;
    private static final int INTERVAL_BUDGET=256;
    private boolean stopped;

    AnimationSyncImpl(NativeDisplays displays) { this.displays=Objects.requireNonNull(displays); }

    @Override public synchronized SyncGroup create(Plugin owner,String id,AnimationDriver driver) {
        ExternalDisplays.requireMain();
        if(stopped) throw new IllegalStateException("ModelCore stopped");
        Objects.requireNonNull(owner); Objects.requireNonNull(driver);
        if(driver.closed() || sources.contains(driver)) throw new IllegalArgumentException("Driver closed or already owned");
        if(!owner.isEnabled()) throw new IllegalStateException("Animation sync owner is disabled");
        if(id==null || !id.matches("[A-Za-z0-9_.:-]{1,96}")) throw new IllegalArgumentException("Invalid sync group id");
        var map=owners.computeIfAbsent(owner,ignored->new LinkedHashMap<>());
        if(map.containsKey(id)) throw new IllegalArgumentException("Sync group already exists: "+id);
        var group=new Group(owner,id,driver);
        map.put(id,group);
        sources.add(driver);
        return group;
    }
    @Override public synchronized Optional<SyncGroup> find(Plugin owner,String id) {
        return Optional.ofNullable(owners.getOrDefault(owner,Map.of()).get(id));
    }
    @Override public synchronized List<SyncGroup> groups(Plugin owner) {
        return List.copyOf(owners.getOrDefault(owner,Map.of()).values());
    }
    @Override public synchronized BindingSupport inspect(ModelDisplay display, Binding binding) {
        ExternalDisplays.requireMain();
        if(stopped) return BindingSupport.unsupported("disabled","Animation sync stopped");
        Objects.requireNonNull(display,"display");
        Objects.requireNonNull(binding,"binding");
        if(!(display instanceof NativeDisplays.Group nativeGroup))
            return BindingSupport.unsupported("unsupported", "Animation sync currently requires a Native display");
        if(!displays.owns(nativeGroup) || !nativeGroup.isAlive())
            return BindingSupport.unsupported(nativeGroup.syncBackend(), "Display is retired");
        try {
            var clip=nativeGroup.validateSync(binding.clip());
            binding.slope(clip.seconds());
            return new BindingSupport(true,nativeGroup.syncBackend(),"",binding.clip(),clip.seconds(),true,0);
        } catch(RuntimeException error) {
            String reason=error.getMessage()==null?error.toString():error.getMessage();
            return BindingSupport.unsupported(nativeGroup.syncBackend(),reason);
        }
    }
    @Override public BindingSupport inspect(ModelDisplay display,Binding binding,NativeDisplay.Representation kind) {
        Objects.requireNonNull(kind);
        var plan=inspect(display,binding);
        if(!plan.supported() || kind==NativeDisplay.Representation.PARTS) return plan;
        var group=(NativeDisplays.Group)display;
        if(kind==NativeDisplay.Representation.RAY)
            return BindingSupport.unsupported("RAY","The carrier clock cannot represent arbitrary group samples");
        double step=group.frameStep(group.validateSync(binding.clip()).index());
        if(step==0 || group.runtime!=null || group.controlled())
            return BindingSupport.unsupported("FRAMES","Requires an eligible closed loop without live corrections");
        return new BindingSupport(true,"Native FRAMES","Quantized loop phase",binding.clip(),plan.clipSeconds(),false,step);
    }
    @Override public synchronized int clear(Plugin owner) {
        ExternalDisplays.requireMain();
        var map=owners.get(owner); if(map==null) return 0;
        int count=map.size();
        for(var group:List.copyOf(map.values())) group.closeInternal();
        owners.remove(owner,map);
        return count;
    }
    void tick() {
        List<Group> all;
        synchronized(this) {
            if(owners.isEmpty()) return;
            all=new ArrayList<>(sources.size());
            for(var groups:owners.values()) all.addAll(groups.values());
        }
        for(var group:all) try { group.tick(); }
        catch(RuntimeException | LinkageError error) { group.fail(error); }
        // A later source can close an earlier driver. Retire all of its claims
        // and subscriptions, not just the owner's lookup entry.
        for(var group:all) if(!group.closed && !group.active()) group.closeInternal();
    }
    void displayRemoved(NativeDisplays.Group display) {
        synchronized(this) {
            var member=claimed.get(display);
            if(member!=null) member.closeInternal();
        }
    }
    synchronized Set<Plugin> owners() { return Set.copyOf(owners.keySet()); }
    synchronized void shutdown() {
        if(stopped) return;
        stopped=true;
        for(var owner:List.copyOf(owners.keySet())) clear(owner);
    }

    private record Delivery(long interval,double fraction,Runnable callback) {}
    private final class Group implements SyncGroup {
        final Plugin owner; final String id; final AnimationDriver driver;
        final LinkedHashSet<BoundMember> members=new LinkedHashSet<>();
        World world;
        long lastTick=-1,epoch;
        int evaluations,faults;
        String diagnostic="";
        boolean closed,advancing;
        SyncGroup.Snapshot snapshot;
        final List<Delivery> events=new ArrayList<>();
        long interval;
        final ArrayDeque<Runnable> commands=new ArrayDeque<>();
        boolean notifying;
        private void command(Runnable task) {
            check();
            if(advancing || notifying) {
                if(commands.size()>=256) throw new IllegalStateException("Sync command limit");
                commands.addLast(task);
                return;
            }
            task.run();
            refresh();
        }
        private void enter(World next) {
            if(world!=null) return;
            // An empty group's own ticker is authoritative. A world can be
            // millions of ticks older than the first display created in it.
            epoch=next.getGameTime()-Math.max(driver.snapshot().tick(),Math.max(0,lastTick));
            world=next;
        }
        Group(Plugin owner,String id,AnimationDriver driver) { this.owner=owner; this.id=id; this.driver=driver; }
        @Override public String id(){ return id; }
        @Override public AnimationDriver driver(){ return driver; }
        @Override public synchronized SyncBinding bind(ModelDisplay display,Binding binding) {
            return bindAll(List.of(new BindingRequest(display,binding))).getFirst();
        }
        @Override public synchronized List<SyncBinding> bindAll(List<BindingRequest> requests) {
            ExternalDisplays.requireMain();
            check();
            Objects.requireNonNull(requests,"requests");
            if(requests.isEmpty()) return List.of();
            var copied=List.copyOf(requests);
            if(advancing || notifying) throw new IllegalStateException("Bind at the next scheduler boundary");
            var targets=new ArrayList<NativeDisplays.Group>(copied.size());
            var clips=new ArrayList<NativeDisplays.Group.SyncClip>(copied.size());
            var states=new ArrayList<NativeDisplays.Group.PlaybackState>(copied.size());
            var source=driver.snapshot();
            World targetWorld=world;
            var local=Collections.newSetFromMap(new IdentityHashMap<NativeDisplays.Group,Boolean>());
            for(var request:copied) {
                Objects.requireNonNull(request,"request");
                if(!(request.display() instanceof NativeDisplays.Group nativeGroup))
                    throw new IllegalArgumentException("Animation sync currently requires a Native display");
                if(nativeGroup.source!=owner) throw new IllegalArgumentException("Display belongs to another plugin");
                if(!local.add(nativeGroup) || claimed.containsKey(nativeGroup))
                    throw new IllegalStateException("Display is already synchronized");
                if(!displays.owns(nativeGroup) || !nativeGroup.isAlive())
                    throw new IllegalStateException("Display is retired");
                if(targetWorld!=null && targetWorld!=nativeGroup.world)
                    throw new IllegalArgumentException("A sync group cannot span worlds");
                var configured=nativeGroup.validateSync(request.binding().clip());
                if(request.binding().join()==Binding.Join.ALIGN)
                    mapPhase(source.position(),request.binding(),configured.seconds());
                else request.binding().slope(configured.seconds());
                clips.add(configured);
                states.add(nativeGroup.savePlayback());
                if(targetWorld==null) targetWorld=nativeGroup.world;
                targets.add(nativeGroup);
            }
            var created=new ArrayList<BoundMember>(copied.size());
            try {
                enter(targetWorld);
                for(int i=0;i<copied.size();i++) {
                    var request=copied.get(i);
                    var member=new BoundMember(this,targets.get(i),request.binding());
                    member.configure(clips.get(i));
                    claimed.put(targets.get(i),member);
                    members.add(member);
                    created.add(member);
                    member.apply(source);
                }
                snapshot=null;
                return List.copyOf(created);
            } catch(RuntimeException error) {
                for(var member:created) member.detach();
                for(int i=0;i<=created.size() && i<targets.size();i++) try {
                    targets.get(i).restorePlayback(states.get(i));
                } catch(RuntimeException failure) { error.addSuppressed(failure); }
                // A failure after the first member was registered can still leave
                // the group empty after rollback. Do not retain that failed
                // request's world as a hidden cross-world constraint.
                if(members.isEmpty()) world=null;
                throw error;
            }
        }
        @Override public synchronized List<SyncBinding> bindings(){ return List.copyOf(members); }
        @Override public synchronized SyncGroup.Checkpoint checkpoint() {
            check();
            var position=snapshot().driver();
            var values=new ArrayList<SyncGroup.SavedMember>(members.size());
            for(var member:members) {
                double offset=member.anchorU==0?member.anchorX:member.anchorX-member.anchorU*member.slope;
                var aligned=member.binding.offsetCycles(offset).join(Binding.Join.ALIGN);
                values.add(new SyncGroup.SavedMember(member.display.modelId(),aligned,member.localCycles,member.phase));
            }
            return new SyncGroup.Checkpoint(id,position,values);
        }
        @Override public synchronized SyncGroup.Snapshot snapshot(){
            ExternalDisplays.requireMain();
            var current=driver.snapshot();
            if(snapshot==null || snapshot.driver().sequence()!=current.sequence() ||
                snapshot.driver().controlVersion()!=current.controlVersion()) {
                if(!closed && !advancing && !notifying) synchronizeMembers(current);
                snapshot=makeSnapshot(current);
            }
            return snapshot;
        }
        @Override public synchronized void setRate(double rate){ command(()->driver.setRate(rate)); }
        @Override public synchronized void pause(){ command(driver::pause); }
        @Override public synchronized void resume(){ command(driver::resume); }
        @Override public synchronized void seekCycles(double position){ command(()->driver.seekCycles(position)); }
        @Override public synchronized void setPosition(double position){ command(()->driver.setPosition(position)); }
        @Override public synchronized void advanceBy(double cycles){ command(()->driver.advanceBy(cycles)); }
        @Override public synchronized void setProgress(double value){ command(()->driver.setProgress(value)); }
        @Override public synchronized void setDistance(double value){ command(()->driver.setDistance(value)); }
        @Override public synchronized void setData(Map<String,Double> values){
            var copy=Map.copyOf(values);
            command(()->driver.setData(copy));
        }
        @Override public synchronized boolean active(){ return !closed && !driver.closed() && owner.isEnabled(); }
        private void check(){ ExternalDisplays.requireMain(); if(!active()) throw new IllegalStateException("Sync group is closed"); }
        void tick(){
            synchronized(this) {
                if(!active()) { closeInternal(); return; }
                if(advancing || notifying) throw new IllegalStateException("Recursive synchronization tick");
                long tick=world==null?(lastTick<0?driver.snapshot().tick():lastTick+1):world.getGameTime()-epoch;
                if(tick<lastTick) { epoch-=lastTick-tick; tick=lastTick; }
                if(tick!=lastTick) {
                    int queued=commands.size();
                    for(int i=0;i<queued && !closed;i++) try {
                        commands.removeFirst().run();
                        // Preserve every crossed interval, including reversals
                        // submitted together by one callback.
                        refresh();
                    } catch(RuntimeException | LinkageError e) { fail(e); }
                }
                if(closed) return;
                var before=driver.snapshot();
                // Consume direct manual writes before advance publishes the new time token.
                if(before.controlVersion()!=lastControls) synchronizeMembers(before);
                if(tick!=lastTick) {
                    advancing=true;
                    AnimationDriver.Snapshot value;
                    try { value=driver.advance(tick); }
                    finally { advancing=false; }
                    if(!active()) { closeInternal(); return; }
                    lastTick=tick; evaluations++;
                    if(value.failed() && !before.failed()) { faults++; diagnostic=value.failure(); }
                    synchronizeMembers(value);
                }
                if(events.isEmpty()) return;
                notifying=true;
                try {
                    if(events.size()>1) events.sort(Comparator.comparingLong(Delivery::interval)
                        .thenComparingDouble(Delivery::fraction));
                    for(int i=0;i<events.size();i++) try { events.get(i).callback.run(); }
                    catch(RuntimeException | LinkageError error) { fail(error); }
                } finally { events.clear(); notifying=false; }
            }
        }
        private SyncGroup.Snapshot makeSnapshot(AnimationDriver.Snapshot source){
            var list=new ArrayList<SyncGroup.Member>();
            for(var member:members) list.add(new SyncGroup.Member(member,member.localCycles,member.phase,
                member.binding.clip(),member.display.syncBackend(),true,member.diagnostic));
            return new SyncGroup.Snapshot(id,source.sequence(),source,list,evaluations,faults,diagnostic);
        }
        long lastControls=-1;
        private void refresh() { synchronizeMembers(driver.snapshot()); }
        private void synchronizeMembers(AnimationDriver.Snapshot value) {
            lastControls=value.controlVersion();
            interval++;
            for(var member:members) try { member.apply(value); }
            catch(RuntimeException error) {
                faults++;
                member.diagnostic=error.getMessage()==null?error.toString():error.getMessage();
                diagnostic=member.diagnostic;
            }
            snapshot=null;
        }
        void fail(Throwable error){ synchronized(this){ faults++; snapshot=null; diagnostic=error.getMessage()==null?error.toString():error.getMessage(); } }
        @Override public synchronized void close(){ ExternalDisplays.requireMain(); closeInternal(); }
        void closeInternal(){
            synchronized(this){
                if(closed) return;
                closed=true;
                events.clear(); commands.clear();
                for(var member:List.copyOf(members)) member.closeInternal();
                members.clear(); snapshot=null; world=null;
                sources.remove(driver);
                try { driver.close(); } catch(RuntimeException | LinkageError error) { fail(error); }
            }
            synchronized(AnimationSyncImpl.this){
                var own=owners.get(owner);
                if(own!=null && own.remove(id,this) && own.isEmpty()) owners.remove(owner);
            }
        }
    }

    private final class BoundMember implements SyncBinding {
        final Group group; final NativeDisplays.Group display;
        Binding binding; double anchorU,anchorX,slope,localCycles,phase; long sequence=-1,controlVersion=-1; boolean closed;
        String diagnostic="";
        long sampleTick=-1;
        double previousStep;
        BoundMember(Group group,NativeDisplays.Group display,Binding binding){ this.group=group; this.display=display; this.binding=binding; }
        private List<Subscription> subscriptions;
        private long truncated;
        private final class Subscription implements AnimationController.Subscription {
            final SyncMarkers timeline;
            ObjDoubleConsumer<Crossing> listener;
            Subscription(SyncMarkers timeline,ObjDoubleConsumer<Crossing> listener) {
                this.timeline=timeline;
                this.listener=listener;
            }
            @Override public void close() {
                ExternalDisplays.requireMain();
                if(listener==null) return;
                listener=null;
                subscriptions.remove(this);
            }
            void queue(Crossing hit,double next) {
                double at=(hit.localCycles()-localCycles)/(next-localCycles);
                double fraction=Math.max(0,Math.min(1,at));
                group.events.add(new Delivery(group.interval,fraction,()->{
                    if(!closed && listener!=null) listener.accept(hit,fraction);
                }));
            }
        }
        @Override public AnimationController.Subscription onMarkers(List<AnimationTimeline.Marker> events,
                java.util.function.Consumer<Crossing> listener) {
            Objects.requireNonNull(listener);
            return subscribe(events,(hit,fraction)->listener.accept(hit));
        }
        private AnimationController.Subscription subscribe(List<AnimationTimeline.Marker> events,
                ObjDoubleConsumer<Crossing> listener) {
            check();
            var timeline=new SyncMarkers(List.copyOf(events),display.timing.seconds(),binding.boundary());
            if(subscriptions==null) subscriptions=new ArrayList<>();
            if(subscriptions.size()>=16) throw new IllegalStateException("Maximum 16 marker subscriptions per member");
            var subscription=new Subscription(timeline,Objects.requireNonNull(listener));
            subscriptions.add(subscription);
            return subscription;
        }
        @Override public long truncated() { return truncated; }
        void configure(NativeDisplays.Group.SyncClip configured) {
            display.configureSync(configured);
            if(display.runtime!=null) display.runtime.syncEvents(this::subscribe);
            slope=binding.slope(configured.seconds());
            // Absolute mappings start at (0, offset). A held pose already
            // includes the entire offset, so never subtract and add it back.
            boolean keep=binding.join()==Binding.Join.KEEP_POSE;
            anchorU=keep?group.driver.snapshot().position():0;
            anchorX=keep?display.syncPhase():binding.offsetCycles();
        }
        void apply(AnimationDriver.Snapshot source) {
            if(closed || source.sequence()==sequence && source.controlVersion()==controlVersion) return;
            // A zero ratio remains a hold even if the two finite anchors have
            // opposite signs and their difference exceeds the double range.
            double next=anchorX+(slope==0?0:(source.position()-anchorU)*slope);
            double nextPhase=binding.boundary().phase(next);
            boolean moving=sequence>=0 && next!=localCycles;
            display.syncPaused=source.paused();
            display.syncFinished=nextPhase==1 && (binding.boundary()==Binding.Boundary.CLAMP || source.paused());
            if((sequence<0 || moving && !source.continuous()) && display.bonePose!=null && display.bonePose.springs!=null)
                display.bonePose.springs.resetAll();
            // Use the existing per-viewer distance lanes only on consecutive
            // samples. A command, stall, turn or seam needs the actual pose now.
            double step=next-localCycles;
            boolean regular=moving && source.continuous() && source.controlVersion()==controlVersion &&
                source.tick()==sampleTick+1 && Math.signum(previousStep)==Math.signum(step) &&
                Math.floor(localCycles)==Math.floor(next) && Math.abs(step)<=.25;
            int stride=regular?Math.min(display.farTicks(),(int)(.25/Math.abs(step))):0;
            display.applySync(display.syncClip,nextPhase,source.sequence(),stride,source.controlVersion()!=controlVersion);
            if(moving && source.continuous() && !source.paused() && subscriptions!=null) {
                for(var sub:subscriptions) {
                    int budget=Math.min(INTERVAL_BUDGET,EVENT_BUDGET-group.events.size());
                    if(!sub.timeline.scan(localCycles,next,source.sequence(),budget,hit->sub.queue(hit,next))) truncated++;
                }
            }
            phase=nextPhase;
            previousStep=step;
            sampleTick=source.tick();
            localCycles=next;
            sequence=source.sequence();
            controlVersion=source.controlVersion();
            diagnostic="";
        }
        @Override public ModelDisplay display(){ return display; }
        @Override public Binding binding(){ return binding; }
        @Override public double localCycles(){ return localCycles; }
        @Override public double phase(){ return phase; }
        @Override public long sequence(){ return sequence; }
        @Override public boolean active(){ return !closed && group.active() && display.isAlive(); }
        private void check() {
            group.check();
            if(closed) throw new IllegalStateException("Sync binding is closed");
        }
        @Override public void setRatio(double ratio,Rebind mode) {
            check();
            if(!Double.isFinite(ratio)) throw new IllegalArgumentException("ratio");
            group.command(()->{ if(!closed) remap(binding.ratio(ratio),mode); });
        }
        @Override public void setOffsetCycles(double offset,Rebind mode) {
            check();
            if(!Double.isFinite(offset)) throw new IllegalArgumentException("offset");
            group.command(()->{ if(!closed) remap(binding.offsetCycles(offset),mode); });
        }
        private void remap(Binding next,Rebind mode) {
            Objects.requireNonNull(mode);
            var source=group.driver.snapshot();
            double factor=next.slope(display.timing.seconds());
            boolean keep=mode==Rebind.KEEP_POSE;
            if(!keep) next.boundary().phase(source.position()*factor+next.offsetCycles());
            binding=next; slope=factor;
            anchorU=keep?source.position():0;
            anchorX=keep?localCycles:next.offsetCycles();
            sequence=-1; controlVersion=-1;
        }
        @Override public SyncBinding moveTo(SyncGroup destination,Binding next) {
            check();
            Objects.requireNonNull(next);
            if(!(destination instanceof Group target) || target.owner!=group.owner ||
                    owners.getOrDefault(target.owner,Map.of()).get(target.id)!=target)
                throw new IllegalArgumentException("Expected a live group of the same plugin and service");
            target.check();
            if(target.advancing || target.notifying || group.advancing || group.notifying)
                throw new IllegalStateException("Transfer at the next scheduler boundary");
            if(target.world!=null && target.world!=display.world)
                throw new IllegalArgumentException("A sync group cannot span worlds");
            var clip=display.validateSync(next.clip());
            var source=target.driver.snapshot();
            if(next.join()==Binding.Join.ALIGN) mapPhase(source.position(),next,clip.seconds());
            else next.slope(clip.seconds());
            var before=display.savePlayback();
            var successor=new BoundMember(target,display,next);
            try {
                successor.configure(clip);
                successor.apply(source);
            } catch(RuntimeException failure) {
                try { display.restorePlayback(before); }
                catch(RuntimeException error) { failure.addSuppressed(error); }
                throw failure;
            }
            target.enter(display.world);
            target.members.add(successor);
            target.snapshot=null;
            detach();
            claimed.put(display,successor);
            return successor;
        }
        @Override public void close(){ ExternalDisplays.requireMain(); closeInternal(); }
        void detach() {
            closed=true;
            if(subscriptions!=null) {
                for(var subscription:subscriptions) subscription.listener=null;
                subscriptions.clear();
            }
            group.members.remove(this);
            group.snapshot=null;
            if(group.members.isEmpty()) group.world=null;
            claimed.remove(display,this);
        }
        void closeInternal() {
            if(closed) return;
            detach();
            try { display.clearSync(); }
            catch(RuntimeException error) { group.fail(error); }
        }
    }
}

package lab.modelcore;

import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.compiler.NativeMotion;
import lab.modelcore.compiler.NativeRig;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Group lifecycle and low frequency native playback. Uses the runtime's one primary-thread ticker. */
final class NativeDisplays {
    private final Plugin plugin;
    private final PackPublisher packs;
    private final ExternalDisplays quota;
    private final NativeMotion.Policy policy;
    private final int total;
    private final Set<Group> groups=new LinkedHashSet<>();
    private final Set<Group> customViews=new LinkedHashSet<>();
    private final List<Group> viewTick=new ArrayList<>();
    private final NativeViews.Items items=new NativeViews.Items();
    private final Map<UUID,Group> byEntity=new HashMap<>();
    private final Map<String,Integer> charges=new HashMap<>();
    private int count;
    private final List<Group> due=new ArrayList<>();
    // Snapshot the location once per ticker pass. Pack readiness and canSee still
    // apply to each individual display. ExternalDisplays evicts quitters.
    private static final class Viewer {
        final Location at=new Location(null,0,0,0);
        long tick;
    }
    private long tick;
    private final Map<UUID,Viewer> viewers=new HashMap<>();
    private final Map<World,PriorityQueue<Group>> schedules=new IdentityHashMap<>();
    private final Frame frame=new Frame(),distantFrame=new Frame();
    private final Set<String> shortClips=new HashSet<>();
    private final double margin,angularError;
    private final int maxInterval;

    NativeDisplays(Plugin plugin,PackPublisher packs,ExternalDisplays quota) {
        this.plugin=plugin;
        this.packs=packs;
        this.quota=quota;
        var c=plugin.getConfig();
        policy=new NativeMotion.Policy(c.getInt("native-motion.max-entities-per-model",64),
            c.getDouble("native-motion.updates-per-second",10),c.getDouble("native-motion.distance",48));
        margin=c.getDouble("native-motion.hysteresis",Math.min(2,policy.lodDistance()/10));
        angularError=c.getDouble("native-motion.adaptive-error-mrad",0)/1000;
        maxInterval=c.getInt("native-motion.max-interval",8);
        if(!(margin>=0 && margin<policy.lodDistance()/4 && angularError>=0 && angularError<=.05)
            || maxInterval<1 || maxInterval>40) throw new IllegalArgumentException("Invalid Native LOD settings");
        total=c.getInt("native-motion.max-entities-total",256);
        if(total<1) throw new IllegalArgumentException("Invalid Native display budget");
    }
    ModelCoreService.NativeMotionInfo info(NativeRig rig) {
        int moving=0;
        for(int i=0;i<rig.groups();i++) if(rig.moving(i)) moving++;
        return new ModelCoreService.NativeMotionInfo(rig.groups(),moving,policy.ticks(0),
            policy.ticks(policy.lodDistance()),policy.lodDistance());
    }
    int size() { return count; }
    int size(String owner) { return charges.getOrDefault(owner,0); }
    int previews(String owner) {
        int result=0;
        for(var g:groups) if(g.owner.equals(owner)) result++;
        return result;
    }
    int clearPreviews(String owner) {
        int count=0;
        for(var group:List.copyOf(groups))
            if(group.owner.startsWith("preview:") && (owner==null || group.owner.equals(owner))) {
                group.remove();
                count++;
            }
        return count;
    }

    NativeDisplay place(String owner,Plugin source,Location at,Catalog.Model model,NativeRig rig,
                        DisplayAnimation animation,float scale) {
        if(!plugin.isEnabled() || !source.isEnabled()) throw new IllegalStateException("Owner disabled");
        at.checkFinite();
        Objects.requireNonNull(at.getWorld());
        ApiBridge.animation(model,animation.animation());
        WorldPreview.scale(scale);
        int n=rig.groups();
        if(n>policy.maxEntities() || n>total-count) throw new IllegalStateException("Native display budget exhausted");
        quota.checkCapacity(owner,n);
        var group=new Group(owner,at.clone(),model,rig,animation,scale);
        count+=n;
        charges.merge(owner,n,Integer::sum);
        groups.add(group);
        try {
            group.spawn();
            if(!plugin.isEnabled() || !source.isEnabled() || !group.isAlive()) throw new IllegalStateException("Native spawn cancelled");
            return group;
        } catch(RuntimeException | Error e) {
            group.retire(null,NativeDisplay.Reason.FAILURE);
            throw e;
        }
    }
    void unload(World world) {
        for(var group:List.copyOf(groups)) if(group.world==world)
            group.retire(null,NativeDisplay.Reason.PART_LOST);
    }
    void removed(UUID id) {
        var g=byEntity.get(id);
        if(g!=null) g.retire(id,NativeDisplay.Reason.PART_LOST);
    }
    void migrate(ArtifactStore.Build old,ArtifactStore.Build next) {
        shortClips.clear();
        items.clear();
        for(var g:List.copyOf(groups)) {
            String id=g.model.id();
            int index=next.catalog().find(id);
            if(g.views!=null && !g.views.compatible()) {
                g.retire(null,NativeDisplay.Reason.RESOURCE_CHANGED);
                continue;
            }
            if(g.rig==next.rigs().get(id)) continue;
            if(index<0 || !g.model.equals(next.catalog().get(index)) || !next.rigs().containsKey(id)
                    || !Objects.equals(old.rigVersions().get(id),next.rigVersions().get(id))) {
                g.retire(null,NativeDisplay.Reason.RESOURCE_CHANGED);
            } else {
                // Avoid pinning every earlier generation when handles have different creation times.
                g.rig=next.rigs().get(id);
            }
        }
    }
    int clear(String owner) { return clear(owner,NativeDisplay.Reason.REMOVED); }
    int clear(String owner,NativeDisplay.Reason reason) {
        int result=0;
        for(var g:List.copyOf(groups)) if(owner==null || owner.equals(g.owner)) {
            result+=g.rig.groups()+(g.views==null?0:g.views.size());
            g.retire(null,reason);
        }
        return result;
    }
    enum Band { NEAR, FAR, ASLEEP }
    static Band band(double distance,double limit,double margin,Band previous) {
        if(distance>limit+(previous==Band.ASLEEP || previous==null?0:margin)) return Band.ASLEEP;
        double boundary=limit*.5+(previous==Band.NEAR?margin:previous==Band.FAR?-margin:0);
        return distance>boundary?Band.FAR:Band.NEAR;
    }
    static int interval(int base,int cap,double radians,double distance,double speedPerTick) {
        if(radians==0 || base>=cap || !(speedPerTick>0)) return base;
        return Math.max(base,Math.min(cap,(int)(distance*radians/speedPerTick)));
    }
    static long deadlineAfterMove(long next,long now) {
        if(next==Long.MAX_VALUE) return next;
        return next<=now?now:next;
    }
    static long initialDeadline(NativeMotion.Policy policy,long now,int interpolationTicks) {
        int cadence=interpolationTicks>0?interpolationTicks:policy.ticks(0);
        return now+Math.max(1,cadence);
    }
    // One queue entry per live group. Only change the sorting key outside the
    // heap. A regular move keeps the existing deadline and needs no queue work.
    private void setNext(Group group,long next) {
        if(group.queued) {
            if(group.next==next) return;
            schedules.get(group.world).remove(group);
            group.queued=false;
        }
        group.next=next;
        if(next==Long.MAX_VALUE || !groups.contains(group)) return;
        schedules.computeIfAbsent(group.world,ignored -> new PriorityQueue<>(Comparator
            .comparingLong((Group g)->g.next))).offer(group);
        group.queued=true;
    }
    void forgetViewer(Player player) {
        viewers.remove(player.getUniqueId());
        if(!customViews.isEmpty()) for(var g:List.copyOf(customViews)) g.forget(player);
    }
    void tick() {
        if(groups.isEmpty()) return;
        tick++;
        distantFrame.clear();
        try {
            for(var entry:schedules.entrySet()) {
                World world=entry.getKey();
                var queue=entry.getValue();
                if(queue.isEmpty()) continue;
                long now=world.getGameTime();
                while(!queue.isEmpty() && queue.peek().next<=now) {
                    var group=queue.poll();
                    group.queued=false;
                    due.add(group);
                }
            }
            // A retirement callback can pause, restart or remove another due group.
            for(var g:due) if(!g.queued && g.next!=Long.MAX_VALUE && groups.contains(g)) {
                try {
                    var first=g.entities.getFirst();
                    if(!first.isValid()) { g.retire(null,NativeDisplay.Reason.PART_LOST); continue; }
                    if(g.packet!=null) {
                        g.advance(g.world.getGameTime(),g.packet.nearest);
                        continue;
                    }
                    var tracked=first.real.getTrackedBy();
                    if(tracked.isEmpty()) {
                        g.band=Band.ASLEEP;
                        setNext(g,g.world.getGameTime()+10);
                        continue;
                    }
                    double min=Double.POSITIVE_INFINITY;
                    // All parts share a chunk, visibility and view range. Paper already indexes their trackers.
                    for(var player:tracked) {
                        if(!packs.ready(player) || !player.canSee(first.real) || player.getWorld()!=g.world) continue;
                        var viewer=viewers.computeIfAbsent(player.getUniqueId(),ignored -> new Viewer());
                        if(viewer.tick!=tick || viewer.at.getWorld()!=g.world) {
                            player.getLocation(viewer.at);
                            viewer.tick=tick;
                        }
                        min=Math.min(min,viewer.at.distanceSquared(g.at));
                    }
                    g.advance(g.world.getGameTime(),Math.sqrt(min));
                } catch(RuntimeException error) {
                    frame.clear();
                    plugin.getLogger().warning("Retiring Native group "+g.model.id()+": "+error);
                    g.retire(null,NativeDisplay.Reason.FAILURE);
                }
            }
            if(!customViews.isEmpty()) {
                viewTick.addAll(customViews);
                for(var g:viewTick) if(g.views!=null) try {
                    g.views.update(g.world.getGameTime());
                } catch(RuntimeException | LinkageError error) {
                    plugin.getLogger().warning("Cannot refresh "+g.model.id()+" view: "+error);
                    g.retire(null,NativeDisplay.Reason.FAILURE);
                }
            }
        } finally { due.clear(); frame.clear(); viewTick.clear(); }
    }

    // One bounded, tick-local entry for adjacent synchronized instances. Never share an
    // entity, delivery state or playback clock. Published transformations are never mutated.
    private static final class Frame {
        final float[][] values=new float[NativeRig.MAX_GROUPS][10];
        final Transformation[] transforms=new Transformation[NativeRig.MAX_GROUPS];
        final Vector3f offset=new Vector3f(),translation=new Vector3f(),size=new Vector3f();
        final Quaternionf rotation=new Quaternionf(),identity=new Quaternionf();
        final Quaternionf parent=new Quaternionf();
        NativeRig rig;
        int clip;
        double phase;
        float scale;

        boolean prepare(Group group,int clip,double phase) {
            boolean samePose=rig==group.rig && this.clip==clip && this.phase==phase;
            if(samePose && scale==group.scale && offset.equals(group.offset) && parent.equals(group.parent)) return true;
            if(rig!=null) Arrays.fill(transforms,0,rig.groups(),null);
            rig=group.rig;
            this.clip=clip;
            this.phase=phase;
            scale=group.scale;
            offset.set(group.offset);
            parent.set(group.parent);
            return samePose;
        }
        void clear() {
            if(rig!=null) Arrays.fill(transforms,0,rig.groups(),null);
            rig=null;
        }
        Transformation snapshot(Group group,float[] value,int index,boolean share) {
            if(share && transforms[index]!=null) return transforms[index];
            rotation.set(group.parent).mul(value[3],value[4],value[5],value[6]).normalize();
            translation.set(value[0],value[1],value[2]).mul(group.scale).rotate(group.parent).add(group.offset);
            size.set(value[7],value[8],value[9]).mul(group.scale);
            // The Bukkit constructor copies our scratch vectors. CraftDisplay can
            // then retain the resulting fields for dirty comparison and delivery.
            // Never mutate a published transformation, even on the next tick.
            var result=new Transformation(translation,rotation,size,identity);
            if(share) transforms[index]=result;
            return result;
        }
    }

    static boolean same(float[] v,float[] last,int a) {
        return NativeRig.samePose(v,0,last,a,10);
    }

    final class Group implements NativeDisplay {
        NativeViews views;
        Set<UUID> hidden;
        final String owner;
        final Location at;
        final World world;
        final Catalog.Model model;
        NativeRig rig;
        final List<DisplayPart> entities=new ArrayList<>();
        PacketDisplays.Group packet;
        final float[] scratch=new float[10],last;
        final Quaternionf parent=new Quaternionf();
        final Vector3f offset=new Vector3f();
        java.util.function.Consumer<Reason> listener;
        boolean interpolate=true;
        Band band;
        boolean seam,deferred,firstTurn,spawned;
        double period,farPhase;
        final java.util.function.IntFunction<Transformation> farPose=this::farPose;
        long start,next,elapsed,parentUntil;
        boolean queued;
        double speed;
        float scale;
        DisplayAnimation animation,resume;
        AnimationInfo timing;

        Group(String owner,Location at,Catalog.Model model,NativeRig rig,DisplayAnimation animation,float scale) {
            this.owner=owner; this.at=at; this.world=at.getWorld(); this.model=model;
            this.rig=rig; this.animation=animation; this.scale=scale;
            last=new float[10*rig.groups()];
            timing=ApiBridge.animationInfo(model,animation.animation());
            start=world.getGameTime();
        }
        void spawn() {
            if(packs.virtual!=null) {
                packet=packs.virtual.create(at,(group,reason)->retire(null,reason),()->{
                    if(deferred || band==Band.ASLEEP) setNext(this,world.getGameTime());
                });
                packet.motion(policy.lodDistance(),margin);
            }
            for(int i=0;i<rig.groups();i++) {
                String path=NativeRig.path(model.id(),i);
                ItemStack stack=ItemStack.of(Material.PAPER);
                stack.editMeta(meta->meta.setItemModel(new NamespacedKey("modelcore",path)));
                if(packet!=null) {
                    // reset() writes all initial poses before the first spawn packet.
                    entities.add(packet.add(stack,null));
                    continue;
                }
                ItemDisplay e=world.spawn(at,ItemDisplay.class,display->{
                    display.setVisibleByDefault(false);
                    display.setPersistent(false);
                    display.setItemDisplayTransform(packs.itemContext());
                    display.setBillboard(Display.Billboard.FIXED);
                    display.setItemStack(stack);
                });
                if(!groups.contains(this) || !e.isValid()) {
                    e.remove();
                    throw new IllegalStateException("Native part spawn cancelled");
                }
                entities.add(new DisplayPart(e));
                byEntity.put(e.getUniqueId(),this);
            }
            reset();
            for(var e:entities) {
                requireAlive();
                bounds(e);
                packs.track(e);
            }
            if(packet!=null) packet.track();
            spawned=true;
        }
        boolean customParent() { return !offset.equals(0,0,0) || !parent.equals(0,0,0,1); }
        boolean unobserved() {
            return packet!=null ? spawned && !packet.watching()
                : band==Band.ASLEEP && entities.getFirst().real.getTrackedBy().isEmpty();
        }
        void bounds(DisplayPart e) {
            bounds(e,model);
        }
        void bounds(DisplayPart e,Catalog.Model source) {
            packs.bounds(e,source,scale);
            if(customParent()) {
                e.setDisplayHeight(0);
                e.setDisplayWidth(0);
            }
            e.setViewRange(Math.max(e.getViewRange(),(float)((policy.lodDistance()+margin)/64)));
        }
        boolean looping() {
            return animation.playback()==DisplayAnimation.Playback.LOOP ||
                animation.playback()==DisplayAnimation.Playback.DEFAULT &&
                (timing.defaultPlayback()==DisplayAnimation.Playback.LOOP ||
                 timing.defaultPlayback()==DisplayAnimation.Playback.DEFAULT);
        }
        private Transformation farPose(int index) {
            if(!rig.changes(animation.animation(),index)) return null;
            distantFrame.prepare(this,animation.animation(),farPhase);
            var target=distantFrame.transforms[index];
            if(target!=null) return target;
            rig.pose(animation.animation(),index,farPhase,scratch);
            return distantFrame.snapshot(this,scratch,index,true);
        }
        void advance(long now,double distance) {
            Band old=band;
            band=band(distance,policy.lodDistance(),margin,old);
            if(deferred && (packet==null || packet.watching())) {
                deferred=false;
                for(var e:entities) bounds(e);
                // Only the returning parts need a snap. Other viewers may still
                // be interpolating the parent on their Ray or frame display.
                resetParts(now,0);
                return;
            }
            if(band==Band.ASLEEP) { setNext(this,packet!=null?Long.MAX_VALUE:now+10); return; }
            var current=state(now);
            if(current.finished() || old==Band.ASLEEP || seam || speed==0) {
                if(packet!=null) packet.syncPose();
                draw(current.progress(),0,false);
                seam=false;
                // The next server tick must present a narrow peak at the seam or wake.
                // Ordinary look-ahead would publish the pose after the peak instead.
                firstTurn=!current.finished() && speed!=0 &&
                    rig.sampleTicks(animation.animation(),current.progress(),period,2)==1;
                setNext(this,current.finished() || speed==0?Long.MAX_VALUE:now+1);
                return;
            }
            int clip=animation.animation();
            int base=policy.ticks(band==Band.NEAR?0:policy.lodDistance());
            int ticks=rig.sampleTicks(clip,current.progress(),period,
                interval(base,maxInterval,angularError,distance,speed));
            boolean closed=looping() && rig.closed(clip);
            int end=Math.max(1,(int)Math.ceil((1-current.progress())*period-1e-9));
            if(!closed) ticks=Math.min(ticks,end);
            // A two-tick cycle must publish the first peak on tick one. Looking
            // one tick ahead at that point would jump straight to the bind pose.
            boolean present=firstTurn || period<=2*policy.ticks(0)+1e-9;
            firstTurn=false;
            if(packet!=null) {
                int far=rig.sampleTicks(clip,current.progress(),period,policy.ticks(policy.lodDistance()));
                if(!closed) far=Math.min(far,end);
                if(!closed && ticks==end) packet.syncPose();
                else if(far<=ticks || !interpolate || present) packet.sample(ticks);
                else {
                    farPhase=!closed && far==end?1:state(now+far).progress();
                    packet.sample(far,farPose);
                }
            }
            if(!interpolate || present) draw(current.progress(),interpolate?ticks:0,false);
            else if(!closed && ticks==end) draw(1,ticks,false);
            else draw(state(now+ticks).progress(),ticks,false);
            setNext(this,now+ticks);
            seam=!closed && ticks==end;
        }
        void draw(double phase,int ticks,boolean all) {
            int clip=animation.animation();
            boolean reuse=!all && frame.prepare(this,clip,phase);
            for(int i=0;i<entities.size();i++) {
                if(!all && !rig.changes(clip,i)) continue;
                var e=entities.get(i);
                var value=all?scratch:frame.values[i];
                if(!reuse) rig.pose(clip,i,phase,value);
                int a=10*i;
                if(same(value,last,a)) {
                    // A pause or snap can interrupt interpolation to this same target.
                    if(all && ticks==0 && e.getInterpolationDuration()!=0) e.setInterpolationDuration(0);
                    continue;
                }
                System.arraycopy(value,0,last,a,10);
                if(e.getInterpolationDuration()!=ticks) e.setInterpolationDuration(ticks);
                // start_interpolation is a trigger. Repeating zero marks the
                // field dirty and resets the client's clock for each new target.
                if(ticks>0 || e.getInterpolationDelay()!=0) e.setInterpolationDelay(0);
                e.setTransformation(frame.snapshot(this,value,i,!all));
            }
        }
        PlaybackMath.State state(long now) { return PlaybackMath.at(timing,animation,start,now); }
        void reset() { reset(0); }
        void reset(int ticks) {
            long now=world.getGameTime();
            parentUntil=now+ticks;
            if(views!=null) views.reset(now,ticks);
            resetParts(now,ticks);
        }
        private void resetParts(long now,int ticks) {
            if(unobserved()) {
                deferred=true;
                band=Band.ASLEEP;
                setNext(this,packet!=null?Long.MAX_VALUE:now+10);
                return;
            }
            deferred=false;
            if(packet!=null) packet.syncPose();
            var value=state(now);
            draw(value.progress(),ticks,true);
            int clip=animation.animation();
            period=animation.speed()==DisplayAnimation.Speed.PAUSED?0:timing.seconds()*20/animation.speed().factor();
            speed=period==0?0:rig.speed(clip,packs.radius(model))*scale/period;
            long deadline=Long.MAX_VALUE;
            firstTurn=false;
            if(!value.finished() && speed!=0) {
                if(period<2 && shortClips.add(model.id()+"/"+clip))
                    plugin.getLogger().warning("Native "+model.id()+"/"+timing.name()+
                        " is shorter than two server ticks at playback speed "+animation.speed()+
                        ". A 20 Hz server cannot reproduce every motion peak.");
                int base=policy.ticks(0);
                int step=rig.sampleTicks(clip,value.progress(),period,base);
                firstTurn=ticks==0 && (step<base || base<Integer.MAX_VALUE &&
                    rig.sampleTicks(clip,value.progress(),period,base+1)<=base);
                deadline=ticks>0?initialDeadline(policy,now,ticks):now+step;
            }
            setNext(this,deadline);
            band=null;
            seam=false;
        }
        void requireAlive() {
            ExternalDisplays.requireMain();
            if(!groups.contains(this)) throw new IllegalStateException("Native group retired");
        }
        public String modelId() { ExternalDisplays.requireMain(); return model.id(); }
        public boolean virtual() { ExternalDisplays.requireMain(); return packet!=null; }
        public List<UUID> entityIds() {
            ExternalDisplays.requireMain();
            return entities.stream().map(DisplayPart::getUniqueId).toList();
        }
        public boolean isAlive() {
            ExternalDisplays.requireMain();
            if(!groups.contains(this)) return false;
            if(packet!=null) return !packet.closed;
            for(int i=0;i<entities.size();i++) if(!entities.get(i).isValid()) return false;
            return true;
        }
        public void playAnimation(String name) { requireAlive(); play(ApiBridge.named(model,name)); }
        public double progress() { requireAlive(); return state(world.getGameTime()).progress(); }
        public void play(DisplayAnimation choice) {
            requireAlive();
            timing=ApiBridge.animationInfo(model,ApiBridge.animation(model,choice.animation()));
            animation=choice;
            resume=null;
            start=world.getGameTime();
            reset();
        }
        public void pause() {
            requireAlive();
            if(animation.speed()==DisplayAnimation.Speed.PAUSED) return;
            elapsed=world.getGameTime()-start;
            resume=animation;
            animation=DisplayAnimation.paused(animation.animation(),progress());
            reset();
        }
        public void resume() {
            requireAlive();
            if(resume==null) return;
            animation=resume;
            resume=null;
            start=world.getGameTime()-elapsed;
            reset();
        }
        public void scale(float newScale) {
            requireAlive();
            if(scale==newScale) return;
            scale=WorldPreview.scale(newScale);
            Arrays.fill(last,Float.NaN);
            if(!unobserved()) for(var e:entities) bounds(e);
            reset();
        }
        public void onRetire(java.util.function.Consumer<Reason> listener) {
            requireAlive();
            this.listener=Objects.requireNonNull(listener);
        }
        public void interpolate(boolean enabled) {
            requireAlive();
            if(interpolate!=enabled) { interpolate=enabled; reset(); }
        }
        public void transform(org.joml.Vector3fc translation,org.joml.Quaternionfc rotation,float scale,int ticks) {
            requireAlive();
            if(ticks<0 || ticks>59 || !translation.isFinite() || !rotation.isFinite() ||
                !(rotation.lengthSquared()>1e-12f) || !Float.isFinite(rotation.lengthSquared()))
                throw new IllegalArgumentException("Invalid Native parent transform");
            WorldPreview.scale(scale);
            var normalized=frame.rotation.set(rotation).normalize();
            if(this.scale==scale && offset.equals(translation) && parent.equals(normalized)) {
                // Snap an in-flight parent transition once. Repeated identical
                // requests must not keep pushing the animation deadline back.
                if(ticks==0 && parentUntil>world.getGameTime()) reset();
                return;
            }
            boolean scaled=this.scale!=scale, wasCustom=customParent();
            this.scale=scale;
            offset.set(translation);
            parent.set(normalized);
            Arrays.fill(last,Float.NaN);
            if(!unobserved() && (scaled || wasCustom!=customParent())) for(var e:entities) bounds(e);
            reset(ticks);
        }
        public boolean move(Location location,int ticks) {
            requireAlive();
            var target=packet==null ? location.clone() : location;
            target.checkFinite();
            if(ticks<0 || ticks>59 || target.getWorld()!=world ||
                !world.isChunkLoaded(target.getBlockX()>>4,target.getBlockZ()>>4))
                throw new IllegalArgumentException("Native move needs a loaded chunk in the same world and 0..59 ticks");
            try {
                if(packet!=null) {
                    packet.moveLoaded(target);
                    if(views!=null) views.move(target,ticks);
                    if(entities.getFirst().getTeleportDuration()!=ticks)
                        for(var e:entities) e.setTeleportDuration(ticks);
                    if((at.getPitch()==0)!=(target.getPitch()==0)) for(var e:entities) bounds(e);
                } else for(var e:entities) {
                    if(e.getTeleportDuration()!=ticks) e.setTeleportDuration(ticks);
                    boolean upright=e.getPitch()==0;
                    if(!e.teleport(target.clone()) || !groups.contains(this) || !e.isValid()) {
                        retire(null,Reason.FAILURE);
                        return false;
                    }
                    // Bounds use a yaw-independent radius. Pitch crossing zero
                    // is the only orientation change affecting vanilla culling.
                    if(upright!=(e.getPitch()==0)) bounds(e);
                }
                at.setX(target.getX()); at.setY(target.getY()); at.setZ(target.getZ());
                at.setYaw(target.getYaw()); at.setPitch(target.getPitch());
                setNext(this,deadlineAfterMove(next,world.getGameTime()));
                return true;
            } catch(RuntimeException | Error error) { retire(null,Reason.FAILURE); throw error; }
        }
        public void visible(Player viewer,boolean show) {
            requireAlive();
            if(packet!=null) {
                if(!show) {
                    if(hidden==null) hidden=new HashSet<>();
                    hidden.add(viewer.getUniqueId());
                } else if(hidden!=null) hidden.remove(viewer.getUniqueId());
                if(views==null) packet.visible(viewer,show);
                else views.route(viewer);
            }
            else for(var e:entities) packs.visible(e,viewer,show);
            if(show && band==Band.ASLEEP) setNext(this,world.getGameTime());
        }
        boolean allowed(Player viewer) { return hidden==null || !hidden.contains(viewer.getUniqueId()); }
        void reserveView() {
            if(count>=total) throw new IllegalStateException("Native display budget exhausted");
            quota.checkCapacity(owner,1);
            count++;
            charges.merge(owner,1,Integer::sum);
        }
        void releaseView() {
            count--;
            charges.compute(owner,(k,n)->n==1?null:n-1);
        }
        public boolean supports(Representation kind) {
            requireAlive();
            return switch(kind) {
                case PARTS -> true;
                case FRAMES -> packet!=null && NativeViews.eligible(packs.frames(model.id()),animation,looping());
                case RAY -> packet!=null && packs.rayVariant(model.id())!=null;
            };
        }
        public void representation(Player viewer,Representation kind) {
            requireAlive();
            if(!supports(kind)) throw new IllegalArgumentException("Unavailable representation "+kind+" for "+model.id());
            if(!viewer.isOnline()) throw new IllegalArgumentException("Viewer is offline");
            if(kind==Representation.PARTS) { forget(viewer); return; }
            if(views==null) {
                var added=new NativeViews(this,packs,items);
                added.choose(viewer,kind);
                views=added;
                customViews.add(this);
            } else views.choose(viewer,kind);
        }
        void forget(Player viewer) {
            if(views==null) return;
            views.forget(viewer);
            if(views.size()==0) {
                customViews.remove(this);
                views=null;
            }
        }
        public Representation representation(Player viewer) {
            requireAlive();
            return views==null?Representation.PARTS:views.effective(viewer);
        }
        public List<UUID> entityIds(Player viewer) {
            var kind=representation(viewer);
            return kind==Representation.PARTS?entityIds():List.of(views.id(kind));
        }
        public void remove() { ExternalDisplays.requireMain(); retire(null,Reason.REMOVED); }
        void retire(UUID removed,Reason reason) {
            if(!groups.remove(this)) return;
            setNext(this,Long.MAX_VALUE);
            var queue=schedules.get(world);
            if(queue!=null && queue.isEmpty()) schedules.remove(world);
            if(views!=null) {
                customViews.remove(this);
                views.close();
                views=null;
            }
            count-=rig.groups();
            charges.compute(owner,(k,n)->n==rig.groups()?null:n-rig.groups());
            if(packet!=null) packet.close();
            else for(var e:entities) {
                byEntity.remove(e.getUniqueId());
                packs.forget(e.getUniqueId());
            }
            if(packet==null) for(var e:entities) try {
                if(!e.getUniqueId().equals(removed) && e.isValid()) e.remove();
            } catch(RuntimeException ex) { plugin.getLogger().warning("Cannot remove Native part: "+ex); }
            var callback=listener;
            listener=null;
            if(callback!=null) try { callback.accept(reason); }
            catch(RuntimeException | LinkageError ex) { plugin.getLogger().warning("Native retirement callback: "+ex); }
        }
    }
}

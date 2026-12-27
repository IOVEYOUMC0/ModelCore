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
    private final Map<UUID,Group> byEntity=new HashMap<>();
    private final Map<String,Integer> charges=new HashMap<>();
    private int count;
    private final List<Group> due=new ArrayList<>();
    private final Map<Player,Location> viewers=new IdentityHashMap<>();
    private final Frame frame=new Frame();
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
        for(var g:List.copyOf(groups)) {
            String id=g.model.id();
            int index=next.catalog().find(id);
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
            result+=g.rig.groups();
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
    void tick() {
        if(groups.isEmpty()) return;
        try {
            for(var g:groups) if(g.next!=Long.MAX_VALUE && g.world.getGameTime()>=g.next) due.add(g);
            for(var g:due) if(groups.contains(g)) {
                try {
                    var first=g.entities.getFirst();
                    if(!first.isValid()) { g.retire(null,NativeDisplay.Reason.PART_LOST); continue; }
                    double min=Double.POSITIVE_INFINITY;
                    // All parts share a chunk, visibility and view range. Paper already indexes their trackers.
                    for(var player:first.getTrackedBy()) {
                        if(!packs.ready(player) || !player.canSee(first) || player.getWorld()!=g.world) continue;
                        var location=viewers.computeIfAbsent(player,Player::getLocation);
                        min=Math.min(min,location.distanceSquared(g.at));
                    }
                    g.advance(g.world.getGameTime(),Math.sqrt(min));
                } catch(RuntimeException error) {
                    frame.clear();
                    plugin.getLogger().warning("Retiring Native group "+g.model.id()+": "+error);
                    g.retire(null,NativeDisplay.Reason.FAILURE);
                }
            }
        } finally { viewers.clear(); due.clear(); frame.clear(); }
    }

    // One bounded, tick-local entry for adjacent synchronized instances. Never share an
    // entity, delivery state or playback clock. Published transformations are never mutated.
    private static final class Frame {
        final float[][] values=new float[NativeRig.MAX_GROUPS][10];
        final Transformation[] transforms=new Transformation[NativeRig.MAX_GROUPS];
        final Vector3f offset=new Vector3f();
        final Quaternionf parent=new Quaternionf();
        NativeRig rig;
        int clip;
        double phase;
        float scale;

        boolean prepare(Group group,int clip,double phase) {
            if(rig==group.rig && this.clip==clip && this.phase==phase && scale==group.scale &&
                offset.equals(group.offset) && parent.equals(group.parent)) return true;
            clear();
            rig=group.rig;
            this.clip=clip;
            this.phase=phase;
            scale=group.scale;
            offset.set(group.offset);
            parent.set(group.parent);
            return false;
        }
        void clear() {
            if(rig!=null) Arrays.fill(transforms,0,rig.groups(),null);
            rig=null;
        }
    }

    static boolean same(float[] v,float[] last,int a) {
        boolean direct=true,opposite=true;
        for(int i=0;i<10;i++) {
            if(i<3 || i>6) { if(v[i]!=last[a+i]) return false; }
            else { direct&=v[i]==last[a+i]; opposite&=v[i]==-last[a+i]; }
        }
        return direct || opposite;
    }

    private final class Group implements NativeDisplay {
        final String owner;
        final Location at;
        final World world;
        final Catalog.Model model;
        NativeRig rig;
        final List<ItemDisplay> entities=new ArrayList<>();
        final float[] scratch=new float[10],last;
        final Quaternionf parent=new Quaternionf();
        final Vector3f offset=new Vector3f();
        java.util.function.Consumer<Reason> listener;
        boolean interpolate=true;
        Band band;
        boolean seam;
        long start,next,elapsed;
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
            for(int i=0;i<rig.groups();i++) {
                String path=NativeRig.path(model.id(),i);
                ItemStack stack=ItemStack.of(Material.PAPER);
                stack.editMeta(meta->meta.setItemModel(new NamespacedKey("modelcore",path)));
                ItemDisplay e=world.spawn(at,ItemDisplay.class,display->{
                    display.setVisibleByDefault(false);
                    display.setPersistent(false);
                    display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    display.setBillboard(Display.Billboard.FIXED);
                    display.setItemStack(stack);
                });
                if(!groups.contains(this) || !e.isValid()) {
                    e.remove();
                    throw new IllegalStateException("Native part spawn cancelled");
                }
                entities.add(e);
                byEntity.put(e.getUniqueId(),this);
            }
            reset();
            for(var e:entities) {
                requireAlive();
                bounds(e);
                packs.track(e);
            }
        }
        void bounds(ItemDisplay e) {
            packs.bounds(e,model,scale);
            if(!offset.equals(0,0,0) || !parent.equals(0,0,0,1)) {
                e.setDisplayHeight(0);
                e.setDisplayWidth(0);
            }
            e.setViewRange(Math.max(e.getViewRange(),(float)((policy.lodDistance()+margin)/64)));
        }
        void advance(long now,double distance) {
            Band old=band;
            band=band(distance,policy.lodDistance(),margin,old);
            if(band==Band.ASLEEP) { next=now+10; return; }
            int base=policy.ticks(band==Band.NEAR?0:policy.lodDistance());
            int ticks=interval(base,maxInterval,angularError,distance,speed);
            var current=state(now);
            if(current.finished() || old==Band.ASLEEP || seam) {
                draw(current.progress(),0,false);
                seam=false;
                next=current.finished()?Long.MAX_VALUE:now+1;
                return;
            }
            // Drive the client towards the next sample, not the already elapsed one. Never blend
            // over a clip seam, even when a short clip wraps multiple times during the interval.
            double remaining=(1-current.progress())*timing.seconds()*20/animation.speed().factor();
            int untilEnd=Math.max(1,(int)Math.ceil(remaining-1e-9));
            boolean loop=animation.playback()==DisplayAnimation.Playback.LOOP ||
                animation.playback()==DisplayAnimation.Playback.DEFAULT &&
                timing.defaultPlayback()==DisplayAnimation.Playback.LOOP;
            boolean closed=loop && rig.closed(animation.animation());
            // A closed loop has identical endpoints. Keep its cadence even if the first
            // packet went out one tick after spawn, avoiding an extra update at the seam.
            if(!closed) ticks=Math.min(ticks,untilEnd);
            if(!interpolate) draw(current.progress(),0,false);
            else if(!closed && ticks==untilEnd) draw(1,ticks,false);
            else draw(state(now+ticks).progress(),ticks,false);
            next=now+ticks;
            seam=!closed && ticks==untilEnd;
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
                if(!all && same(value,last,a)) continue;
                System.arraycopy(value,0,last,a,10);
                var transform=all?null:frame.transforms[i];
                if(transform==null) {
                    var rotation=new Quaternionf(parent).mul(value[3],value[4],value[5],value[6]).normalize();
                    var translation=new Vector3f(value[0],value[1],value[2]).mul(scale).rotate(parent).add(offset);
                    transform=new Transformation(translation,rotation,new Vector3f(value[7],value[8],value[9]).mul(scale),new Quaternionf());
                    if(!all) frame.transforms[i]=transform;
                }
                if(e.getInterpolationDuration()!=ticks) e.setInterpolationDuration(ticks);
                e.setInterpolationDelay(0);
                e.setTransformation(transform);
            }
        }
        PlaybackMath.State state(long now) { return PlaybackMath.at(timing,animation,start,now); }
        void reset() { reset(0); }
        void reset(int ticks) {
            long now=world.getGameTime();
            var value=state(now);
            draw(value.progress(),ticks,true);
            speed=timing.seconds()==0?0:rig.speed(animation.animation(),packs.radius(model))*scale*animation.speed().factor()/(20*timing.seconds());
            next=animation.speed()==DisplayAnimation.Speed.PAUSED || value.finished() || timing.seconds()==0 || speed==0
                ?Long.MAX_VALUE:now+Math.max(1,ticks);
            band=null;
            seam=false;
        }
        void requireAlive() {
            ExternalDisplays.requireMain();
            if(!groups.contains(this)) throw new IllegalStateException("Native group retired");
        }
        public String modelId() { ExternalDisplays.requireMain(); return model.id(); }
        public List<UUID> entityIds() {
            ExternalDisplays.requireMain();
            return entities.stream().map(ItemDisplay::getUniqueId).toList();
        }
        public boolean isAlive() {
            ExternalDisplays.requireMain();
            return groups.contains(this) && entities.stream().allMatch(Entity::isValid);
        }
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
            scale=WorldPreview.scale(newScale);
            for(var e:entities) bounds(e);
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
            this.scale=WorldPreview.scale(scale);
            offset.set(translation);
            parent.set(rotation).normalize();
            for(var e:entities) bounds(e);
            reset(ticks);
        }
        public boolean move(Location location,int ticks) {
            requireAlive();
            var target=location.clone();
            target.checkFinite();
            if(ticks<0 || ticks>59 || target.getWorld()!=world ||
                !world.isChunkLoaded(target.getBlockX()>>4,target.getBlockZ()>>4))
                throw new IllegalArgumentException("Native move needs a loaded chunk in the same world and 0..59 ticks");
            try {
                for(var e:entities) {
                    e.setTeleportDuration(ticks);
                    if(!e.teleport(target.clone()) || !groups.contains(this) || !e.isValid()) {
                        retire(null,Reason.FAILURE);
                        return false;
                    }
                    bounds(e);
                }
                at.setX(target.getX()); at.setY(target.getY()); at.setZ(target.getZ());
                if(next!=Long.MAX_VALUE) next=world.getGameTime();
                return true;
            } catch(RuntimeException | Error error) { retire(null,Reason.FAILURE); throw error; }
        }
        public void visible(Player viewer,boolean show) {
            requireAlive();
            for(var e:entities) packs.visible(e,viewer,show);
            if(show && band==Band.ASLEEP) next=world.getGameTime();
        }
        public void remove() { ExternalDisplays.requireMain(); retire(null,Reason.REMOVED); }
        void retire(UUID removed,Reason reason) {
            if(!groups.remove(this)) return;
            count-=rig.groups();
            charges.compute(owner,(k,n)->n==rig.groups()?null:n-rig.groups());
            for(var e:entities) {
                byEntity.remove(e.getUniqueId());
                packs.forget(e.getUniqueId());
            }
            for(var e:entities) try {
                if(!e.getUniqueId().equals(removed) && e.isValid()) e.remove();
            } catch(RuntimeException ex) { plugin.getLogger().warning("Cannot remove Native part: "+ex); }
            var callback=listener;
            listener=null;
            if(callback!=null) try { callback.accept(reason); }
            catch(RuntimeException | LinkageError ex) { plugin.getLogger().warning("Native retirement callback: "+ex); }
        }
    }
}

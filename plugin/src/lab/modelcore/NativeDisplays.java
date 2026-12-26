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
    private record Viewer(Player player, Location location) {}
    private final Map<World,List<Viewer>> viewers=new IdentityHashMap<>();

    NativeDisplays(Plugin plugin,PackPublisher packs,ExternalDisplays quota) {
        this.plugin=plugin;
        this.packs=packs;
        this.quota=quota;
        var c=plugin.getConfig();
        policy=new NativeMotion.Policy(c.getInt("native-motion.max-entities-per-model",64),
            c.getDouble("native-motion.updates-per-second",10),c.getDouble("native-motion.distance",48));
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
        if(!source.isEnabled()) throw new IllegalStateException("Owner disabled");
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
            if(!source.isEnabled() || !group.isAlive()) throw new IllegalStateException("Native spawn cancelled");
            return group;
        } catch(RuntimeException | Error e) {
            group.remove();
            throw e;
        }
    }
    void removed(UUID id) {
        var g=byEntity.get(id);
        if(g!=null) g.retire(id);
    }
    int clear(String owner) {
        int result=0;
        for(var g:List.copyOf(groups)) if(owner==null || owner.equals(g.owner)) {
            result+=g.rig.groups();
            g.remove();
        }
        return result;
    }
    private List<Viewer> locations(World world) {
        var result=new ArrayList<Viewer>();
        for(var player:world.getPlayers()) if(packs.ready(player)) result.add(new Viewer(player,player.getLocation()));
        return result;
    }
    void tick() {
        if(groups.isEmpty()) return;
        try {
            for(var g:groups) if(g.next!=Long.MAX_VALUE && g.world.getGameTime()>=g.next) due.add(g);
            for(var g:due) if(groups.contains(g)) {
                try {
                    double min=Double.POSITIVE_INFINITY;
                    // Group visibility is changed atomically for every part by visible().
                    for(var p:viewers.computeIfAbsent(g.world,this::locations)) {
                        double distance=p.location.distanceSquared(g.at);
                        if(distance<min && p.player.canSee(g.entities.getFirst())) min=distance;
                    }
                    int ticks=Double.isFinite(min)?policy.ticks(Math.sqrt(min)):0;
                    long now=g.world.getGameTime();
                    if(ticks==0) { g.next=now+10; g.sleeping=true; continue; }
                    var state=g.state(now);
                    boolean snap=g.sleeping || state.progress()<g.previous;
                    g.draw(state.progress(),snap?0:ticks,false);
                    g.sleeping=false;
                    g.next=state.finished()?Long.MAX_VALUE:now+ticks;
                } catch(RuntimeException error) {
                    plugin.getLogger().warning("Retiring Native group "+g.model.id()+": "+error);
                    g.remove();
                }
            }
        } finally { viewers.clear(); due.clear(); }
    }

    private final class Group implements NativeDisplay {
        final String owner;
        final Location at;
        final World world;
        final Catalog.Model model;
        final NativeRig rig;
        final List<ItemDisplay> entities=new ArrayList<>();
        final float[] value=new float[7];
        long start,next,elapsed;
        boolean sleeping;
        double previous;
        float scale;
        DisplayAnimation animation,resume;
        AnimationInfo timing;

        Group(String owner,Location at,Catalog.Model model,NativeRig rig,DisplayAnimation animation,float scale) {
            this.owner=owner; this.at=at; this.world=at.getWorld(); this.model=model;
            this.rig=rig; this.animation=animation; this.scale=scale;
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
            e.setViewRange(Math.max(e.getViewRange(),(float)(policy.lodDistance()/64)));
        }
        void draw(double phase,int ticks,boolean all) {
            for(int i=0;i<entities.size();i++) {
                if(!all && !rig.moving(i)) continue;
                var e=entities.get(i);
                rig.pose(animation.animation(),i,phase,value);
                var rotation=new Quaternionf(value[3],value[4],value[5],value[6]).normalize();
                var translation=new Vector3f(value[0],value[1],value[2]).mul(scale);
                e.setInterpolationDuration(ticks);
                e.setInterpolationDelay(0);
                e.setTransformation(new Transformation(translation,rotation,new Vector3f(scale),new Quaternionf()));
            }
            previous=phase;
        }
        PlaybackMath.State state(long now) { return PlaybackMath.at(timing,animation,start,now); }
        void reset() {
            long now=world.getGameTime();
            var value=state(now);
            draw(value.progress(),0,true);
            next=animation.speed()==DisplayAnimation.Speed.PAUSED || value.finished() || timing.seconds()==0
                ?Long.MAX_VALUE:now+policy.ticks(0);
            sleeping=false;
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
        public void visible(Player viewer,boolean show) {
            requireAlive();
            for(var e:entities) packs.visible(e,viewer,show);
            if(show && sleeping) next=world.getGameTime();
        }
        public void remove() { ExternalDisplays.requireMain(); retire(null); }
        void retire(UUID removed) {
            if(!groups.remove(this)) return;
            count-=rig.groups();
            charges.compute(owner,(k,n)->n==rig.groups()?null:n-rig.groups());
            for(var e:entities) {
                byEntity.remove(e.getUniqueId());
                packs.forget(e.getUniqueId());
            }
            for(var e:entities) if(!e.getUniqueId().equals(removed) && e.isValid()) e.remove();
        }
    }
}

package lab.modelcore;

import java.util.*;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.NativeDisplay.Representation;
import lab.modelcore.pack.NativeFrames;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static lab.modelcore.api.NativeDisplay.Representation.*;

/** Optional views of one Native clock. Each alternative has one private packet group,
 * regardless of its viewer count. No timers or entities per player. */
final class NativeViews {
    private final NativeDisplays.Group owner;
    private final PackPublisher packs;
    private final Items items;
    private final EnumMap<Representation,View> active=new EnumMap<>(Representation.class);
    private final Map<Player,Representation> preferences=new IdentityHashMap<>();
    private final Map<Player,Representation> layers=new IdentityHashMap<>();
    private boolean forcedParts;

    // Only immutable internal stacks are shared. The cache belongs to one generation.
    static final class Items {
        private record Key(String model,int clip,int frame) {}
        private final Map<Key,ItemStack> cache=new LinkedHashMap<>(64,.75f,true);
        void clear() { cache.clear(); }
        ItemStack frame(String model,int clip,int index) {
            var key=new Key(model,clip,index);
            var stack=cache.get(key);
            if(stack!=null) return stack;
            stack=ItemStack.of(Material.PAPER);
            stack.editMeta(meta->{
                meta.setItemModel(new NamespacedKey("modelcore",NativeFrames.path(model,clip)));
                var data=meta.getCustomModelDataComponent();
                data.setFloats(List.of((float)index));
                meta.setCustomModelDataComponent(data);
            });
            if(cache.size()>=1024) cache.remove(cache.keySet().iterator().next());
            cache.put(key,stack);
            return stack;
        }
    }

    NativeViews(NativeDisplays.Group owner,PackPublisher packs,Items items) {
        this.owner=owner;
        this.packs=packs;
        this.items=items;
        // An override may have been applied before the first alternative was requested.
        forcedParts=owner.controlled();
        if(owner.looks!=null) owner.looks.copyLayers(layers);
    }

    static boolean eligible(NativeFrames frames,DisplayAnimation animation,boolean looping) {
        return frames!=null && looping && animation.speed()==DisplayAnimation.Speed.NORMAL
            && frames.frameCount(animation.animation())>0;
    }
    boolean compatible() {
        View ray=active.get(RAY);
        return ray==null || ray.source.equals(packs.rayVariant(owner.model.id()));
    }
    /** Validate every reserved alternative before changing any source or cached item. */
    void changePage(Catalog.Model target) {
        var ray=active.get(RAY);
        var frames=active.get(FRAMES);
        var variant=ray==null?null:packs.rayVariant(target.id());
        if(ray!=null && (variant==null || !variant.clips().equals(target.clips()) ||
                !variant.motions().equals(target.motions())))
            throw new IllegalArgumentException("Missing matching Ray resource for "+target.id());
        if(frames!=null && packs.frames(target.id())==null)
            throw new IllegalArgumentException("Missing frame resource for "+target.id());
        for(var view:active.values()) {
            view.source=view.kind==RAY?variant:target;
            view.lastTag=view.lastClip=view.lastFrame=-1;
            view.next=0;
            owner.bounds(view.part,view.source);
        }
    }
    int size() { return active.size(); }
    UUID id(Representation kind) { return active.get(kind).part.getUniqueId(); }
    boolean selects(String selector) {
        for (var view : active.values()) if (RuntimeDiagnosis.selects(view.part.getUniqueId(), selector)) return true;
        return false;
    }
    Representation preference(Player viewer) { return preferences.getOrDefault(viewer,PARTS); }
    Representation effective(Player viewer) {
        if(forcedParts || owner.visual(viewer)!=owner) return PARTS;
        var kind=layers.getOrDefault(viewer,preference(viewer));
        if(owner.syncActive && kind==RAY) return PARTS;
        return kind==FRAMES && !active.get(FRAMES).enabled ? PARTS : kind;
    }
    record Observation(PacketDisplays.Group packet,RuntimeDiagnosis.Fallback fallback) {}
    Observation inspect(Player viewer) {
        var requested=layers.getOrDefault(viewer,preference(viewer));
        var actual=effective(viewer);
        var fallback=owner.visual(viewer)!=owner || requested!=preference(viewer)?RuntimeDiagnosis.Fallback.APPEARANCE:
            actual==requested?RuntimeDiagnosis.Fallback.NONE:forcedParts?RuntimeDiagnosis.Fallback.DYNAMIC:
            owner.syncActive && requested==RAY?RuntimeDiagnosis.Fallback.SYNC:RuntimeDiagnosis.Fallback.CLIP;
        return new Observation(actual==PARTS?null:active.get(actual).packet,fallback);
    }
    void choose(Player viewer,Representation kind) {
        var previous=preferences.get(viewer);
        if(previous==kind) return;
        // Reserve and initialize the new display before hiding anything. Failed creation
        // leaves the caller's previous view and existing audiences intact.
        reserve(kind);
        preferences.put(viewer,kind);
        route(viewer);
        trim(previous);
    }
    void reserve(Representation kind) {
        if(kind!=null && kind!=PARTS && !active.containsKey(kind)) {
            owner.reserveView();
            try { active.put(kind,new View(kind)); }
            catch(RuntimeException | Error e) { owner.releaseView(); throw e; }
        }
    }
    void layer(Player viewer,Representation kind) {
        var previous=kind==null?layers.remove(viewer):layers.put(viewer,kind);
        route(viewer);
        trim(previous);
    }
    void forget(Player viewer) {
        var previous=preferences.remove(viewer);
        if(previous==null) return;
        route(viewer);
        trim(previous);
    }
    void trim(Representation kind) {
        if(kind!=null && kind!=PARTS && !preferences.containsValue(kind) && !layers.containsValue(kind)) {
            var view=active.remove(kind);
            if(view!=null) view.close();
        }
    }
    void route(Player viewer) {
        boolean show=owner.allowed(viewer) && owner.visual(viewer)==owner;
        var selected=effective(viewer);
        // Per-connection preferences must not alter the public UUID visibility mask.
        owner.packet.recheck(viewer);
        for(var view:active.values()) view.packet.visible(viewer,show && selected==view.kind);
    }
    void forceParts() {
        if(forcedParts) return;
        forcedParts=true;
        reroute();
    }
    private void reroute() {
        for(var viewer:preferences.keySet()) route(viewer);
        for(var viewer:layers.keySet()) if(!preferences.containsKey(viewer)) route(viewer);
    }
    void clockChanged() {
        forcedParts=owner.controlled();
        for(var view:active.values()) {
            view.enabled=view.kind==RAY || owner.supports(FRAMES);
            view.next=0;
        }
        reroute();
    }
    void restorePreferences() {
        if(!forcedParts || owner.controlled()) return;
        forcedParts=false;
        reroute();
    }
    void reset(long now,int ticks) {
        boolean changed=false;
        for(var view:active.values()) {
            boolean before=view.enabled;
            view.enabled=view.kind==RAY || owner.supports(FRAMES);
            changed|=before!=view.enabled;
            if(view.enabled) {
                view.parent(ticks);
                view.refresh(now);
            }
        }
        if(changed) reroute();
    }
    void update(long now) {
        for(var view:active.values()) if(view.enabled && view.packet.watching() && now>=view.next)
            view.refresh(now);
    }
    void move(Location target,int ticks) {
        for(var view:active.values()) {
            var part=view.part;
            boolean upright=part.getPitch()==0;
            view.packet.moveLoaded(target);
            if(part.getTeleportDuration()!=ticks) part.setTeleportDuration(ticks);
            if(upright!=(target.getPitch()==0)) owner.bounds(part,view.source);
        }
    }
    void close() {
        for(var view:active.values()) view.close();
        active.clear();
        preferences.clear();
        layers.clear();
    }

    private final class View {
        final Representation kind;
        Catalog.Model source;
        final PacketDisplays.Group packet;
        final DisplayPart part;
        boolean enabled=true;
        long next;
        int lastClip=-1,lastFrame=-1,lastTag=-1;

        View(Representation kind) {
            this.kind=kind;
            source=kind==RAY?Objects.requireNonNull(packs.rayVariant(owner.model.id())):owner.model;
            packet=packs.virtual.create(owner.at,(g,reason)->owner.retire(null,reason),()->next=0);
            packet.cost=new SceneCosts.Key(owner.owner,source.id(),kind.name(),"world");
            packet.inherit(owner.packet);
            try {
                packet.following=owner.packet.following;
                packet.privateConnections();
                part=packet.add(item(owner.world.getGameTime()),transform());
                part.setTeleportDuration(owner.entities.getFirst().getTeleportDuration());
                owner.bounds(part,source);
                packet.track();
            } catch(RuntimeException | Error e) {
                packet.close();
                throw e;
            }
        }
        Transformation transform() {
            return new Transformation(owner.offset,owner.parent,new Vector3f(owner.scale),new Quaternionf());
        }
        void parent(int ticks) {
            var value=transform();
            if(!value.equals(part.getTransformation())) {
                part.setInterpolationDuration(ticks);
                if(ticks>0) part.setInterpolationDelay(0);
                part.setTransformation(value);
                owner.bounds(part,source);
            } else if(ticks==0 && part.getInterpolationDuration()!=0) part.setInterpolationDuration(0);
        }
        ItemStack item(long now) {
            if(kind==RAY) {
                var carrier=PlaybackMath.carrier(owner.timing,owner.animation,owner.start,now);
                next=carrier.next();
                int tag=carrier.tag().encode();
                if(lastTag==tag) return null;
                var stack=packs.carriers.apply(source,carrier.tag());
                lastTag=tag;
                return stack;
            }
            int clip=owner.animation.animation();
            var frames=packs.frames(source.id());
            long elapsed=Math.max(0,now-owner.start);
            int step=20/frames.fps();
            int index=owner.syncActive?frames.frame(clip,owner.syncPhase()):frames.frameAtTick(clip,elapsed);
            next=owner.syncActive?now:now+step-elapsed%step;
            if(lastClip==clip && lastFrame==index) return null;
            var stack=items.frame(source.id(),clip,index);
            lastClip=clip;
            lastFrame=index;
            return stack;
        }
        void refresh(long now) {
            var stack=item(now);
            // DisplayPart.publish compares the final item once, including within-tick reversals.
            if(stack!=null) part.setItemStack(stack);
        }
        void close() {
            try { packet.close(); }
            finally { owner.releaseView(); }
        }
    }
}

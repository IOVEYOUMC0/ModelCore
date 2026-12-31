package lab.modelcore.ce;

import java.util.*;
import java.util.function.*;
import lab.modelcore.FurnitureRuntime.*;
import lab.modelcore.api.BoneOverride;
import lab.modelcore.api.DisplayAnimation;
import net.momirealms.craftengine.core.entity.furniture.Furniture;
import net.momirealms.craftengine.core.entity.furniture.element.*;
import net.momirealms.craftengine.core.entity.player.Player;
import net.momirealms.craftengine.core.plugin.CraftEngine;
import net.momirealms.craftengine.core.plugin.config.*;
import net.momirealms.craftengine.core.plugin.context.*;
import net.momirealms.craftengine.core.registry.BuiltInRegistries;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Location;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Uses CE's own section, condition parser, placement and element lifecycle. */
final class CraftElements implements FurnitureElementConfigFactory<CraftElements.Element> {
    private final CraftFurniture bridge;
    private static final Set<String> FIELDS=Set.of("type","id","model","animation","backend","scale","speed",
        "position","pitch","yaw","rotation","condition","conditions");
    static void register(CraftFurniture bridge) {
        var key=Key.of("modelcore","model");
        if(BuiltInRegistries.FURNITURE_ELEMENT_TYPE.getValue(key)!=null)
            throw new IllegalStateException("Element key modelcore:model is occupied");
        FurnitureElementConfigs.register(key,new CraftElements(bridge));
    }
    CraftElements(CraftFurniture bridge) { this.bridge=bridge; }
    private static IllegalArgumentException invalid(ConfigSection section,String key,String detail) {
        return new IllegalArgumentException(section.assemblePath(key)+" "+detail);
    }
    private static float angle(ConfigSection section,String key) {
        float value=section.getFloat(key,0);
        if(!Float.isFinite(value) || Math.abs(value)>3600) throw invalid(section,key,"expected degrees within +/-3600");
        return value;
    }
    @Override public Config create(ConfigSection section) {
        for(String field:section.keySet()) if(!FIELDS.contains(field)) throw invalid(section,field,"unknown ModelCore option");
        var model=section.getNonNullString("model");
        if(!model.matches("[a-zA-Z0-9_.-]+")) throw invalid(section,"model","expected a ModelCore catalog ID");
        var animation=section.getString("animation","");
        if(animation.length()>256 || !animation.isEmpty() && animation.isBlank()) throw invalid(section,"animation","invalid name");
        var backend=section.getString("backend","auto").toLowerCase(Locale.ROOT);
        if(!Set.of("auto","native","parts").contains(backend))
            throw invalid(section,"backend","requires auto, native or parts (private Native motion)");
        var match=java.util.regex.Pattern.compile("(\\d+)\\D*$").matcher(section.path());
        var element=section.getString("id",match.find()?"element-"+match.group(1):"element-0");
        if(!element.matches("[a-zA-Z0-9_.-]{1,96}") || element.equals("blueprint"))
            throw invalid(section,"id","expected a unique element ID other than blueprint");
        float scale=section.getFloat("scale",1);
        if(!(scale>=.1f && scale<=16)) throw invalid(section,"scale","expected 0.1..16");
        double speed=section.getDouble("speed",1);
        var rate=Arrays.stream(DisplayAnimation.Speed.values()).filter(s->s.factor()==speed).findFirst()
            .orElseThrow(()->invalid(section,"speed","expected 0, .25, .5, .75, 1, 1.5, 2 or 3"));
        var pos=section.getVector3f("position",new Vector3f());
        if(!pos.isFinite() || Math.max(Math.abs(pos.x),Math.max(Math.abs(pos.y),Math.abs(pos.z)))>64)
            throw invalid(section,"position","expected local block axes within +/-64");
        var q=section.getQuaternion("rotation",new Quaternionf());
        if(!q.isFinite() || !(q.lengthSquared()>1e-12f && Float.isFinite(q.lengthSquared())))
            throw invalid(section,"rotation","expected a finite nonzero quaternion");
        var spec=new Spec(element,model,animation,rate,scale,new BoneOverride.Rotation(q.x,q.y,q.z,q.w),section.path(),false);
        List<Condition<PlayerContext>> conditions=section.getSectionList(ConfigKeys.of("condition(s)"),CommonConditions::fromConfig);
        Predicate<PlayerContext> predicate=conditions.isEmpty()?ConditionalFurnitureElement.ALWAYS_VISIBLE:
            context->conditions.stream().allMatch(condition->condition.test(context));
        return new Config(bridge,spec,pos.x,pos.y,pos.z,angle(section,"pitch"),angle(section,"yaw"),predicate);
    }
    record Config(CraftFurniture bridge,Spec spec,float x,float y,float z,float pitch,float yaw,
                  Predicate<PlayerContext> condition) implements FurnitureElementConfig<Element> {
        public Element create(Furniture furniture) { return new Element(this,furniture); }
        public Class<Element> elementClass() { return Element.class; }
    }
    static final class Element implements ConditionalFurnitureElement,Target {
        private final Config config;
        private final Furniture furniture;
        private final Set<Player> requested=Collections.newSetFromMap(new IdentityHashMap<>());
        private volatile boolean active;
        private volatile long generation;
        Element(Config config,Furniture furniture) {
            this.config=config;
            this.furniture=furniture;
            // Some rebuilds publish a new snapshot without calling activate again.
            activate();
        }
        public Object key() { return this; }
        public Spec spec() { return config.spec; }
        public Furniture furniture() { return furniture; }
        public Predicate<PlayerContext> condition() { return config.condition; }
        public boolean active() { return active && config.bridge.open(); }
        public long generation() { return generation; }
        public synchronized void activate() {
            if(active || !config.bridge.open()) return;
            generation++;
            active=true;
            config.bridge.submit(this);
        }
        public synchronized void deactivate() {
            if(!active) return;
            active=false;
            requested.clear();
            config.bridge.submit(this);
        }
        public void gatherInteractableEntityId(IntConsumer ignored) {
            // Visual-only. CE owns the host, colliders, interactions and seats.
        }
        // CE's default show evaluates the condition immediately. A tracking
        // callback may be on a network thread, so only record intent here.
        // viewers() applies the condition on Paper before granting access.
        @Override public void show(Player viewer) { showInternal(viewer); }
        @Override public boolean conditional() { return config.condition!=ALWAYS_VISIBLE; }
        public synchronized void showInternal(Player viewer) {
            if(active() && requested.add(viewer)) config.bridge.submit(this);
        }
        public synchronized void hide(Player viewer) {
            if(requested.remove(viewer)) config.bridge.submit(this);
        }
        public synchronized void update(Player viewer) {
            if(active() && requested.contains(viewer)) config.bridge.submit(this);
        }
        public synchronized void quit(org.bukkit.entity.Player viewer) {
            requested.removeIf(p->p.platformPlayer()==viewer);
        }
        public Set<org.bukkit.entity.Player> viewers() {
            List<Player> snapshot;
            synchronized(this) {
                if(requested.isEmpty()) return Set.of();
                snapshot=List.copyOf(requested);
            }
            Set<org.bukkit.entity.Player> result=Collections.newSetFromMap(new IdentityHashMap<>());
            for(var p:snapshot) {
                if(!(p.platformPlayer() instanceof org.bukkit.entity.Player viewer) || !viewer.isOnline()) {
                    synchronized(this) { requested.remove(p); }
                    continue;
                }
                if(canSee(p)) synchronized(this) {
                    if(active() && requested.contains(p)) result.add(viewer);
                }
            }
            return result;
        }
        public Anchor resolve() {
            if(!active() || !(furniture.metaDataEntity().platformEntity() instanceof org.bukkit.entity.Entity host) ||
                    !host.isValid() || !furniture.isValid()) return null;
            var owner=CraftEngine.instance().furnitureManager().loadedFurnitureByMetaEntityId(host.getEntityId());
            if(owner!=furniture || !owner.elements().contains(this)) return null;
            var pos=owner.placement().elementPosition(new Vector3f(config.x,config.y,config.z),config.pitch,config.yaw);
            if(!pos.world().uuid().equals(host.getWorld().getUID())) return null;
            return new Anchor(host,owner.currentVariant(),new Location(host.getWorld(),pos.x(),pos.y(),pos.z(),pos.yRot(),pos.xRot()));
        }
    }
}

package lab.modelcore.api;

import java.util.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import static lab.modelcore.api.ModelRole.Type.*;

/**
 * Caller-owned logical values, on the display owner thread. One state can drive multiple projections
 * and read-only menu frames. No per-tick listener. Call apply after edits and close each projection
 * on replacement. The instance owns only the named attachment slots and parameter track keys.
 */
public final class ModelParameters {
    public record Frame(String modelId,String action,double phase,Map<String,ItemStack> items,List<String> limitations) {
        public Frame {
            Objects.requireNonNull(modelId);
            Objects.requireNonNull(action);
            if(!(phase>=0 && phase<=1)) throw new IllegalArgumentException("Expected phase in 0..1");
            items=copy(items);
            limitations=List.copyOf(limitations);
        }
        @Override public Map<String,ItemStack> items() { return copy(items); }
        private static Map<String,ItemStack> copy(Map<String,ItemStack> source) {
            var result=new HashMap<String,ItemStack>();
            source.forEach((k,v)->result.put(k,v.clone()));
            return Map.copyOf(result);
        }
    }
    private final ModelRole role;
    private final Map<String,AnimationDriver> values=new TreeMap<>();
    private final Map<String,ItemStack> items=new TreeMap<>();
    private final Map<String,Long> revisions=new HashMap<>();
    private long revision;
    public ModelParameters(ModelRole role) {
        this.role=Objects.requireNonNull(role);
        if(!role.ready()) throw new IllegalArgumentException("Inactive role "+role.role()+" "+role.issues());
    }
    private ModelRole.Parameter definition(String key) {
        var spec=role.parameters().get(key);
        if(spec==null) throw new IllegalArgumentException("Unknown parameter "+key);
        return spec;
    }
    /** Resolve one role target without mutating the instance. */
    public ModelRole.Parameter parameter(String key) { return definition(key); }
    /** Normalized progress. Source and menu both see the exact endpoint at 1. */
    public ModelParameters set(String key,double value) {
        if(definition(key).type()!=PROGRESS || !(value>=0 && value<=1))
            throw new IllegalArgumentException("Expected a progress parameter in 0..1: "+key);
        return number(key,value);
    }
    public ModelParameters set(String key,boolean value) {
        var type=definition(key).type();
        if(type!=BOOLEAN && type!=VISIBILITY) throw new IllegalArgumentException("Expected a flag: "+key);
        return number(key,value?1:0);
    }
    private ModelParameters number(String key,double value) {
        var driver=values.get(key);
        if(driver!=null && driver.snapshot().position()==value) return this;
        values.computeIfAbsent(key,k->Drivers.progress()).setProgress(value);
        revisions.put(key,++revision);
        return this;
    }
    /** Pass null to detach the item. */
    public ModelParameters item(String key,ItemStack item) {
        if(definition(key).type()!=ITEM) throw new IllegalArgumentException("Expected an item: "+key);
        if(item==null) items.remove(key);
        else items.put(key,item.clone());
        revisions.put(key,++revision);
        return this;
    }
    public double value(String key) {
        if(!values.containsKey(key)) throw new IllegalArgumentException("Unset scalar "+key);
        return values.get(key).snapshot().position();
    }
    private boolean action(String key) {
        var type=definition(key).type();
        return type==PROGRESS || type==BOOLEAN;
    }
    private String primary() {
        return values.keySet().stream().filter(this::action).filter(k->role.actions().containsKey(definition(k).target()))
            .max(Comparator.<String,Boolean>comparing(k->definition(k).menu())
                .thenComparingInt(k->definition(k).priority()).thenComparing(Comparator.naturalOrder())).orElse("");
    }
    public Frame frame() {
        var limitations=new ArrayList<String>();
        var icons=new HashMap<String,ItemStack>();
        var selected=primary();
        for(String key:values.keySet()) if(!key.equals(selected)) limitations.add(key+": not represented by the menu clip");
        items.forEach((k,v)->icons.put(definition(k).target(),v));
        return new Frame(role.modelId(),selected.isEmpty()?"":role.actions().get(definition(selected).target()).clip(),
            selected.isEmpty()?0:value(selected),icons,limitations);
    }

    /** Reduced representations never claim support for independent layers or physical item mounts. */
    public RuntimeSupport inspect(ModelDisplay display,NativeDisplay.Representation kind) {
        Objects.requireNonNull(kind);
        if(!display.isAlive()) return new RuntimeSupport(RuntimeSupport.Status.RETIRED,kind.name(),"Display retired");
        role.check(display);
        if(display instanceof NativeDisplay n) {
            if(!n.supports(kind)) return new RuntimeSupport(RuntimeSupport.Status.MISSING_RESOURCE,kind.name(),
                "No compatible "+kind+" resource for this clip and transport");
        } else if(kind!=NativeDisplay.Representation.RAY) {
            return new RuntimeSupport(RuntimeSupport.Status.REQUIRES_NATIVE,kind.name(),"Native display required");
        }
        var reasons=new ArrayList<String>();
        for(var e:role.parameters().entrySet()) {
            var p=e.getValue();
            boolean scalar=action(e.getKey());
            if(!(scalar?role.actions():role.slots()).containsKey(p.target())) {
                reasons.add(e.getKey()+" missing "+p.target());
                continue;
            }
            if(kind==NativeDisplay.Representation.PARTS && display instanceof NativeDisplay n) {
                var feature=scalar?ModelCoreService.Feature.RUNTIME_ANIMATION:
                    p.type()==ITEM?ModelCoreService.Feature.DYNAMIC_ATTACHMENTS:ModelCoreService.Feature.VIEWER_APPEARANCE;
                var support=n.runtimeSupport(feature);
                if(!support.supported()) reasons.add(e.getKey()+" "+support.detail());
            } else if(!scalar) reasons.add(e.getKey()+" needs Native PARTS");
        }
        if(kind==NativeDisplay.Representation.FRAMES)
            reasons.add("Baked loop samples only. Use a sync binding for a discrete loop or PARTS for independent values");
        if(kind==NativeDisplay.Representation.RAY)
            reasons.add("One catalog clip at quantized phase. Requires a compatible client pack");
        return new RuntimeSupport(reasons.isEmpty()?RuntimeSupport.Status.SUPPORTED:RuntimeSupport.Status.APPROXIMATE,
            kind.name(),String.join(", ",reasons));
    }
    /** Map visibility flags into an ordinary removable viewer appearance. */
    public ViewerAppearance appearance() {
        var nodes=new ArrayList<ViewerAppearance.Visibility>();
        for(String key:values.keySet()) {
            var p=definition(key);
            var slot=role.slots().get(p.target());
            if(p.type()==VISIBILITY && slot!=null)
                nodes.add(new ViewerAppearance.Visibility(slot.node(),true,value(key)>0));
        }
        return new ViewerAppearance("","",null,nodes,Map.of());
    }

    public Projection project(ModelDisplay display) {
        role.check(display);
        return new Projection(display);
    }
    /** Opt into the discrete loop path for one progress channel. Call apply after set().
     * The caller chooses FRAMES for compatible viewers. A projection never forces a representation.
     * The private binding is closed with this projection and uses silent absolute progress writes. */
    public Projection projectLoop(NativeDisplay display,AnimationSync sync,Plugin owner,String groupId,String key) {
        role.check(display);
        var p=definition(key);
        var a=role.actions().get(p.target());
        if(p.type()!=PROGRESS || a==null) throw new IllegalArgumentException("Expected a mapped progress loop");
        var binding=Binding.progress(a.clip());
        var plan=sync.inspect(display,binding,NativeDisplay.Representation.FRAMES);
        if(!plan.supported()) throw new UnsupportedOperationException(plan.reason());
        var projection=new Projection(display);
        var group=sync.create(owner,groupId,Drivers.progress(value(key)));
        try {
            projection.loop=group.bind(display,binding);
            projection.clock=group;
            projection.primary=key;
            return projection;
        } catch(RuntimeException failure) {
            group.close();
            throw failure;
        }
    }
    public final class Projection implements AutoCloseable {
        private final ModelDisplay display;
        private final Map<String,AnimationController.Handle> layers=new HashMap<>();
        private final Map<String,ModelAttachment> mounts=new HashMap<>();
        private final Map<String,Long> applied=new HashMap<>();
        private String primary="";
        private SyncGroup clock;
        private SyncBinding loop;
        private boolean closed;
        private Projection(ModelDisplay display) { this.display=display; }
        /** One apply per input batch. No playback event fires on seek. Returns per-parameter limitations. */
        public Map<String,String> apply() {
            if(closed || !display.isAlive()) throw new IllegalStateException("Projection retired");
            role.check(display);
            var issues=new TreeMap<String,String>();
            var nativeView=display instanceof NativeDisplay n?n:null;
            if(loop!=null && !loop.active()) throw new IllegalStateException("Loop binding expired");
            boolean layered=loop==null && nativeView!=null && role.runtime();
            var chosen=loop!=null?primary:layered?"":primary();
            for(String key:new TreeSet<>(revisions.keySet())) {
                var p=definition(key);
                if(p.type()==VISIBILITY) { issues.put(key,"Use show(owner, viewer, priority) for this viewer layer"); continue; }
                if(action(key) && !layered && !key.equals(chosen)) {
                    issues.put(key,"Only the selected action is available on this backend"); continue;
                }
                if(Objects.equals(revisions.get(key),applied.get(key)) &&
                        (p.type()==ITEM?(!items.containsKey(key) || mounts.get(key).active()):
                            layered?layers.get(key).active():key.equals(primary))) continue;
                try {
                    if(p.type()==ITEM) {
                        if(nativeView==null || !role.slots().containsKey(p.target())) {
                            issues.put(key,"Requires a Native item slot"); continue;
                        }
                        if(items.containsKey(key)) {
                            var existing=nativeView.attachments().get(p.target());
                            if(existing!=null && existing!=mounts.get(key)) {
                                issues.put(key,"Slot already owned"); continue;
                            }
                            mounts.put(key,role.attach(nativeView,p.target(),items.get(key)));
                        } else {
                            var old=mounts.remove(key);
                            if(old!=null && old.active()) old.close();
                        }
                    } else {
                        var a=role.actions().get(p.target());
                        if(a==null) { issues.put(key,"Missing action "+p.target()); continue; }
                        if(loop!=null) {
                            clock.setProgress(value(key));
                        } else if(layered) {
                            var h=layers.get(key);
                            if(h==null || !h.active()) {
                                h=display.controller().play(new AnimationController.Track("modelcore:parameter/"+p.layer(),
                                    a.clip(),AnimationController.Loop.HOLD,AnimationController.Blend.OVERRIDE,
                                    p.priority(),"",1,1,0,false));
                                layers.put(key,h);
                                h.pause();
                            }
                            h.seek(value(key)*a.seconds());
                        } else {
                            if(a.index()<0) { issues.put(key,"Selected clip is on a different page"); continue; }
                            display.play(DisplayAnimation.paused(a.index(),value(key)));
                            primary=key;
                        }
                    }
                    applied.put(key,revisions.get(key));
                } catch(IllegalArgumentException | IllegalStateException | UnsupportedOperationException ex) {
                    issues.put(key,String.valueOf(ex.getMessage()));
                }
            }
            return Map.copyOf(issues);
        }
        /** Caller owns this connection-scoped handle. Refresh with handle.update(appearance(), priority). */
        public ViewerAppearance.Handle show(Plugin owner,Player viewer,int priority) {
            if(closed || !(display instanceof NativeDisplay n))
                throw new UnsupportedOperationException("Requires a live Native projection");
            return n.appearance(owner,viewer,priority,appearance());
        }
        @Override public void close() {
            if(closed) return;
            closed=true;
            if(clock!=null && clock.active()) clock.close();
            if(display.isAlive()) {
                for(var h:layers.values()) if(h.active()) h.close();
                for(var h:mounts.values()) if(h.active()) h.close();
            }
            mounts.clear();
            layers.clear();
            applied.clear();
        }
    }
}

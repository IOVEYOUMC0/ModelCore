package lab.modelcore.api;

import java.util.*;
import java.util.function.Predicate;

/**
 * Immutable ranges and bindings for an authored model. A Values object belongs to its
 * caller. Keep one instance and, only when needed, one child per observer. Drop a child
 * on disconnect. No player references, scheduler or automatic network writes are retained.
 * Use ModelParameters for the actual role, item and layered animation projection.
 */
public final class ParameterBindings {
    public enum Type { NUMBER, BOOLEAN, CHOICE }
    public record Spec(Type type,Object initial,double min,double max,String unit,List<String> choices) {
        public Spec {
            Objects.requireNonNull(type);
            Objects.requireNonNull(unit);
            choices=List.copyOf(choices);
            if(!Double.isFinite(max-min) || !(min<max) || unit.length()>48 || choices.size()>128 ||
                    choices.stream().anyMatch(v->v.isBlank() || v.length()>80) ||
                    new HashSet<>(choices).size()!=choices.size() || (type==Type.CHOICE)==choices.isEmpty())
                throw new IllegalArgumentException("Invalid parameter range, unit or choices");
            initial=validate("default",type,initial,min,max,choices);
        }
        private static Object validate(String key,Type type,Object value,double min,double max,List<String> choices) {
            if(type==Type.BOOLEAN && value instanceof Boolean || type==Type.CHOICE && value instanceof String s && choices.contains(s))
                return value;
            if(type==Type.NUMBER && value instanceof Number n && n.doubleValue()>=min && n.doubleValue()<=max)
                return n.doubleValue();
            throw new IllegalArgumentException(key+" expected "+switch(type) {
                case NUMBER -> min+".."+max;
                case CHOICE -> choices.toString();
                case BOOLEAN -> "true or false";
            }+", got "+value);
        }
        public Object check(String key,Object value) { return validate(key,type,value,min,max,choices); }
    }
    public static Builder model(String id) { return new Builder(id); }
    public static final class Builder {
        private final String id;
        private final Map<String,Spec> specs=new LinkedHashMap<>();
        private final Map<String,String> aliases=new LinkedHashMap<>();
        private final Map<Map<String,Object>,String> variants=new LinkedHashMap<>();
        private final Map<String,String> targets=new LinkedHashMap<>();
        private Builder(String id) { this.id=resource(id); }
        private void unique(String key) {
            if(!key.matches("[a-z][a-z0-9_.-]{0,63}") || specs.size()+aliases.size()>=128 ||
                    specs.containsKey(key) || aliases.containsKey(key))
                throw new IllegalArgumentException("Duplicate, excessive or invalid parameter "+key);
        }
        public Builder number(String name,double min,double max,double initial,String unit) {
            unique(name);
            specs.put(name,new Spec(Type.NUMBER,initial,min,max,unit,List.of()));
            return this;
        }
        public Builder flag(String name,boolean initial) {
            unique(name);
            specs.put(name,new Spec(Type.BOOLEAN,initial,0,1,"",List.of()));
            return this;
        }
        public Builder choice(String name,String initial,String... values) {
            unique(name);
            specs.put(name,new Spec(Type.CHOICE,initial,0,1,"",List.of(values)));
            return this;
        }
        /** A second name for an existing input. Forward references are checked at build. */
        public Builder alias(String name,String source) {
            unique(name);
            aliases.put(name,Objects.requireNonNull(source));
            return this;
        }
        /** Bind to a role progress, visibility or boolean input. */
        public Builder bind(String name,String roleInput) {
            if(roleInput.isBlank() || targets.size()>=128 || targets.putIfAbsent(roleInput,name)!=null)
                throw new IllegalArgumentException("Duplicate or invalid role target "+roleInput);
            return this;
        }
        /** Declare a complete combination of the material keys, including the default case. */
        public Builder variant(String model,Map<String,?> when) {
            if(when.isEmpty() || variants.size()>=128 || variants.putIfAbsent(Map.copyOf(when),resource(model))!=null)
                throw new IllegalArgumentException("Invalid or duplicate material variant "+when);
            return this;
        }
        public ParameterBindings build() { return build(id->true); }
        /** Use api.model(id).isPresent() here after a publication, including when rebinding. */
        public ParameterBindings build(Predicate<String> available) { return new ParameterBindings(this,available); }
    }
    private final String model;
    private final Map<String,Spec> specs;
    private final Map<String,String> aliases,targets;
    private final Set<String> keys;
    private final Map<Map<String,Object>,String> variants;
    private static String resource(String id) {
        if(id==null || id.isBlank() || id.length()>256) throw new IllegalArgumentException("Invalid model "+id);
        return id;
    }
    private ParameterBindings(Builder b,Predicate<String> available) {
        model=b.id;
        specs=Map.copyOf(b.specs);
        var resolved=new HashMap<String,String>();
        for(String name:b.aliases.keySet()) {
            String next=name;
            var seen=new LinkedHashSet<String>();
            while(b.aliases.containsKey(next)) {
                if(!seen.add(next)) throw new IllegalArgumentException("Parameter cycle "+seen+" -> "+next);
                next=b.aliases.get(next);
            }
            if(!specs.containsKey(next)) throw new IllegalArgumentException(name+" missing source "+next);
            resolved.put(name,next);
        }
        aliases=Map.copyOf(resolved);
        targets=Map.copyOf(b.targets);
        for(var key:targets.values()) if(spec(key).type==Type.CHOICE)
            throw new IllegalArgumentException("Use a material variant for choice "+key);
        keys=b.variants.isEmpty()?Set.of():Set.copyOf(b.variants.keySet().iterator().next().keySet());
        int size=1;
        for(var name:keys) {
            var s=spec(name);
            if(aliases.containsKey(name) || s.type==Type.NUMBER)
                throw new IllegalArgumentException("Use a canonical choice or flag as material key "+name);
            size*=s.type==Type.BOOLEAN?2:s.choices.size();
            if(size>128) throw new IllegalArgumentException("Material table exceeds 128 combinations");
        }
        variants=Map.copyOf(b.variants);
        if(!keys.isEmpty() && variants.size()!=size)
            throw new IllegalArgumentException("Expected all "+size+" material combinations of "+keys);
        for(var row:variants.keySet()) {
            if(!keys.equals(row.keySet())) throw new IllegalArgumentException("Expected material keys "+keys);
            row.forEach((k,v)->spec(k).check(k,v));
        }
        var ids=new LinkedHashSet<>(variants.values());
        ids.add(model);
        for(var id:ids) if(!available.test(id))
            throw new IllegalArgumentException("Missing model "+id+". Compile and publish the material variant first");
    }
    public Map<String,Spec> specs() { return specs; }
    private String resolve(String key) {
        String name=aliases.getOrDefault(key,key);
        if(!specs.containsKey(name)) throw new IllegalArgumentException("Unknown parameter "+key);
        return name;
    }
    public Spec spec(String key) { return specs.get(resolve(key)); }
    public Values instance() { return new Values(null); }
    public final class Values {
        private final Values parent;
        private final Map<String,Object> edits=new HashMap<>();
        private Values(Values parent) { this.parent=parent; }
        public Values observer() {
            if(parent!=null) throw new IllegalStateException("Observers inherit directly from the instance");
            return new Values(this);
        }
        public Values set(String key,Object value) {
            String name=resolve(key);
            edits.put(name,specs.get(name).check(key,value));
            return this;
        }
        public Values clear(String key) { edits.remove(resolve(key)); return this; }
        public Values clear() { edits.clear(); return this; }
        public Object get(String key) {
            String name=resolve(key);
            var local=edits.get(name);
            return local!=null?local:parent==null?specs.get(name).initial:parent.get(name);
        }
        public double number(String key) {
            if(spec(key).type!=Type.NUMBER) throw new IllegalArgumentException("Expected number "+key);
            return (double)get(key);
        }
        public double fraction(String key) {
            var s=spec(key);
            return (number(key)-s.min)/(s.max-s.min);
        }
        public String modelId() {
            if(keys.isEmpty()) return model;
            var values=new HashMap<String,Object>();
            for(var key:keys) values.put(key,get(key));
            return variants.get(values);
        }
        /** Same precompiled selection for Native.appearance and MenuPreview.Page.tryOn. */
        public ViewerAppearance appearance() {
            return new ViewerAppearance(modelId(),"",null,List.of(),Map.of());
        }
        public MenuPreview.Page page() { return new MenuPreview.Page(modelId()); }
        public MenuPreview.Page pose(String clip,String input) { return page().play(clip).pose(fraction(input)); }
        /** Adjust a signed RPM input without restarting the driver's continuous phase. */
        public void rpm(String key,AnimationDriver driver) {
            if(!"rpm".equalsIgnoreCase(spec(key).unit)) throw new IllegalArgumentException("Expected rpm unit for "+key);
            driver.setRate(number(key)/60);
        }
        /** Validate every role target before editing. Call the existing projection's apply once. */
        public void writeTo(ModelParameters state) {
            for(var entry:targets.entrySet()) {
                var key=entry.getValue();
                var target=state.parameter(entry.getKey());
                boolean number=spec(key).type==Type.NUMBER;
                if(number?target.type()!=ModelRole.Type.PROGRESS:
                        target.type()!=ModelRole.Type.BOOLEAN && target.type()!=ModelRole.Type.VISIBILITY)
                    throw new IllegalArgumentException("Incompatible role target "+entry.getKey()+" for "+key);
            }
            targets.forEach((target,key)->{
                if(spec(key).type==Type.NUMBER) state.set(target,fraction(key));
                else state.set(target,(Boolean)get(key));
            });
        }
    }
}

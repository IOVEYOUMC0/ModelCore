package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** Validated, shared state graph. No actor, clock or mutable expression bindings live here. */
public final class RuntimeControllerSpec {
    public record State(String id,String clip,String loop,String blend,Molang.Program weight,
                        double speed,double hold,boolean terminal,boolean interruptible) {}
    public record Rule(String from,String to,String trigger,Molang.Program condition,boolean finished,
                       int priority,double hold,double cooldown,double fade,boolean interrupt,boolean exclusive) {}
    public record Layer(String id,String initial,String mask,int priority,Map<String,State> states,List<Rule> rules) {}
    public static final class Mask {
        private final BitSet bits;
        private Mask(BitSet bits) { this.bits=(BitSet)bits.clone(); }
        public boolean includes(int bone) { return bits.get(bone); }
    }
    private final Map<String,Mask> masks;
    private final List<Layer> layers;
    private final Map<String,List<RuntimeAnimation.Event>> markers;
    private final Map<String,Double> durations;
    private final Set<String> triggers;

    private RuntimeControllerSpec(Map<String,Mask> masks,List<Layer> layers,
                                  Map<String,List<RuntimeAnimation.Event>> markers,Map<String,Double> durations) {
        this.masks=Map.copyOf(masks);
        this.layers=List.copyOf(layers);
        this.markers=Map.copyOf(markers);
        this.durations=Map.copyOf(durations);
        var names=new HashSet<String>();
        for(var layer:layers) for(var rule:layer.rules) if(!rule.trigger.isEmpty()) names.add(rule.trigger);
        this.triggers=Set.copyOf(names);
    }
    public Map<String,Mask> masks() { return masks; }
    public List<Layer> layers() { return layers; }
    public Set<String> triggers() { return triggers; }
    public Map<String,Double> durations() { return durations; }
    public List<RuntimeAnimation.Event> markers(String clip) { return markers.getOrDefault(clip,List.of()); }

    /** Selection needs only referenced names. Never deserialize the excluded actions here. */
    public static Set<String> references(Map<String,Object> config) {
        return referencePaths(config).keySet();
    }
    static Map<String,String> referencePaths(Map<String,Object> config) {
        var paths=new LinkedHashMap<String,String>();
        for(var item:rows(config,"layers")) {
            var layer=obj(item);
            for(var entry:sub(layer,"states").entrySet()) {
                var state=obj(entry.getValue());
                if(state.containsKey("clip")) paths.putIfAbsent(text(state,"clip"),
                    "runtime_animation.layers["+text(layer,"id")+"].states["+entry.getKey()+"].clip");
            }
        }
        for(String clip:sub(config,"markers").keySet())
            paths.putIfAbsent(clip,"runtime_animation.markers["+clip+"]");
        return Collections.unmodifiableMap(paths);
    }
    public static RuntimeControllerSpec read(Map<String,Object> config,NativeControls controls,
                                              Map<String,RuntimeAnimation.Variable> variables,
                                              Map<String,Double> durations) {
        fields(config,"enabled","variables","masks","layers","markers");
        var masks=new LinkedHashMap<String,Mask>();
        require(sub(config,"masks").size()<=64,"Too many runtime masks");
        sub(config,"masks").forEach((name,value)->{
            id(name);
            var mask=obj(value);
            fields(mask,"include","exclude","include_subtrees","exclude_subtrees");
            var bits=new BitSet();
            if(!mask.containsKey("include") && !mask.containsKey("include_subtrees")) bits.set(0,controls.bones());
            for(String key:List.of("include","include_subtrees","exclude","exclude_subtrees")) {
                var selectors=rows(mask,key);
                require(selectors.size()<=128,"Too many selectors in "+name);
                for(Object selector:selectors) {
                    int root=resolve(controls,String.valueOf(selector),false);
                    for(int i=root;i<controls.bones();i++) {
                        int node=i;
                        if(key.endsWith("subtrees")) while(node>root) node=controls.nodes().get(node).parent();
                        if(node==root) bits.set(i,key.startsWith("include"));
                    }
                }
            }
            require(!bits.isEmpty(),"Empty runtime mask "+name);
            masks.put(name,new Mask(bits));
        });

        var layers=new ArrayList<Layer>();
        var seen=new HashSet<String>();
        require(rows(config,"layers").size()<=8,"More than eight runtime layers");
        for(Object value:rows(config,"layers")) {
            var row=obj(value);
            fields(row,"id","priority","initial","states","transitions","mask");
            String name=id(text(row,"id")),initial=id(text(row,"initial")),mask=str(row,"mask","");
            require(seen.add(name),"Duplicate runtime layer "+name);
            require(mask.isEmpty() || masks.containsKey(mask),"Unknown mask "+mask+" in "+name);
            var states=new LinkedHashMap<String,State>();
            require(sub(row,"states").size()<=64,"Too many runtime states in "+name);
            sub(row,"states").forEach((key,item)->{
                id(key);
                var s=obj(item);
                fields(s,"clip","loop","blend","weight","speed","min_hold","terminal","interruptible");
                String clip=s.containsKey("clip")?text(s,"clip"):"";
                require(clip.isEmpty() || durations.containsKey(clip),"Unknown clip "+clip+" at "+name+"."+key);
                Object loop=s.getOrDefault("loop",true);
                String mode=loop instanceof Boolean b?(b?"loop":"once"):String.valueOf(loop);
                require(Set.of("loop","once","hold").contains(mode),"Invalid loop at "+name+"."+key);
                String blend=str(s,"blend","weighted");
                require(Set.of("override","weighted","additive").contains(blend),"Invalid blend at "+name+"."+key);
                var weight=Molang.program(s.getOrDefault("weight",1),variables);
                if(weight.inputs().isEmpty()) {
                    double n=weight.at(0,0,null);
                    require(n>=0 && n<=1,"Invalid weight at "+name+"."+key);
                }
                states.put(key,new State(key,clip,mode,blend,weight,
                    range(s,"speed",1,0.001,16),range(s,"min_hold",0,0,3600),
                    flag(s,"terminal",false),flag(s,"interruptible",true)));
            });
            require(states.containsKey(initial),"Unknown initial state in "+name);
            var rules=new ArrayList<Rule>();
            require(rows(row,"transitions").size()<=256,"Too many transitions in "+name);
            for(var entry:rows(row,"transitions")) {
                var r=obj(entry);
                fields(r,"from","to","trigger","when","on","priority","min_hold","cooldown","fade","interrupt","exclusive");
                String from=text(r,"from"),to=text(r,"to");
                require((from.equals("*") || states.containsKey(from)) && states.containsKey(to) && !from.equals(to),
                    "Invalid transition "+name+" "+from+" -> "+to);
                require(from.equals("*") || !states.get(from).terminal,"Transition from terminal state "+from);
                String trigger=r.containsKey("trigger")?id(text(r,"trigger")):"";
                boolean finished=r.containsKey("on");
                if(finished) require("finished".equals(r.get("on")) && !from.equals("*") &&
                    !states.get(from).clip.isEmpty() && !states.get(from).loop.equals("loop"),"Invalid finished rule "+from);
                var condition=r.containsKey("when")?Molang.program(r.get("when"),variables):null;
                require(finished || !trigger.isEmpty() || condition!=null && !condition.inputs().isEmpty(),
                    "Unconditional runtime transition "+name+"."+from+" -> "+to);
                rules.add(new Rule(from,to,trigger,condition,finished,priority(r),range(r,"min_hold",0,0,3600),
                    range(r,"cooldown",0,0,3600),range(r,"fade",0,0,60),flag(r,"interrupt",false),flag(r,"exclusive",false)));
            }
            rules.sort(Comparator.comparingInt(Rule::priority).reversed());
            var reachable=new HashSet<>(Set.of(initial));
            boolean added;
            do {
                added=false;
                for(var rule:rules) if(rule.from.equals("*") || reachable.contains(rule.from)) added|=reachable.add(rule.to);
            } while(added);
            for(String state:states.keySet()) require(reachable.contains(state),"Unreachable state "+name+"."+state);
            layers.add(new Layer(name,initial,mask,priority(row),Map.copyOf(states),List.copyOf(rules)));
        }
        // A trigger consumed by a higher priority layer cannot fire on another layer.
        layers.sort(Comparator.comparingInt(Layer::priority).reversed());
        var markers=new HashMap<String,List<RuntimeAnimation.Event>>();
        int count=0;
        for(var entry:sub(config,"markers").entrySet()) {
            String clip=entry.getKey();
            require(durations.containsKey(clip),"Unknown runtime marker clip "+clip);
            var events=new ArrayList<RuntimeAnimation.Event>();
            for(Object value:list(entry.getValue())) {
                require(++count<=4096,"More than 4096 runtime markers");
                var event=obj(value);
                fields(event,"time","id","locator","payload","kind");
                String key=id(text(event,"id")),locator=str(event,"locator",""),kind=str(event,"kind","marker");
                require(Set.of("marker","particle","sound").contains(kind),"Invalid runtime event kind "+kind);
                if(!locator.isEmpty()) locator=controls.nodes().get(resolve(controls,locator,true)).key();
                String data=compactJson(sub(event,"payload"));
                require(data.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=1024,"Marker payload exceeds 1024 bytes");
                events.add(new RuntimeAnimation.Event(range(event,"time",-1,0,durations.get(clip)),
                    kind,key,locator,data,"config"));
            }
            events.sort(Comparator.comparingDouble(RuntimeAnimation.Event::seconds));
            markers.put(clip,List.copyOf(events));
        }
        return new RuntimeControllerSpec(masks,layers,markers,durations);
    }
    private static int resolve(NativeControls controls,String key,boolean locator) {
        int found=-1;
        for(int i=0;i<controls.nodes().size();i++) {
            var node=controls.nodes().get(i);
            if(node.locator()!=locator) continue;
            String path="";
            if(key.startsWith("/")) for(int j=i;j>=0;j=controls.nodes().get(j).parent())
                path="/"+controls.nodes().get(j).name()+path;
            if(node.key().equals(key)) return i;
            if(!key.isBlank() && (node.name().equals(key) || node.id().equals(key) || key.equals(path))) {
                require(found<0,"Ambiguous runtime selector "+key);
                found=i;
            }
        }
        require(found>=0,"Missing runtime "+(locator?"locator ":"bone ")+key);
        return found;
    }
    private static int priority(Map<String,Object> row) {
        return integer(range(row,"priority",0,-32768,32767));
    }
    private static String text(Map<String,Object> row,String key) {
        require(row.get(key) instanceof String s && !s.isBlank() && s.length()<=256,"Expected runtime "+key);
        return (String)row.get(key);
    }
    private static String id(String value) {
        require(value.matches("[A-Za-z0-9_.:/-]{1,128}"),"Invalid runtime identifier "+value);
        return value;
    }
    private static double range(Map<String,Object> row,String key,double fallback,double min,double max) {
        double value=get(row,key,fallback);
        require(value>=min && value<=max,"Invalid runtime "+key+": "+value);
        return value;
    }
    private static void fields(Map<String,Object> row,String... names) {
        var allowed=Set.of(names);
        for(var key:row.keySet()) require(allowed.contains(key),"Unknown runtime_animation option "+key);
    }
}

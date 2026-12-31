package lab.modelcore.compiler;

import java.util.*;
import lab.modelcore.composer.Json;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;

/** Immutable, application-independent local animation program reconstructed on the build worker.
 * Native tracks provide the baseline pose used by vanilla parts. This program drives instances. */
public final class RuntimeAnimation {
    public static final int VERSION=1,POSITION=1,ROTATION=2,SCALE=4;
    static final int MAX_COST=65536;
    private static final int MAX_EVENTS=4096,MAX_BYTES=2<<20;
    public record Variable(String type,double value,double min,double max,boolean persistent) {
        public Variable {
            require(Set.of("number","boolean").contains(type) && min<=value && value<=max &&
                min> -1e6 && max<1e6 && (!type.equals("boolean") || min==0 && max==1 && (value==0 || value==1)),
                "Invalid runtime variable declaration");
        }
        public void check(double update) {
            if(!(update>=min && update<=max && (type.equals("number") || update==0 || update==1)))
                throw new IllegalArgumentException("Runtime variable outside declared range");
        }
    }
    public record Event(double seconds,String kind,String id,String locator,String payload,String source) {
        public Event {
            require(seconds>=0 && seconds<=3600 && Set.of("particle","sound","marker").contains(kind)
                && id.matches("[A-Za-z0-9_.:-][A-Za-z0-9_.:/-]{0,127}") && !id.contains("..") && !id.contains("://")
                && !id.matches("[A-Za-z]:/.*")
                && locator.length()<=4096 && payload.getBytes(UTF_8).length<=1024
                && Set.of("config","gecko","blockbench").contains(source),"Invalid runtime event "+id);
            obj(Json.parse(payload,Budget::poll,1024));
        }
        Map<String,Object> report() {
            return map("seconds",seconds,"kind",kind,"id",id,"locator",locator,"payload",payload,"source",source);
        }
    }

    public static boolean enabled(Map<String,Object> options) {
        return options.containsKey("runtime_animation") && flag(sub(options,"runtime_animation"),"enabled",false);
    }

    static Map<String,Variable> variables(Map<String,Object> config) {
        var defs=new TreeMap<String,Variable>();
        require(sub(config,"variables").size()<=64,"Too many runtime variables");
        sub(config,"variables").forEach((name,raw)->{
            var def=obj(raw);
            require(name.matches("[a-z_][a-z0-9_]{0,63}") &&
                Set.of("type","min","max","default","persistent").containsAll(def.keySet()),
                "Invalid runtime variable "+name);
            String type=str(def,"type","number");
            boolean bool=type.equals("boolean");
            Object initial=def.getOrDefault("default",0);
            double value=bool && initial instanceof Boolean b?(b?1:0):num(initial);
            defs.put(name,new Variable(type,value,get(def,"min",bool?0:-65536),get(def,"max",bool?1:65536),
                flag(def,"persistent",false)));
        });
        return Map.copyOf(defs);
    }

    static List<Event> blockbenchEvents(Map<String,Object> effects,String name) {
        var result=new ArrayList<Event>();
        for(Object raw:rows(effects,"keyframes")) {
            var frame=obj(raw);
            String channel=str(frame,"channel","");
            String kind=switch(channel) {
                case "sound" -> "sound"; case "particle" -> "particle"; case "timeline" -> "marker";
                default -> throw new IllegalArgumentException("Unsupported Blockbench effect "+channel+" in "+name);
            };
            require(!rows(frame,"data_points").isEmpty(),"Missing Blockbench effect data in "+name);
            for(Object value:rows(frame,"data_points")) {
                var data=obj(value);
                String key=kind.equals("marker")?str(data,"script",str(data,"id","")):str(data,"effect","");
                require(result.size()<MAX_EVENTS && str(data,"file","").isEmpty()
                    && str(data,"pre_effect_script","").isBlank() && (kind.equals("marker") || str(data,"script","").isBlank())
                    && Set.of("effect","id","script","locator","payload","bind_to_actor","file","pre_effect_script")
                        .containsAll(data.keySet()),"Unsupported or excessive Blockbench event in "+name);
                result.add(new Event(get(frame,"time",0),kind,key,str(data,"locator",""),
                    compactJson(sub(data,"payload")),"blockbench"));
            }
        }
        return result;
    }

    static Event geckoEvent(double seconds,String category,Object value) {
        String kind=switch(category) {
            case "sound_effects" -> "sound"; case "particle_effects" -> "particle"; default -> "marker";
        };
        var data=value instanceof String?map("id",value):obj(value);
        require(Set.of("effect","id","locator","payload","bind_to_actor").containsAll(data.keySet()),
            "Unsupported Gecko event data in "+category);
        return new Event(seconds,kind,str(data,"effect",str(data,"id","")),str(data,"locator",""),
            compactJson(sub(data,"payload")),"gecko");
    }

    static Map<String,Object> report(Map<String,Object> options,List<Animation> page,List<Animation> library) {
        var durations=map();
        for(var action:library) {
            require(action.length>0,"Runtime action requires a positive duration: "+action.name);
            require(durations.put(action.name,action.length)==null,"Duplicate runtime action "+action.name);
        }
        var value=map("version",VERSION,"config",sub(options,"runtime_animation"),"durations",durations,
            "actions",page.stream().map(Animation::runtimeData).toList());
        require(compactJson(value).getBytes(UTF_8).length<=MAX_BYTES,"Runtime animation page exceeds 2 MiB");
        return value;
    }

    private record Clip(Animation action,int[] channels,List<Event> events,boolean dynamic) {}
    private final Scene scene;
    private final List<Clip> clips;
    private final Map<String,Variable> variables;
    private final RuntimeControllerSpec controller;
    private final double[] bind;
    private final String id;

    public RuntimeControllerSpec controller() { return controller; }
    public Map<String,Variable> variables() { return variables; }
    public int clips() { return clips.size(); }
    public String name(int clip) { return clips.get(clip).action.name; }
    public int channels(int clip,int bone) { return clips.get(clip).channels[bone]; }
    public double seconds(int clip) { return clips.get(clip).action.length; }
    public boolean dynamic(int clip) { return clips.get(clip).dynamic; }
    /** Event eligibility needs the same source weight as the pose but no bone transforms. */
    public double weight(int clip,double seconds,double life,Molang.Runtime snapshot) {
        return clips.get(clip).action.runtimeWeight(seconds,life,snapshot);
    }
    public int cost(int clip) { return clips.get(clip).action.runtimeCost(); }
    public List<Event> events(int clip) { return clips.get(clip).events; }
    public void bind(double[] out) { System.arraycopy(bind,0,out,0,bind.length); }

    public static RuntimeAnimation read(Map<String,Object> row,NativeRig rig) { return read(row,rig.controls()); }
    static RuntimeAnimation read(Map<String,Object> row,NativeControls controls) {
        return new RuntimeAnimation(row,controls);
    }
    private RuntimeAnimation(Map<String,Object> row,NativeControls controls) {
        id=str(row,"id","Native");
        var data=sub(row,"runtime_animation");
        require(controls!=null && integer(data.get("version"))==VERSION &&
            compactJson(data).getBytes(UTF_8).length<=MAX_BYTES,"Invalid or unsupported runtime_animation in "+id);
        var config=sub(data,"config");
        require(flag(config,"enabled",false),"Disabled runtime_animation in artifact "+id);
        variables=variables(config);
        var durations=new TreeMap<String,Double>();
        var names=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        sub(data,"durations").forEach((key,value)->{
            double time=num(value);
            require(time>0 && time<=3600 && !key.isBlank() && names.add(key),"Invalid runtime duration "+key);
            durations.put(key,time);
        });
        require(!durations.isEmpty() && durations.size()<=256,"Invalid runtime animation library");
        controller=RuntimeControllerSpec.read(config,controls,variables,durations);
        scene=new Scene();
        for(int i=0;i<controls.bones();i++) {
            var node=controls.nodes().get(i);
            require(i==node.source() && !node.locator(),"Missing runtime bone "+i);
            scene.bones.add(new Scene.Bone(node.id(),node.name(),node.parent(),vec(node.pivot(),3),vec(node.rotation(),3)));
        }
        var animations=rows(row,"animations");
        var actions=rows(data,"actions");
        require(actions.size()==animations.size() && !actions.isEmpty() && actions.size()<=16,"Runtime clip count mismatch");
        var bank=new ArrayList<Clip>();
        int eventCount=0;
        var selected=new HashSet<String>();
        for(int i=0;i<actions.size();i++) {
            var item=obj(actions.get(i));
            var animation=Animation.restoreRuntime(item,controls.bones(),variables);
            var info=obj(animations.get(i));
            require(animation.name.equals(info.get("name")) && animation.mode.equals(info.get("mode")) &&
                animation.length==num(info.get("seconds")) && Objects.equals(durations.get(animation.name),animation.length)
                && selected.add(animation.name),"Runtime clip mismatch "+animation.name);
            int[] channels=animation.runtimeChannels(controls.bones());
            for(int b=0;b<channels.length;b++) if(channels[b]!=0)
                require(controls.sourceOwner(b)==b,"Runtime channel has no independent part owner "+b);
            var events=new ArrayList<Event>();
            double previous=0;
            for(Object raw:rows(item,"events")) {
                var value=obj(raw);
                require(value.keySet().equals(Set.of("seconds","kind","id","locator","payload","source")),
                    "Invalid runtime event fields in "+animation.name);
                double seconds=num(value.get("seconds"));
                String locator=str(value,"locator","");
                if(!locator.isEmpty()) locator=locator(controls,locator);
                String source=str(value,"source","");
                require(!source.equals("config") && ++eventCount<=MAX_EVENTS && seconds>=previous &&
                    seconds<=animation.length,"Invalid runtime event order or time in "+animation.name);
                previous=seconds;
                events.add(new Event(seconds,str(value,"kind",""),str(value,"id",""),locator,str(value,"payload",""),source));
            }
            require(events.size()+controller.markers(animation.name).size()<=MAX_EVENTS,
                "Runtime source events and markers exceed 4096 in "+animation.name);
            boolean dynamic=animation.molangInputs().keySet().stream().anyMatch(k->!k.equals("query.anim_time"))
                || animation.dynamicWeight();
            bank.add(new Clip(animation,channels,List.copyOf(events),dynamic));
        }
        clips=List.copyOf(bank);
        bind=new double[controls.bones()*8];
        var work=workspace();
        evaluate(Animation.bind(),0,0,null,bind,work);
        var pose=new double[bind.length];
        for(int i=0;i<clips.size();i++) sample(i,0,0,null,pose,work);
    }
    private static String locator(NativeControls controls,String key) {
        String found=null;
        for(var node:controls.nodes()) if(node.locator() && (node.name().equals(key) || node.key().equals(key))) {
            require(found==null,"Ambiguous runtime event locator "+key);
            found=node.key();
        }
        require(found!=null,"Unknown runtime event locator "+key);
        return found;
    }

    /** Caller-owned scratch storage. Reuse within one owner across compatible pages, never between threads. */
    public static final class Workspace {
        private final Animation.Pose pose;
        private final double[] rotation=new double[12],q=new double[4],zero=new double[3],scale;
        private Workspace(Scene scene) {
            pose=new Animation.Pose(scene);
            scale=new double[scene.bones.size()];
        }
    }
    public Workspace workspace() { return new Workspace(scene); }

    /** Returns the authored clip weight and writes translation, xyzw quaternion and uniform scale
     * for each original source bone. Evaluation never changes controller state or dispatches events. */
    public double sample(int clip,double seconds,double life,Molang.Runtime snapshot,double[] out) {
        return sample(clip,seconds,life,snapshot,out,workspace());
    }
    public double sample(int clip,double seconds,double life,Molang.Runtime snapshot,double[] out,Workspace workspace) {
        require(workspace.scale.length==scene.bones.size(),"Incompatible runtime animation workspace");
        var action=clips.get(clip).action;
        require(seconds>=0 && seconds<=action.length+1e-8 && life>=0 && Double.isFinite(life) &&
            out.length>=bind.length,"Invalid runtime animation sample");
        try {
            double t=Math.min(seconds,action.length);
            double weight=action.runtimeWeight(t,life,snapshot);
            evaluate(action,t,life,snapshot,out,workspace);
            return weight;
        } catch(IllegalArgumentException invalid) {
            throw new IllegalArgumentException(id+" / "+action.name+": "+invalid.getMessage(),invalid);
        }
    }
    private void evaluate(Animation action,double t,double life,Molang.Runtime snapshot,double[] out,Workspace work) {
        var pose=work.pose;
        action.evaluateLocal(scene,t,life,pose,snapshot,true);
        action.compose(scene,pose);
        var scale=work.scale;
        for(int i=0;i<scene.bones.size();i++) {
            int p=i*10,d=i*8;
            double value=pose.state[p+6];
            int parent=scene.bones.get(i).parent();
            scale[i]=value*(parent<0?1:scale[parent]);
            if(!(value>0 && value<=64 && value==pose.state[p+7] && value==pose.state[p+8] &&
                scale[i]>=1./4096 && scale[i]<=4096 && pose.shown[i]))
                throw new IllegalArgumentException("Unsupported Native scale or visibility at "+scene.bones.get(i).name());
            action.localRotation(scene,i,pose,work.rotation,work.q,work.zero);
            for(int k=0;k<3;k++) {
                double translation=pose.state[p+3+k];
                if(!(Math.abs(translation)<=65536)) throw new IllegalArgumentException("Invalid runtime translation at bone "+i);
                out[d+k]=translation;
            }
            System.arraycopy(work.q,0,out,d+3,4);
            out[d+7]=value;
        }
    }
}

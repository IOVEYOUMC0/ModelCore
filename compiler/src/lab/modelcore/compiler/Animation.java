package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.compiler.Molang.Expr;

public final class Animation {
    private record Key(double time,Expr[] pre,Expr[] post,String mode,Easing easing,double[][] handles) {}
    private static final Comparator<Key> KEY_TIME=Comparator.comparingDouble(Key::time);
    private static final String[] AXIS={"x","y","z"};
    private final BitSet global=new BitSet(),smooth=new BitSet(),driven=new BitSet(),scales=new BitSet();
    private final Map<Integer,Integer> mounts=new HashMap<>();
    private int keyCount;
    private boolean dynamic;
    private Molang.Context runtime;
    private List<Object> runtimeKeys;
    private Object weightSource=1;
    private Molang.Program weight;
    private int runtimeCost;
    private final List<RuntimeAnimation.Event> runtimeEvents=new ArrayList<>();
    private void runtime(Map<String,Object> options,Map<String,Object> clip) {
        if(!RuntimeAnimation.enabled(options)) return;
        runtime=new Molang.Context(RuntimeAnimation.variables(sub(options,"runtime_animation")),sub(options,"molang"));
        runtimeKeys=new ArrayList<>();
        weightSource=clip.getOrDefault("blend_weight",1);
        if(weightSource instanceof String s && s.isBlank()) weightSource=1;
        weight=runtime.compile(weightSource,new HashMap<>());
        inputs.putAll(weight.inputs());
        runtimeCost=weight.cost();
    }
    private final double declared;
    private record Channel(int bone,int offset) {}
    private final Map<Channel,List<Key>> tracks=new LinkedHashMap<>();
    public final String name;
    public double length;
    public final String mode;

    private Animation(String name,double length,String mode) {
        require(length>=0 && length<=3600 && !name.isBlank() && !name.matches(".*[,\\p{Cntrl}].*"),"Invalid clip "+name);
        require(List.of("loop","once","hold").contains(mode),"Invalid mode "+mode);
        this.name=name; this.declared=length; this.length=length; this.mode=mode;
    }
    private final Map<String,Molang.Binding> variables=new HashMap<>();
    private final Map<String,Molang.Source> inputs=new LinkedHashMap<>();

    /** Input dependencies across the source tracks, blends and attachments of this action. */
    public Map<String,Molang.Source> molangInputs() {
        if(layers.isEmpty()) return Map.copyOf(inputs);
        var merged=new LinkedHashMap<>(inputs);
        for(var layer:layers) merged.putAll(layer.clip.inputs);
        return Collections.unmodifiableMap(merged);
    }
    private Runnable expressionCheckpoint() {
        var savedVariables=new HashMap<>(variables);
        var savedInputs=new LinkedHashMap<>(inputs);
        return ()->{
            variables.clear(); variables.putAll(savedVariables);
            inputs.clear(); inputs.putAll(savedInputs);
        };
    }
    private Expr[] point(Object v,int offset,boolean mirror,Map<String,Object> params) {
        if(v instanceof Map && obj(v).containsKey("vector")) v=obj(v).get("vector");
        if(v instanceof List && list(v).size()==1) v=list(v).getFirst();
        require(!(v instanceof List) || list(v).size()==3,"Animation value needs one or three coordinates");
        Expr[] a=new Expr[3];
        for(int i=0;i<3;i++) {
            Object x=v instanceof List?list(v).get(i):v instanceof Map?obj(v).getOrDefault(AXIS[i],offset==6?1:0):v;
            int before=inputs.size();
            Expr e;
            if(runtime==null) e=Molang.compile(x,params,variables,inputs);
            else {
                var value=runtime.compile(x,variables);
                inputs.putAll(value.inputs());
                runtimeCost+=value.cost();
                require(runtimeCost<=RuntimeAnimation.MAX_COST,"Runtime Molang cost limit exceeded in "+name);
                e=value;
            }
            if(!dynamic && inputs.size()!=before) dynamic=inputs.containsValue(Molang.Source.TIME);
            a[i]=mirror && (offset==0 && i!=2 || offset==3 && i==0) ? (t,life,r)->-e.at(t,life,r) : e;
        }
        return a;
    }
    private void key(int bone,String channel,double time,Object pre,Object post,String interpolation,
                     boolean mirror,Map<String,Object> params) {
        key(bone,channel,time,pre,post,interpolation,mirror,params,Map.of());
    }
    private void key(int bone,String channel,double time,Object pre,Object post,String interpolation,
                     boolean mirror,Map<String,Object> params,Map<String,Object> raw) {
        Budget.poll();
        require(++keyCount<=50000,"Animation key budget exceeded");
        int at=switch(channel) { case "rotation"->0; case "position"->3; case "scale"->6; case "visible"->9;
            default->throw new IllegalArgumentException("Unknown animation channel "+channel); };
        require(List.of("linear","step","catmullrom","bezier").contains(interpolation),"Unsupported interpolation "+interpolation);
        require(time>=0 && time<=3600,"Invalid key time");
        var start=point(pre,at,mirror,params);
        double[][] handles=null;
        if(interpolation.equals("bezier")) {
            handles=new double[4][];
            for(int j=0;j<2;j++) {
                String prefix=j==0?"bezier_left_":"bezier_right_";
                handles[j*2]=vec(raw.getOrDefault(prefix+"time",Collections.nCopies(3,j==0?-.1:.1)),3);
                double[] values=handles[j*2+1]=xyz(raw,prefix+"value");
                if(mirror && at<=3) { values[0]*=-1; if(at==0) values[1]*=-1; }
            }
        }
        Key key=new Key(time,start,Objects.equals(pre,post)?start:point(post,at,mirror,params),interpolation,Easing.read(raw),handles);
        tracks.computeIfAbsent(new Channel(bone,at),k->new ArrayList<>(2)).add(key);
        if(runtimeKeys!=null) {
            var saved=map("bone",bone,"channel",channel,"time",time,"pre",pre,"mode",interpolation,"mirror",mirror);
            if(start!=key.post) saved.put("post",post);
            for(String field:List.of("easing","easingArgs","bezier_left_time","bezier_right_time",
                    "bezier_left_value","bezier_right_value"))
                if(raw.containsKey(field)) saved.put(field,raw.get(field));
            runtimeKeys.add(saved);
        }
        // An explicit scalar 1 still participates in override layers, but cannot
        // introduce shear unless another key or layer already varies the scale.
        if(at==6 && !(pre instanceof Number n && n.doubleValue()==1 && Objects.equals(pre,post)
                && handles==null)) scales.set(bone);
        driven.set(bone);
        if(declared==0) length=Math.max(length,time);
    }
    /** Keep authored evaluation order while parsing Molang, then sort once for random-access sampling. */
    private void finishTracks() {
        for(var keys:tracks.values()) {
            if(keys.size()<2) continue;
            Budget.poll();
            keys.sort(KEY_TIME);
            for(int i=1;i<keys.size();i++)
                if(keys.get(i-1).time==keys.get(i).time)
                    throw new IllegalArgumentException("Duplicate key at "+keys.get(i).time);
        }
    }
    /** One lookup table per import, never retained across scene edits or attachment mounts. */
    static final class Bindings {
        final Map<String,Integer> ids=new HashMap<>(),names=new HashMap<>();
        final Scene scene;
        Bindings(Scene scene) {
            this.scene=scene;
            for(int i=0;i<scene.bones.size();i++) {
                Budget.poll();
                var bone=scene.bones.get(i);
                if(ids.putIfAbsent(bone.id(),i)!=null) throw new IllegalArgumentException("Duplicate bone ID "+bone.id());
                names.merge(bone.name(),i,(a,b)->-1);
            }
        }
        int named(String name) {
            int bone=names.getOrDefault(name,-1);
            if(bone<0) throw new IllegalArgumentException("Unknown or ambiguous bone "+name);
            return bone;
        }
        int resolve(String key) {
            Integer explicit=scene.aliases.get(key);
            if(explicit!=null) return explicit;
            Integer id=ids.get(key);
            if(id!=null) return id;
            if(key.startsWith("/") || !names.containsKey(key) && key.contains("/")) return scene.path(key);
            return named(key);
        }
    }
    static void blockbench(Scene scene,List<Object> clips,Map<String,Object> options,boolean mirror,Set<String> excludedGroups) {
        blockbench(scene,clips,options,mirror,excludedGroups,Set.of());
    }
    static void blockbench(Scene scene,List<Object> clips,Map<String,Object> options,boolean mirror,Set<String> excludedGroups,Set<String> elements) {
        if(AnimationPlan.staticOnly(options) || clips.isEmpty()) return;
        var bindings=new Bindings(scene);
        for(var row:clips) blockbenchClip(scene,obj(row),options,mirror,excludedGroups,elements,bindings);
    }
    static void blockbenchClip(Scene scene,Map<String,Object> clip,Map<String,Object> options,
                               boolean mirror,Set<String> excludedGroups,Set<String> elements,Bindings bindings) {
        String name=str(clip,"name",""),track="";
        try {
            Budget.poll();
            for(String property:List.of("anim_time_update","blend_weight","start_delay","loop_delay"))
                if(!(property.equals("blend_weight") && RuntimeAnimation.enabled(options)) && !(switch(property) {
                    case "blend_weight" -> Set.of("","1","1.0");
                    case "anim_time_update" -> Set.of("");
                    default -> Set.of("","0","0.0");
                }).contains(str(clip,property,"").strip()))
                    throw new IllegalArgumentException("Unsupported animation property "+property);
            String mode=str(clip,"loop","once");
            var a=new Animation(name,get(clip,"length",0),mode);
            a.runtime(options,clip);
            for(var pair:sub(clip,"animators").entrySet()) {
                Budget.poll();
                track=pair.getKey();
                var animator=obj(pair.getValue());
                if("effects".equals(pair.getKey())) {
                    if(a.runtime!=null) {
                        a.runtimeEvents.addAll(RuntimeAnimation.blockbenchEvents(animator,a.name));
                        for(var event:a.runtimeEvents) {
                            if(a.declared==0) a.length=Math.max(a.length,event.seconds());
                            require(event.seconds()<=a.length,"Blockbench event outside "+a.name);
                            a.events.add(new Event(event.seconds(),event.kind(),event.payload()));
                        }
                    } else scene.warnings.add("Non-skeletal effects not encoded for "+a.name);
                    continue;
                }
                // Blockbench can leave empty animator entries for explicitly hidden groups.
                // Never resolve a hidden UUID to an unrelated visible bone with the same name.
                if(excludedGroups.contains(pair.getKey())) {
                    String label=str(animator,"name",pair.getKey());
                    require("bone".equals(animator.get("type")) && rows(animator,"keyframes").isEmpty()
                        && !flag(animator,"rotation_global",false) && !flag(animator,"quaternion_interpolation",false)
                        && Set.of("name","type","keyframes","rotation_global","quaternion_interpolation").containsAll(animator.keySet()),
                        "Animation targets hidden or non-exported group "+label+" in "+a.name);
                    scene.warnings.add("Empty animator for excluded group "+label+" in "+a.name);
                    continue;
                }
                String id=pair.getKey();
                Integer bone=bindings.ids.get(id);
                if(bone==null) {
                    if(elements.contains(id))
                        throw new IllegalArgumentException("Animation targets non-bone element "+id+" in "+a.name);
                    String label=str(animator,"name",id);
                    bone=bindings.named(label);
                    if(!id.equals(label)) scene.warnings.add("Animator "+id+" in "+a.name+" bound by unique name "+label);
                }
                if(flag(animator,"rotation_global",false)) a.global.set(bone);
                if(flag(animator,"quaternion_interpolation",false)) a.smooth.set(bone);
                for(var raw:rows(animator,"keyframes")) {
                    var frame=obj(raw);
                    track=id+"/"+str(frame,"channel","?");
                    var points=rows(frame,"data_points");
                    require(!points.isEmpty() && points.size()<=2,"Missing key values");
                    a.key(bone,str(frame,"channel",""),get(frame,"time",0),points.getFirst(),points.getLast(),
                        str(frame,"interpolation","linear"),mirror,sub(options,"molang"),frame);
                }
            }
            if(a.length==0 && a.dynamic) {
                a.length=2;
                scene.warnings.add("Assuming 2 second expression period for "+a.name);
            }
            a.finishTracks();
            require(scene.clips.size()<256,"Animation clip limit");
            require(scene.clips.put(a.name,a)==null,"Duplicate clip "+a.name);
            scene.bindings.add(map("clip",name,"tracks",a.tracks.size(),"bound",a.tracks.size(),
                "imported",true,"missing",List.of(),"issues",List.of()));
        } catch(IllegalArgumentException failure) {
            throw new IllegalArgumentException(scene.context(name)+" "+track+": "+failure.getMessage(),failure);
        }
    }
    int trackCount() { return tracks.size(); }

    /** Persist authored keys in evaluation order, before sample-time sorting. No source file is needed at runtime. */
    Map<String,Object> runtimeData() {
        var sources=new ArrayList<Object>();
        for(var layer:layers) {
            var a=layer.clip;
            require(a.runtime!=null || a.tracks.isEmpty(),"Missing runtime keys for "+a.name);
            sources.add(map("name",a.name,"seconds",a.length,"mode",a.mode,"shift",layer.shift,"gain",layer.gain,
                "weight",layer.weight,"override",layer.override,"speed",layer.speed,"offset",layer.offset,
                "loop",layer.loop,"global",a.global.stream().boxed().toList(),"smooth",a.smooth.stream().boxed().toList(),
                "keys",a.runtimeKeys==null?List.of():a.runtimeKeys,"fixed",a.runtime==null?Map.of():a.runtime.fixed,
                "blend_weight",a.weightSource));
        }
        var events=layers.getFirst().clip.runtimeEvents.stream()
            .sorted(Comparator.comparingDouble(RuntimeAnimation.Event::seconds)).map(RuntimeAnimation.Event::report).toList();
        return map("name",name,"mode",mode,"seconds",length,"sources",sources,"events",events);
    }
    static Animation restoreRuntime(Map<String,Object> data,int bones,Map<String,RuntimeAnimation.Variable> variables) {
        var result=new Animation(str(data,"name",""),num(data.get("seconds")),str(data,"mode",""));
        var sources=rows(data,"sources");
        require(!sources.isEmpty() && sources.size()<=256,"Invalid runtime layer count");
        int keys=0;
        for(Object raw:sources) {
            Budget.poll();
            var item=obj(raw);
            int shift=integer(item.get("shift"));
            require(shift>=0 && shift<bones,"Invalid runtime mount");
            var a=new Animation(str(item,"name",""),num(item.get("seconds")),str(item,"mode",""));
            if(result.layers.isEmpty()) require(a.name.equals(result.name) && shift==0,
                "Runtime primary action mismatch "+result.name);
            a.runtime=new Molang.Context(variables,sub(item,"fixed"));
            a.weight=a.runtime.compile(item.get("blend_weight"),new HashMap<>());
            a.inputs.putAll(a.weight.inputs());
            a.runtimeCost=a.weight.cost();
            for(String field:List.of("global","smooth")) for(Object value:rows(item,field)) {
                int index=integer(value);
                var flags=field.equals("global")?a.global:a.smooth;
                require(index>=0 && index<bones-shift && !flags.get(index),"Invalid "+field+" runtime bone");
                flags.set(index);
            }
            for(Object value:rows(item,"keys")) {
                var frame=obj(value);
                int bone=integer(frame.get("bone"));
                require(++keys<=50000 && bone>=0 && bone<bones-shift,"Invalid or excessive runtime key");
                String channel=str(frame,"channel","");
                require(!channel.equals("visible"),"Dynamic Native visibility is unsupported");
                Object pre=frame.get("pre");
                a.key(bone,channel,num(frame.get("time")),pre,frame.getOrDefault("post",pre),str(frame,"mode",""),
                    flag(frame,"mirror",false),Map.of(),frame);
            }
            a.finishTracks();
            require(a.length==num(item.get("seconds")),"Invalid source key duration");
            double gain=num(item.get("gain"));
            require(gain>0,"Invalid runtime layer gain");
            result.layer(new Layer(a,shift,gain,num(item.get("weight")),flag(item,"override",false),
                num(item.get("speed")),num(item.get("offset")),flag(item,"loop",false)));
            result.runtimeCost+=a.runtimeCost;
            require(result.runtimeCost<=RuntimeAnimation.MAX_COST,"Runtime Molang cost limit exceeded in "+a.name);
        }
        result.length=num(data.get("seconds"));
        return result;
    }
    int runtimeCost() { return runtimeCost; }
    boolean dynamicWeight() {
        for(var layer:layers) {
            var program=layer.clip.weight;
            if(program!=null && (!program.inputs().isEmpty() || program.at(0,0,null)!=1)) return true;
        }
        return false;
    }
    int[] runtimeChannels(int bones) {
        var mask=new int[bones];
        for(var layer:layers) if(layer.weight!=0) {
            for(var channel:layer.clip.tracks.keySet()) mask[channel.bone+layer.shift]|=switch(channel.offset) {
                case 0->RuntimeAnimation.ROTATION;
                case 3->RuntimeAnimation.POSITION;
                case 6->RuntimeAnimation.SCALE;
                default->throw new IllegalArgumentException("Dynamic Native visibility is unsupported");
            };
        }
        return mask;
    }
    double runtimeWeight(double time,double life,Molang.Runtime snapshot) {
        return layers.getFirst().clip.sourceWeight(time,life,snapshot);
    }
    private double sourceWeight(double time,double life,Molang.Runtime snapshot) {
        double w=weight==null?1:weight.at(time,life,snapshot);
        if(!(w>=0 && w<=1)) throw new IllegalArgumentException("Invalid blend_weight in "+name);
        return w;
    }

    public record Event(double seconds,String kind,String payload) {}
    private final List<Event> events=new ArrayList<>();
    /** Validated runtime markers, without executing effects or controller transitions. */
    public List<RuntimeAnimation.Event> runtimeEvents() { return List.copyOf(runtimeEvents); }
    public List<Event> events() { return List.copyOf(events); }

    private static boolean skip(Map<String,Object> options,String key) {
        String value=str(options,key,"error");
        require(Set.of("error","skip").contains(value),"Expected error or skip for "+key);
        return value.equals("skip");
    }
    // Each channel is transactional. An invalid last key must not leave the earlier
    // keys, shared Molang assignments or scale flags in an otherwise usable clip.
    private void channel(int bone,String channel,Object data,Map<String,Object> params,boolean isolate) {
        int at=switch(channel) {
            case "rotation"->0; case "position"->3; case "scale"->6; case "visible"->9;
            default->throw new IllegalArgumentException("Unknown animation channel "+channel);
        };
        var id=new Channel(bone,at);
        require(!tracks.containsKey(id),"Two tracks bound to the same bone and channel");
        Map<String,Object> frames=data instanceof Map && Collections.disjoint(obj(data).keySet(),List.of("vector","pre","post"))
            ? obj(data):map("0",data);
        require(!frames.isEmpty(),"Empty GeckoLib channel "+channel);
        Runnable rollback=isolate?expressionCheckpoint():null;
        boolean oldDynamic=dynamic,oldDriven=driven.get(bone),oldScale=scales.get(bone);
        double oldLength=length;
        try {
            for(var frame:frames.entrySet()) {
                Object s=frame.getValue();
                var k=s instanceof Map?obj(s):map("vector",s);
                Object v=k.getOrDefault("vector",k.getOrDefault("post",k.get("pre")));
                require(v!=null,"Unsupported GeckoLib key "+k);
                key(bone,channel,num(frame.getKey()),k.getOrDefault("pre",v),k.getOrDefault("post",v),
                    str(k,"lerp_mode",at==9?"step":"linear"),true,params,k);
            }
            var keys=tracks.get(id);
            keys.sort(KEY_TIME);
            for(int i=1;i<keys.size();i++) require(keys.get(i-1).time!=keys.get(i).time,"Duplicate key at "+keys.get(i).time);
        } catch(IllegalArgumentException failure) {
            if(rollback!=null) {
                rollback.run();
                dynamic=oldDynamic;
                length=oldLength;
                driven.set(bone,oldDriven);
                scales.set(bone,oldScale);
                tracks.remove(id);
            }
            // Keep attempted keys charged to the per-clip safety budget.
            throw failure;
        }
    }
    private void readEvents(Map<String,Object> clip) {
        for(String kind:List.of("particle_effects","sound_effects","timeline")) {
            for(var entry:sub(clip,kind).entrySet()) {
                Budget.poll();
                double t=num(entry.getKey());
                require(t>=0 && t<=3600 && (declared==0 || t<=declared),"Event outside clip "+name);
                if(declared==0) length=Math.max(length,t);
                Object value=entry.getValue();
                for(Object item:value instanceof List?list(value):Collections.singletonList(value)) {
                    require(events.size()<4096 && item!=null,"Invalid or excessive events");
                    if(runtime!=null) runtimeEvents.add(RuntimeAnimation.geckoEvent(t,kind,item));
                    events.add(new Event(t,kind,compactJson(item)));
                }
            }
        }
        events.sort(Comparator.comparingDouble(Event::seconds));
    }
    static void gecko(Scene scene,Map<String,Object> doc,Map<String,Object> options) {
        geckoClips(scene,sub(doc,"animations"),options,new Bindings(scene));
    }
    static void geckoClips(Scene scene,Map<String,Object> source,Map<String,Object> options,Bindings bindings) {
        require(!source.isEmpty(),"Animation sidecar is missing animations");
        require(source.size()<=256,"Animation clip limit");
        if(scene.sourceClips==0) scene.sourceClips=source.size();
        boolean missing=skip(options,"missing_bones"),invalid=skip(options,"invalid_tracks"),reject=skip(options,"invalid_clips");
        var params=sub(options,"molang");
        int initial=scene.clips.size(),trackBudget=0;
        for(var item:source.entrySet()) {
            Budget.poll();
            String name=item.getKey();
            require(!scene.clips.containsKey(name),"Duplicate animation "+name);
            var failures=new ArrayList<String>();
            var absent=new LinkedHashSet<String>();
            int total=0,bound=0;
            try {
                var clip=obj(item.getValue());
                var bones=sub(clip,"bones");
                for(var channels:bones.values()) total+=channels instanceof Map?obj(channels).size():1;
                trackBudget+=total;
                require(trackBudget<=100000,"Gecko channel budget exceeded");
                String loop=str(clip,"loop","false");
                require(Set.of("true","false","loop","hold","hold_on_last_frame","once").contains(loop),
                    "Unsupported GeckoLib loop mode "+loop);
                for(String property:List.of("anim_time_update","blend_weight","start_delay","loop_delay"))
                    require(!clip.containsKey(property) || property.equals("blend_weight") &&
                        RuntimeAnimation.enabled(options),"Unsupported GeckoLib property "+property);
                var a=new Animation(name,get(clip,"animation_length",0),Set.of("true","loop").contains(loop)?"loop":
                    Set.of("hold","hold_on_last_frame").contains(loop)?"hold":"once");
                a.runtime(options,clip);
                a.readEvents(clip);
                for(var entry:bones.entrySet()) {
                    Budget.poll();
                    String label=entry.getKey();
                    int bone;
                    try { bone=bindings.resolve(label); }
                    catch(IllegalArgumentException failure) {
                        if(!missing) throw failure;
                        absent.add(label);
                        failures.add(failure.getMessage());
                        continue;
                    }
                    for(var track:obj(entry.getValue()).entrySet()) {
                        try {
                            a.channel(bone,track.getKey(),track.getValue(),params,invalid);
                            bound++;
                        } catch(IllegalArgumentException failure) {
                            String why=label+"/"+track.getKey()+": "+failure.getMessage();
                            if(!invalid || a.keyCount>50000) throw new IllegalArgumentException(why,failure);
                            failures.add(why);
                        }
                    }
                }
                require(total==0 || bound>0,"No usable tracks after binding");
                if(a.length==0 && a.dynamic) {
                    a.length=2;
                    scene.warnings.add("Assuming 2 second expression period for "+a.name);
                }
                if(!failures.isEmpty()) scene.warnings.add("Partial clip "+name+" ("+bound+"/"+total+"): "+failures.getFirst());
                scene.clips.put(name,a);
            } catch(IllegalArgumentException failure) {
                if(!reject || trackBudget>100000) throw new IllegalArgumentException("Clip "+scene.context(name)+": "+failure.getMessage(),failure);
                bound=0;
                failures.add(failure.getMessage());
                scene.warnings.add("Skipped clip "+name+": "+failure.getMessage());
            }
            require(scene.clips.size()<=256,"Animation clip limit");
            scene.bindings.add(map("clip",name,"tracks",total,"bound",bound,"imported",scene.clips.containsKey(name),
                "missing",List.copyOf(absent),"issues",failures));
        }
        if(scene.clips.size()==initial) throw new IllegalArgumentException("No usable GeckoLib clips: "+scene.warnings.getLast());
    }
    static void visibility(Scene scene,Map<String,Object> options) {
        if(!options.containsKey("visibility") || sub(options,"visibility").isEmpty()) return;
        var bindings=new Bindings(scene);
        sub(options,"visibility").forEach((clip,bones)->visibilityClip(scene,bindings,clip,bones));
    }
    static void visibilityClip(Scene scene,Bindings bindings,String clip,Object bones) {
        Animation a=scene.clips.get(clip);
        require(a!=null,"Unknown visibility clip "+clip+" in "+scene.context(clip));
        String track="";
        try {
            for(var entry:obj(bones).entrySet()) {
                track=entry.getKey();
                int bone=bindings.resolve(track);
                for(var key:obj(entry.getValue()).entrySet()) {
                    double time=num(key.getKey());
                    require(time<=a.length && time>=0,"Visibility outside clip");
                    require(key.getValue() instanceof Boolean,"Expected boolean visibility at "+time);
                    int x=(boolean)key.getValue()?1:0;
                    a.key(bone,"visible",time,x,x,"step",false,Map.of());
                }
            }
            a.finishTracks();
        } catch(IllegalArgumentException failure) {
            throw new IllegalArgumentException(scene.context(clip)+" visibility/"+track+": "+failure.getMessage(),failure);
        }
    }
    static void courier(Scene scene) {
        Animation a=new Animation("hover",2.4,"loop");
        for(int i=0;i<3;i++) {
            var value=i==0?List.of(0,"0.32*math.sin(q.anim_time*150)",0)
                :List.of(0,0,(i==1?"-":"")+"(22.3453540101+25.2101429858*math.sin(q.anim_time*300))");
            a.key(i,i==0?"position":"rotation",0,value,value,"linear",false,Map.of());
        }
        scene.clips.put(a.name,a);
    }
    private record Layer(Animation clip,int shift,double gain,double weight,boolean override,
                         double speed,double offset,boolean loop) {
        double local(double t,double end) {
            double x=t*speed+offset;
            if(clip.length==0) return x;
            if(!loop) return Math.min(x,clip.length);
            double local=x%clip.length;
            return t==end && x>0 && local<1e-10?clip.length:local;
        }
    }
    private final List<Layer> layers=new ArrayList<>();
    boolean procedural() {
        if(dynamic) return true;
        for(var layer:layers) if(layer.clip.procedural()) return true;
        return false;
    }
    static Animation bind() { return new Animation("static",0,"loop"); }
    private void layer(Layer l) {
        require(l.clip!=null && l.speed>=.01 && l.speed<=16 && l.offset>=0 && Math.abs(l.weight)<=10,
            "Invalid animation layer");
        layers.add(l);
        if(l.shift==0) {
            driven.or(l.clip.driven);
            global.or(l.clip.global);
        } else {
            for(int i=l.clip.driven.nextSetBit(0);i>=0;i=l.clip.driven.nextSetBit(i+1)) driven.set(i+l.shift);
            // ModelReader inserts the mount immediately before this child's first bone.
            // Shifts accumulate when a previously mounted child is itself attached.
            for(int i=l.clip.global.nextSetBit(0);i>=0;i=l.clip.global.nextSetBit(i+1)) {
                global.set(i+l.shift);
                mounts.put(i+l.shift,l.shift-1);
            }
        }
        length=Math.max(length,l.clip.length/l.speed);
    }
    public static List<Animation> selectedMetadata(Scene scene,Map<String,Object> options) {
        var view=new Scene();
        view.clips.putAll(scene.clips);
        view.importPlan=scene.importPlan;
        view.attachments.addAll(scene.attachments);
        return select(view,options);
    }
    public static List<Animation> select(Scene scene,Map<String,Object> options) {
        var configs=AnimationPlan.select(scene,options).actions;
        var out=new ArrayList<Animation>();
        configs.forEach((name,cfg)->{
            Animation original=name.equals("static")?bind():scene.clips.get(name);
            require(original!=null,"Missing clip "+name);
            var clip=new Animation(name,0,str(cfg,"loop_mode",str(options,"loop_mode",original.mode)));
            clip.layer(new Layer(original,0,1,1,false,1,0,clip.mode.equals("loop")));
            clip.events.addAll(original.events);
            require(rows(cfg,"layers").size()<=32 && rows(cfg,"blend").size()<=32,"Too many animation layers");
            for(Object n:rows(cfg,"layers")) {
                require(!name.equals(n),"Duplicate layer "+n);
                clip.layer(new Layer(scene.clips.get(n),0,1,1,false,1,0,true));
            }
            for(Object raw:rows(cfg,"blend")) {
                var b=obj(raw);
                require(Set.of("animation","weight","mode","speed","offset","loop_mode").containsAll(b.keySet()),
                    "Unsupported animation blend property");
                String mix=str(b,"mode","add"),loop=str(b,"loop_mode","loop");
                require(Set.of("add","override").contains(mix) && Set.of("loop","hold").contains(loop),
                    "Invalid blend mode");
                clip.layer(new Layer(scene.clips.get(b.get("animation")),0,1,get(b,"weight",1),mix.equals("override"),
                    get(b,"speed",1),get(b,"offset",0),loop.equals("loop")));
            }
            if(cfg.containsKey("duration") && clip.length>0) {
                clip.length=get(cfg,"duration",0);
                require(clip.length>=.1 && clip.length<=60,"Duration outside 0.1..60");
            }
            double parentPeriod=clip.length;
            for(var child:scene.attachments) for(var l:child.animation().layers) {
                clip.layer(new Layer(l.clip,l.shift+child.shift(),l.gain*child.scale(),l.weight,l.override,
                    l.speed,l.offset,l.loop));
            }
            if(parentPeriod>0 && !scene.attachments.isEmpty()) {
                clip.length=parentPeriod;
                for(var child:scene.attachments) if(child.animation().length>0 &&
                    Math.abs(Math.IEEEremainder(parentPeriod,child.animation().length))>1e-7)
                    scene.warnings.add("Attachment cycle not aligned with "+name+"; restarts with parent");
            }
            require(clip.length<=3600,"Composite animation too long");
            out.add(clip);
        });
        return out;
    }
    boolean globalRotation(int bone) { return global.get(bone); }
    boolean moves(int bone) {
        return bone>=0 && (global.get(bone) || driven.get(bone));
    }
    /** Evaluation-only copy. Resolve attachment offsets once, keep only channels in the requested ancestry.
     * Keys and compiled expressions are immutable. Never retain the source scene or the other channels. */
    private record MountedClip(Animation source,int shift) {}
    static List<Animation> project(List<Animation> actions,int[] index) {
        // Multiple blends and exported actions can share the same source channel arrays.
        // An attachment shift changes the channel-to-bone mapping, so it belongs in the key.
        var shared=new HashMap<MountedClip,Animation>();
        return actions.stream().map(action->action.project(index,shared)).toList();
    }
    private Animation channels(int[] index,int shift) {
        var selected=new Animation(name,length,mode);
        for(var entry:tracks.entrySet()) {
            Budget.poll();
            var channel=entry.getKey();
            int bone=index[shift+channel.bone];
            if(bone<0) continue;
            if(smooth.get(channel.bone)) selected.smooth.set(bone);
            selected.tracks.put(new Channel(bone,channel.offset),List.copyOf(entry.getValue()));
        }
        return selected;
    }
    private Animation project(int[] index,Map<MountedClip,Animation> shared) {
        var result=new Animation(name,length,mode);
        result.events.addAll(events);
        result.inputs.putAll(molangInputs());
        for(int i=global.nextSetBit(0);i>=0;i=global.nextSetBit(i+1)) {
            if(index[i]<0) continue;
            result.global.set(index[i]);
            Integer mount=mounts.get(i);
            if(mount!=null) {
                require(index[mount]>=0,"Missing mount in bone ancestry");
                result.mounts.put(index[i],index[mount]);
            }
        }
        for(var layer:layers) {
            Budget.poll();
            var selected=shared.computeIfAbsent(new MountedClip(layer.clip,layer.shift),
                key->key.source.channels(index,key.shift));
            if(!selected.tracks.isEmpty()) result.layers.add(new Layer(selected,0,layer.gain,layer.weight,
                layer.override,layer.speed,layer.offset,layer.loop));
        }
        return result;
    }
    void scaleBones(BitSet output,int shift) {
        for(int i=scales.nextSetBit(0);i>=0;i=scales.nextSetBit(i+1)) output.set(i+shift);
        for(var layer:layers) layer.clip.scaleBones(output,shift+layer.shift);
    }
    /**
     * Linear/step tracks are already represented by their authored knots and left limits.
     * Curved, layered and query-driven tracks need probes between uniform nodes as well.
     */
    boolean needsDenseProbes() {
        if(dynamic || layers.size()>1 || !smooth.isEmpty()) return true;
        if(layers.size()==1) return layers.getFirst().clip.needsDenseProbes();
        for(var track:tracks.values()) for(var key:track)
            if(key.handles!=null || key.easing!=null || key.mode.equals("catmullrom"))
                return true;
        return false;
    }
    public int rate() {
        if(length==0) return 0;
        double loops=1200/length;
        if(mode.equals("loop") && loops>=1 && Math.abs(Math.rint(loops)/loops-1)<=.03) loops=Math.rint(loops);
        return Math.min(0xffffff,round(loops*256));
    }
    private double[] unroll(boolean jumps) {
        var points=new TreeSet<Double>();
        for(var layer:layers) {
            var c=layer.clip;
            double[] keys=jumps?c.jumps():c.knots();
            if(keys.length==0 && !layer.loop) continue;
            if(c.length==0) continue;
            double period=c.length/layer.speed;
            double first=layer.loop?-(layer.offset%c.length)/layer.speed:-layer.offset/layer.speed;
            require(!layer.loop || length/period<20000,"Too many layer repeats");
            int repeats=0;
            for(double base=first;base<=length;base+=period) {
                require(++repeats<=20002,"Too many layer repeats");
                Budget.poll();
                if(layer.loop && base>0 && base<length) points.add(base);
                for(double key:keys) {
                    if(points.size()>20000) throw new IllegalArgumentException("Too many unrolled keys");
                    double time=base+key/layer.speed;
                    if(time>=0 && time<=length) points.add(time);
                }
                require(points.size()<=20000,"Too many unrolled keys");
                if(!layer.loop) break;
            }
        }
        return points.stream().mapToDouble(Double::doubleValue).toArray();
    }
    double[] jumps() {
        if(!layers.isEmpty()) return unroll(true);
        var jumps=new TreeSet<Double>();
        for(var track:tracks.values()) {
            Key prev=null;
            for(Key key:track) {
                Budget.poll();
                if(key.time>0 && key.time<=length && (key.pre!=key.post || prev!=null && prev.mode.equals("step")))
                    jumps.add(key.time);
                if(prev!=null && key.easing!=null && key.easing.curve().equals("step")) {
                    int count=(int)key.easing.argument();
                    require(jumps.size()+count<=20000,"Too many easing steps");
                    for(int i=1;i<=count;i++) jumps.add(prev.time+(key.time-prev.time)*i/count);
                }
                prev=key;
            }
        }
        return jumps.stream().mapToDouble(Double::doubleValue).toArray();
    }
    public double[] knots() {
        if(!layers.isEmpty()) return unroll(false);
        var result=new TreeSet<Double>();
        for(var keys:tracks.values()) {
            Key a=null;
            for(var b:keys) {
                Budget.poll();
                result.add(b.time);
                if(dynamic) continue;
                if(a!=null && (a.handles!=null || b.handles!=null) && !a.mode.equals("step")
                        && !a.mode.equals("catmullrom") && !b.mode.equals("catmullrom") && b.easing==null) {
                    // Solve dy/du=0, then map each root through the time handles x(u).
                    double span=b.time-a.time;
                    for(int i=0;i<3;i++) {
                        double y0=a.post[i].at(a.time),y3=b.pre[i].at(b.time);
                        double y1=y0+(a.handles==null?0:a.handles[3][i]);
                        double y2=y3+(b.handles==null?0:b.handles[1][i]);
                        double A=y3-3*y2+3*y1-y0,B=y2-2*y1+y0,C=y1-y0;
                        double d=B*B-A*C;
                        if(d<0) continue;
                        double r=a.handles==null?0:Math.clamp(a.handles[2][i]/span,0,1);
                        double l=b.handles==null?1:1+Math.clamp(b.handles[0][i]/span,-1,0);
                        for(int sign=-1;sign<=1;sign+=2) {
                            double x=Math.abs(A)<1e-12?-C/(2*B):(-B+sign*Math.sqrt(d))/A;
                            double y=1-x;
                            if(x>0 && x<1) result.add(a.time+span*(3*y*y*x*r+3*y*x*x*l+x*x*x));
                        }
                    }
                } else if(a!=null && (a.mode.equals("catmullrom") || b.mode.equals("catmullrom")
                        || b.easing!=null && b.easing.curve().equals("catmullrom"))
                        && !a.mode.equals("step") && (b.easing==null || b.easing.curve().equals("catmullrom"))) {
                    // Recover the cubic coefficients from four evenly spaced values, then
                    // add both stationary points to the targets used by framing and fitting.
                    double span=b.time-a.time;
                    for(int i=0;i<3;i++) {
                        double u=a.post[i].at(a.time),v=b.pre[i].at(b.time);
                        double y=sample(keys,a.time+span/3,i),z=sample(keys,b.time-span/3,i);
                        double A=4.5*(v-3*z+3*y-u),B=4.5*(z-2*y+u)-A,C=v-u-A-B;
                        double d=B*B-3*A*C;
                        if(d<0) continue;
                        for(int sign=-1;sign<=1;sign+=2) {
                            double t=Math.abs(A)<1e-12?-C/(2*B):(-B+sign*Math.sqrt(d))/(3*A);
                            if(t>0 && t<1) result.add(a.time+t*span);
                        }
                    }
                }
                a=b;
            }
        }
        return result.stream().mapToDouble(Double::doubleValue).toArray();
    }
    /** First key strictly after t. An exact match uses its post value, including at a step. */
    private static int upperBound(List<Key> track,double t) {
        int lo=0,hi=track.size();
        while(lo<hi) {
            int mid=(lo+hi)>>>1;
            if(track.get(mid).time<=t) lo=mid+1; else hi=mid;
        }
        return lo;
    }
    private double sample(List<Key> track,double t,int i) {
        int right=upperBound(track,t);
        return sample(track,right,track.get(right-1),right==track.size()?null:track.get(right),t,t,i,null);
    }
    private double sample(List<Key> track,int right,Key a,Key b,double t,double life,int i,Molang.Runtime runtime) {
        if(a==null) return b.pre[i].at(t,life,runtime);
        double u=a.post[i].at(t,life,runtime);
        if(b==null) return u;
        double f=(t-a.time)/(b.time-a.time),v=b.pre[i].at(t,life,runtime);
        if(b.easing!=null && !b.easing.curve().equals("catmullrom")) return u+(v-u)*b.easing.at(f);
        if(a.mode.equals("step")) return u;
        if(!a.mode.equals("catmullrom") && !b.mode.equals("catmullrom") && b.easing==null) {
            if(a.handles==null && b.handles==null) return u+(v-u)*f;
            double span=b.time-a.time;
            double r=a.handles==null?0:Math.clamp(a.handles[2][i]/span,0,1);
            double l=b.handles==null?1:1+Math.clamp(b.handles[0][i]/span,-1,0);
            double lo=0,hi=1;
            for(int k=0;k<46;k++) {
                double x=(lo+hi)/2,y=1-x;
                if(3*y*y*x*r+3*y*x*x*l+x*x*x<f) lo=x; else hi=x;
            }
            double x=(lo+hi)/2,y=1-x;
            return y*y*y*u+3*y*y*x*(u+(a.handles==null?0:a.handles[3][i]))
                +3*y*x*x*(v+(b.handles==null?0:b.handles[1][i]))+x*x*x*v;
        }
        int prev=right-2,next=right+1;
        if(mode.equals("loop") && track.size()>=3) {
            if(prev<0) prev=track.size()-2;
            if(next>=track.size()) next=1;
        }
        double p=prev<0 || a.pre!=a.post?u:track.get(prev).post[i].at(t,life,runtime);
        double q=next>=track.size() || b.pre!=b.post?v:track.get(next).pre[i].at(t,life,runtime);
        return u+.5*f*(v-p+f*(2*p-5*u+4*v-q+f*(3*(u-v)+q-p)));
    }
    public static final class Pose {
        public final double[] matrix;
        public final boolean[] shown;
        private final int[] active;
        final double[] state;
        private final double[] local=new double[12],tmp=new double[3];
        private final double[] quatA=new double[4],quatB=new double[4],spin=new double[12];
        private final double[] orient=new double[12],frame=new double[9],zero=new double[3];
        public Pose(Scene scene) { this(scene,null); }
        Pose(Scene scene,int[] active) {
            this.active=active;
            int n=scene.bones.size(); matrix=new double[n*12]; shown=new boolean[n]; state=new double[10*n];
        }
        int size() { return active==null?shown.length:active.length; }
    }
    public void pose(Scene scene,double t,Pose out) {
        pose(scene,t,out,null);
    }
    /** CPU sampling only. A provider never changes the baked resource-pack tracks. */
    public void pose(Scene scene,double t,Pose out,Molang.Runtime runtime) {
        local(scene,t,out,runtime);
        compose(scene,out);
    }
    void local(Scene scene,double t,Pose out,Molang.Runtime runtime) {
        evaluateLocal(scene,t,t,out,runtime,false);
    }
    void evaluateLocal(Scene scene,double t,double life,Pose out,Molang.Runtime runtime,boolean instance) {
        var state=out.state;
        int n=out.size();
        for(int j=0;j<n;j++) {
            int i=out.active==null?j:out.active[j];
            System.arraycopy(scene.bones.get(i).rotation(),0,state,i*10,3);
            Arrays.fill(state,i*10+3,i*10+6,0);
            Arrays.fill(state,i*10+6,i*10+10,1);
            if(scene.initiallyHidden.get(i)) state[i*10+9]=-1;
        }
        for(int i=0;i<layers.size();i++) {
            var layer=layers.get(i);
            double local=layer.local(t,length);
            // The instance mixer consumes the primary weight once for the whole track.
            // Imported blends and attachments have their own clock and weight.
            double gain=layer.weight;
            if(instance && i>0) gain*=layer.clip.sourceWeight(local,life,runtime);
            if(!instance || gain!=0)
                layer.clip.apply(scene,local,instance?life:t*layer.speed+layer.offset,out,layer,gain,runtime);
        }
        if(layers.isEmpty() && !tracks.isEmpty()) apply(scene,t,life,out,new Layer(this,0,1,1,false,1,0,false),1,runtime);
    }
    // A CPU layer acts on authored local channels, before parent composition.
    // The carrier protocol cannot transport arbitrary mixed transforms.
    // A full transition also returns unkeyed channels to bind.
    void transition(Animation base,Pose sampled,Pose output,double weight) {
        require(global.equals(base.global) && mounts.equals(base.mounts),"Cannot transition between different rotation spaces");
        for(int start=0;start<output.state.length;start+=10) {
            Affine.blendRotation(output.state,start,sampled.state,weight,output.zero,output.quatA,output.quatB,output.spin);
            for(int j=start+3;j<start+9;j++) output.state[j]+=(sampled.state[j]-output.state[j])*weight;
            if(weight>=.5) output.state[start+9]=sampled.state[start+9];
        }
    }
    void mix(Animation base,Pose sampled,Pose output,double weight,BitSet mask,BitSet processed) {
        processed.clear();
        for(var layer:layers) for(var c:layer.clip.tracks.keySet()) {
            int i=c.bone,start=10*i+c.offset;
            if(mask!=null && !mask.get(i) || processed.get(start)) continue;
            processed.set(start);
            if(c.offset==0) require(global.get(i)==base.global.get(i) && Objects.equals(mounts.get(i),base.mounts.get(i)),
                "Cannot blend global and local rotation spaces");
            if(c.offset==0) {
                Affine.blendRotation(output.state,start,sampled.state,weight,output.zero,output.quatA,output.quatB,output.spin);
            } else if(c.offset==9) {
                if(weight>=.5) output.state[start]=sampled.state[start];
            } else for(int j=start;j<start+3;j++)
                output.state[j]+=(sampled.state[j]-output.state[j])*weight;
        }
    }
    void localRotation(Scene scene,int bone,Pose pose,double[] matrix,double[] quaternion,double[] zero) {
        int offset=10*bone;
        Affine.set(matrix,0,zero,pose.state,offset,null);
        int parent=scene.bones.get(bone).parent();
        if(parent>=0 && global.get(bone))
            Affine.global(pose.matrix,12*parent,12*mounts.getOrDefault(bone,-1),matrix,
                scene.bones.get(bone).pivot(),pose.state,offset,pose.frame);
        Tape.rotation(matrix,quaternion);
    }
    void compose(Scene scene,Pose out) {
        var state=out.state;
        int n=out.size();
        for(int j=0;j<n;j++) {
            int i=out.active==null?j:out.active[j];
            var b=scene.bones.get(i);
            Affine.set(out.local,0,b.pivot(),state,10*i,state);
            if(b.parent()>=0 && global.get(i))
                Affine.global(out.matrix,12*b.parent(),12*mounts.getOrDefault(i,-1),out.local,b.pivot(),state,10*i,out.frame);
            if(b.parent()<0) System.arraycopy(out.local,0,out.matrix,12*i,12);
            else Affine.compose(out.matrix,b.parent()*12,out.local,0,out.matrix,i*12);
            out.shown[i]=state[10*i+9]>.5 && (b.parent()<0 || out.shown[b.parent()]);
        }
    }
    private void apply(Scene scene,double t,double life,Pose out,Layer layer,double gain,Molang.Runtime runtime) {
        var state=out.state;
        for(var track:tracks.entrySet()) {
            Channel c=track.getKey();
            int bone=c.bone+layer.shift;
            double[] rotation=scene.bones.get(bone).rotation();
            var keys=track.getValue();
            int right=upperBound(keys,t);
            Key a=right==0?null:keys.get(right-1);
            Key b=right==keys.size()?null:keys.get(right);
            if(c.offset==9 && right==0) continue;
            boolean spherical=c.offset==0 && smooth.get(c.bone);
            if(spherical) {
                if(a==null) a=b;
                if(b==null) b=a;
                double f=right==0 || a==b || a.mode.equals("step")?0:(t-a.time)/(b.time-a.time);
                Affine.slerp(rotation,right==0?a.pre:a.post,b.pre,t,life,f,out.tmp,0,
                    out.quatA,out.quatB,out.spin,out.local,out.orient,out.zero,runtime);
            }
            for(int j=0;j<(c.offset==9?1:3);j++) {
                int k=bone*10+c.offset+j;
                double value;
                try { value=spherical?out.tmp[j]-rotation[j]:sample(keys,right,a,b,t,life,j,runtime); }
                catch(IllegalArgumentException invalid) {
                    throw new IllegalArgumentException(name+" / "+scene.bones.get(bone).name()+" / "+
                        switch(c.offset) {case 0->"rotation";case 3->"position";case 6->"scale";default->"visible";}+
                        "."+AXIS[j]+": "+invalid.getMessage(),invalid);
                }
                if(c.offset==3) value*=layer.gain;
                require(Double.isFinite(value),"Non-finite animation");
                if(c.offset==9) {
                    if(layer.override && gain>=.5) state[k]=value;
                    else if(gain>0 && value<=.5) state[k]=0;
                    else if(gain>0 && state[k]<0) state[k]=value;
                } else if(layer.override) state[k]+=(value+(c.offset==0?rotation[j]:0)-state[k])*gain;
                else if(c.offset==6) state[k]*=1+(value-1)*gain;
                else state[k]+=value*gain;
            }
        }
    }
}

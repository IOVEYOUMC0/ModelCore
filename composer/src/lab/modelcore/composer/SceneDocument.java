package lab.modelcore.composer;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;

/**
 * Version 1 authoring format. File and Java callers enter through the same validator.
 * All IDs are logical catalog references. No evaluation, file includes or world actions.
 */
public final class SceneDocument {
    public static final int MAX_BYTES=1_048_576;
    public record Node(String key,String model,String parent,String viewport,boolean visible) {}
    public record Parameter(double min,double max,double initial,String unit) {}
    public record Camera(double yaw,double pitch,double zoom) {}
    public record Resource(String backend,Set<String> clips,Set<String> anchors,Set<String> viewports) {
        public Resource {
            clips=Set.copyOf(clips);
            anchors=Set.copyOf(anchors);
            viewports=Set.copyOf(viewports);
        }
    }
    /** Linear track. The same key may have multiple writers. */
    public record Track(String key,int tick,int duration,double from,double to,int priority) {}
    /** A discrete action is referenced by index in a track. Text is always plain text. */
    public record Event(int index,int tick,String action,String target,String key,String value,String anchor,
                        String color,String fallback,String zh) {
        public String text(Locale locale) { return "zh".equals(locale.getLanguage()) && !zh.isEmpty()?zh:fallback; }
    }

    private final String source,id,backend;
    private final int duration;
    private final Camera camera;
    private final Map<String,Node> nodes=new LinkedHashMap<>();
    private final Map<String,Parameter> parameters=new LinkedHashMap<>();
    private final Map<String,Integer> marks=new LinkedHashMap<>();
    private final Set<Integer> waits=new TreeSet<>();
    private final List<Track> tracks=new ArrayList<>();
    private final List<Event> events=new ArrayList<>();
    private static final String KEY="[a-z0-9_][a-z0-9_.-]{0,63}";
    private static final String RESOURCE="(?:[a-z0-9_.-]+:)?[a-z0-9_][a-z0-9_./-]{0,127}";
    private static final String NAMESPACED="[a-z0-9_.-]+:[a-z0-9_][a-z0-9_./-]{0,127}";

    public String id() { return id; }
    public String source() { return source; }
    public String backend() { return backend; }
    public int duration() { return duration; }
    public Camera camera() { return camera; }
    public Map<String,Node> nodes() { return Collections.unmodifiableMap(nodes); }
    public Map<String,Parameter> parameters() { return Collections.unmodifiableMap(parameters); }
    public Map<String,Integer> marks() { return Collections.unmodifiableMap(marks); }
    public Set<Integer> waits() { return Collections.unmodifiableSet(waits); }
    public List<Track> tracks() { return Collections.unmodifiableList(tracks); }
    public List<Event> events() { return Collections.unmodifiableList(events); }
    public static String parameterKey(String node,String key) {
        if(node.isEmpty()) return key.contains(":")?key:"param:"+key;
        return "scene:"+node+"/parameter/"+key.replace(":","//");
    }

    /** Bounded UTF-8 input. The caller owns the stream. */
    public static SceneDocument read(String source,InputStream input) throws IOException {
        byte[] data=input.readNBytes(MAX_BYTES+1);
        if(data.length>MAX_BYTES) throw new IOException(source+" exceeds 1 MiB");
        return parse(source,StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString());
    }
    public static SceneDocument parse(String source,String text) {
        if(text.length()>MAX_BYTES || text.getBytes(StandardCharsets.UTF_8).length>MAX_BYTES)
            throw new IllegalArgumentException(source+" exceeds 1 MiB");
        try { return compile(source,Json.object(Json.parse(text,()->{},65536),"$")); }
        catch(IllegalArgumentException e) {
            if(e.getMessage()!=null && e.getMessage().startsWith(source+" ")) throw e;
            throw new IllegalArgumentException(source+" "+e.getMessage(),e);
        }
    }
    public static SceneDocument compile(String source,Map<String,Object> root) {
        try { return new SceneDocument(Objects.requireNonNull(source),root); }
        catch(IllegalArgumentException e) { throw new IllegalArgumentException(source+" "+e.getMessage(),e); }
    }
    private SceneDocument(String source,Map<String,Object> root) {
        this.source=source;
        var r=new Row("$",root);
        r.keys("version id duration backend camera models parameters timeline");
        r.integer("version",1,1,-1);
        id=r.match("id",NAMESPACED);
        duration=r.integer("duration",1,72000,-1);
        backend=r.optional("backend","any");
        r.check(Set.of("ray","native","any").contains(backend),"backend","choose ray, native or any");
        var c=new Row("$.camera",r.map("camera"));
        c.keys("yaw pitch zoom");
        camera=new Camera(c.number("yaw",-3600,3600,0),c.number("pitch",-70,70,20),c.number("zoom",.25,3.36,1));
        var models=r.map("models");
        r.check(!models.isEmpty() && models.size()<=128,"models","declare 1..128 nodes");
        for(var e:models.entrySet()) {
            String k=e.getKey();
            r.check(k.matches(KEY),"models."+k,"use a stable local node id");
            var row=new Row("$.models."+k,e.getValue() instanceof String?Map.of("model",e.getValue()):e.getValue());
            row.keys("model parent viewport visible");
            var parent=row.optional("parent","");
            var profile=row.optional("viewport","");
            row.check(profile.isEmpty() || profile.matches("[a-z0-9_.-]{1,48}"),"viewport","use a compiled viewport id");
            nodes.put(k,new Node(k,row.match("model",RESOURCE),parent,profile,row.flag("visible",true)));
        }
        for(var node:nodes.values()) {
            var seen=new HashSet<String>();
            for(String k=node.key;!k.isEmpty();k=nodes.get(k).parent) {
                r.check(nodes.containsKey(k),"models."+node.key+".parent","declare missing node "+k);
                r.check(seen.add(k),"models."+node.key+".parent","break parent cycle at "+k);
            }
        }
        var specs=r.map("parameters");
        r.check(specs.size()<=128,"parameters","at most 128 parameters");
        for(var e:specs.entrySet()) {
            String k=e.getKey();
            var p=new Row("$.parameters."+k,e.getValue());
            p.keys("min max default unit");
            p.check(k.matches(RESOURCE) && !k.startsWith("scene:") && !k.startsWith("view:") && !k.startsWith("param:"),
                "key","use a parameter id outside the scene, view and param namespaces");
            double lo=p.required("min",-1e9,1e9),hi=p.required("max",-1e9,1e9);
            p.check(lo<hi,"max","must exceed min");
            parameters.put(k,new Parameter(lo,hi,p.number("default",lo,hi,lo),p.optional("unit","")));
        }
        var list=Json.list(root.get("timeline"),"$.timeline");
        r.check(!list.isEmpty() && list.size()<=2048,"timeline","declare 1..2048 actions");
        for(int i=0;i<list.size();i++) compileEvent(new Row("$.timeline["+i+"]",list.get(i)),i);
        r.check(tracks.size()<=4096,"timeline","split the scene into at most 4096 tracks");
    }

    private void compileEvent(Row row,int index) {
        int t=row.integer("tick",0,duration,-1);
        int len=row.integer("duration",0,duration-t,0);
        int priority=row.integer("priority",-1024,1024,0);
        String action=row.match("action",KEY);
        String target=row.optional("target","");
        String fields=switch(action) {
            case "show","hide" -> "target";
            case "move","rotate","scale" -> "target from to duration";
            case "parameter" -> "target key from value duration";
            case "play" -> "target clip from to duration";
            case "highlight","style" -> "target anchor color style";
            case "camera" -> "from to duration";
            case "overview" -> "from duration";
            case "focus" -> "target anchor from to duration";
            case "annotate" -> "target anchor key text zh";
            case "item" -> "target item";
            case "text","hint","wait_for_input" -> "key text zh";
            case "mark" -> "";
            default -> throw row.error("action","unknown "+action+" on "+target+", use a documented scene v1 action");
        };
        row.keys("tick action step priority "+fields);
        if(fields.startsWith("target") && !(action.equals("parameter") && target.isEmpty()))
            row.check(nodes.containsKey(target),"target","declare node "+target+" in models");
        if(row.has("step") || action.equals("mark")) {
            String mark=row.match("step",NAMESPACED);
            row.check(marks.putIfAbsent(mark,t)==null,"step","duplicate "+mark);
        }
        String prefix="scene:"+target+"/";
        String value="",key=row.optional("key",""),anchor=row.optional("anchor",""),color=row.optional("color","#FFD54F");
        String text=row.optional("text",""),zh=row.optional("zh","");
        if(!text.isEmpty() || !zh.isEmpty() || Set.of("text","hint","annotate").contains(action))
            row.check(!text.isBlank() && key.matches(RESOURCE),"text","supply a localization key and fallback text");
        if(row.has("anchor")) row.check(!anchor.isBlank(),"anchor","expected a bone or locator for "+target);
        switch(action) {
            case "show","hide" -> constant(prefix+"visible",t,action.equals("show")?1:0,priority);
            case "move","rotate" -> {
                double max=action.equals("move")?4096:36000;
                for(int axis=0;axis<3;axis++) {
                    double a=row.component("from",axis,-max,max,0),b=row.component("to",axis,-max,max,Double.NaN);
                    tracks.add(new Track(prefix+action+axis,t,len,a,b,priority));
                }
            }
            case "scale" -> tracks.add(new Track(prefix+"scale",t,len,row.number("from",.001,128,1),row.required("to",.001,128),priority));
            case "play" -> {
                value=row.requiredText("clip");
                constant(prefix+"play",t,index,priority);
                tracks.add(new Track(prefix+"phase",t,len,row.number("from",0,1,0),row.number("to",0,1,len>0?1:0),priority));
            }
            case "parameter" -> {
                var p=parameters.get(key);
                row.check(p!=null,"key","declare bounds for "+key+" on "+target);
                var name=parameterKey(target,key);
                tracks.add(new Track(name,t,len,row.number("from",p.min,p.max,p.initial),row.required("value",p.min,p.max),priority));
            }
            case "highlight","style" -> {
                value=row.optional("style","tint");
                row.check(Set.of("none","tint","dim","outline","outline_two","isolate","explode").contains(value),
                    "style","unsupported style on "+target);
                row.check(value.equals("none") || !anchor.isEmpty(),"anchor","select a bone on "+target);
                row.check(color.matches("#[0-9a-fA-F]{6}"),"color","expected #RRGGBB");
                constant(prefix+"style",t,index,priority);
            }
            case "focus" -> {
                constant("view:target",t,index,priority);
                tracks.add(new Track("view:focus",t,len,row.number("from",0,1,0),row.number("to",0,1,1),priority));
            }
            case "overview","camera" -> {
                if(action.equals("overview")) {
                    constant("view:target",t,-1,priority);
                    constant("view:focus",t,0,priority);
                }
                double[] defaults={camera.yaw,camera.pitch,camera.zoom},lo={-3600,-70,.25},hi={3600,70,3.36};
                for(int a=0;a<3;a++) {
                    var start=row.component("from",a,lo[a],hi[a],defaults[a]);
                    var end=action.equals("overview")?defaults[a]:row.component("to",a,lo[a],hi[a],Double.NaN);
                    tracks.add(new Track("view:camera"+a,t,len,start,end,priority));
                }
            }
            case "annotate" -> constant(prefix+"annotation",t,index,priority);
            case "text" -> constant("view:caption",t,index,priority);
            case "item" -> {
                value=row.match("item",RESOURCE);
                constant(prefix+"item",t,index,priority);
            }
            case "wait_for_input" -> {
                row.check(t>0 && waits.add(t),"tick","use one wait per positive tick");
                constant("view:wait",t,index,priority);
            }
        }
        events.add(new Event(index,t,action,target,key,value,anchor,color,text,zh));
    }
    private void constant(String key,int t,double value,int priority) {
        tracks.add(new Track(key,t,0,value,value,priority));
    }
    /** Resolve all catalog references before publishing a new document. */
    public void validate(Function<String,Resource> catalog) {
        var resolved=new HashMap<String,Resource>();
        for(var n:nodes.values()) {
            var r=resolved.computeIfAbsent(n.model,catalog);
            String at=source+" $.models."+n.key+" ("+n.model+") ";
            if(r==null) throw new IllegalArgumentException(at+"missing model, compile and deploy it first");
            if(!backend.equals("any") && !backend.equals(r.backend))
                throw new IllegalArgumentException(at+"requires "+backend+", got "+r.backend);
            if(!n.viewport.isEmpty() && !r.viewports.contains(n.viewport))
                throw new IllegalArgumentException(at+"missing viewport "+n.viewport+", export menu_viewports");
        }
        for(var e:events) if(!e.target.isEmpty()) {
            var r=resolved.get(nodes.get(e.target).model);
            String at=source+" $.timeline["+e.index+"] tick "+e.tick+" ("+e.target+") ";
            if(e.action.equals("play") && !r.clips.contains(e.value))
                throw new IllegalArgumentException(at+"clip "+e.value+" missing, check import_clips");
            String lookup=e.anchor.startsWith("@")?"visual:"+e.anchor.substring(1):e.anchor;
            if(!lookup.isEmpty() && !r.anchors.contains(lookup))
                throw new IllegalArgumentException(at+"anchor "+e.anchor+" missing, export components or runtime nodes");
        }
    }

    private record Row(String path,Map<String,Object> data) {
        Row(String path,Object raw) { this(path,Json.object(raw,path)); }
        IllegalArgumentException error(String field,String message) {
            return new IllegalArgumentException(path+"."+field+" "+message);
        }
        void check(boolean ok,String field,String message) { if(!ok) throw error(field,message); }
        void keys(String fields) {
            var allowed=Arrays.asList(fields.split(" "));
            for(var k:data.keySet()) check(allowed.contains(k),k,"unknown field, allowed "+fields);
        }
        boolean has(String k) { return data.containsKey(k); }
        Map<String,Object> map(String k) { return Json.object(data.getOrDefault(k,Map.of()),path+"."+k); }
        boolean flag(String k,boolean def) {
            var v=data.getOrDefault(k,def);
            check(v instanceof Boolean,k,"expected a boolean");
            return (boolean)v;
        }
        String optional(String k,String def) {
            var v=data.getOrDefault(k,def);
            check(v instanceof String s && s.length()<=256 && s.chars().noneMatch(Character::isISOControl),k,"expected plain text up to 256 characters");
            return (String)v;
        }
        String requiredText(String k) {
            String s=optional(k,"");
            check(!s.isBlank(),k,"supply a nonempty string");
            return s;
        }
        String match(String k,String pattern) {
            String s=requiredText(k);
            check(s.matches(pattern) && !s.contains("..") && !s.contains("//"),k,"invalid id "+s);
            return s;
        }
        double bound(String k,Object v,double lo,double hi) {
            check(v instanceof Number n && n.doubleValue()>=lo && n.doubleValue()<=hi,k,"expected "+lo+".."+hi);
            return ((Number)v).doubleValue();
        }
        double required(String k,double lo,double hi) { return bound(k,data.get(k),lo,hi); }
        double number(String k,double lo,double hi,double def) { return bound(k,data.getOrDefault(k,def),lo,hi); }
        int integer(String k,int lo,int hi,int def) {
            double v=number(k,lo,hi,def);
            check((int)v==v,k,"expected integer");
            return (int)v;
        }
        double component(String k,int index,double lo,double hi,double def) {
            if(!has(k) && !Double.isNaN(def)) return def;
            var v=Json.list(data.get(k),path+"."+k);
            check(v.size()==3,k,"expected [x,y,z] or [yaw,pitch,zoom]");
            return bound(k+"["+index+"]",v.get(index),lo,hi);
        }
    }
}

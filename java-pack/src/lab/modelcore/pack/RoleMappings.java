package lab.modelcore.pack;

import java.util.*;
import static lab.modelcore.compiler.Data.map;

/** Pure resolver shared by the read-only source scan and deployed Native skeletons.
 * Keys are canonical for the supplied skeleton. Ambiguity never picks the first match. */
public final class RoleMappings {
    private RoleMappings() {}
    public record Node(String key,String id,String name,int parent) {}
    public record Clip(String name,int index,double seconds,Map<String,Double> markers) {}
    public record Slot(String node,List<Double> offset,List<Double> rotation,double scale) {}
    public record Action(Clip clip,String marker,Double seconds,boolean fallback) {}
    public record Region(String id,String node,List<Double> bounds) {}
    public record Parameter(String type,String target,String layer,int priority,boolean menu) {}
    public record Result(String role,boolean ready,Map<String,Slot> slots,Map<String,Action> actions,
                         List<Region> regions,Map<String,Parameter> parameters,List<String> issues) {
        public Map<String,Object> report() {
            var points=new TreeMap<String,Object>();
            slots.forEach((k,v)->points.put(k,v.node()));
            var clips=new TreeMap<String,Object>();
            actions.forEach((k,v)->clips.put(k,map("clip",v.clip().name(),"marker",v.marker(),
                "seconds",v.seconds(),"fallback",v.fallback())));
            return map("role",role,"ready",ready,"slots",points,"actions",clips,
                "regions",regions.stream().map(Region::id).toList(),
                "parameters",parameters.keySet().stream().sorted().toList(),"issues",issues);
        }
    }
    private static void check(boolean ok,String reason) {
        if(!ok) throw new IllegalArgumentException(reason);
    }
    private static Map<String,?> row(Object raw,String key) {
        if(!(raw instanceof Map<?,?> m) || m.size()>128) throw new IllegalArgumentException("Invalid mapping "+key);
        var result=new LinkedHashMap<String,Object>();
        for(var e:m.entrySet()) {
            String name=word(e.getKey(),key);
            check(name.matches("[a-zA-Z0-9_./:-]{1,64}"),"Invalid name "+name);
            result.put(name,e.getValue());
        }
        return result;
    }
    private static Map<String,?> section(Map<String,?> cfg,String name) {
        return cfg.containsKey(name)?row(cfg.get(name),name):Map.of();
    }
    private static String word(Object value,String name) {
        if(!(value instanceof String s) || s.isBlank() || s.length()>4096)
            throw new IllegalArgumentException("Missing or invalid "+name);
        return s;
    }
    private static boolean flag(Map<String,?> cfg,String name,boolean fallback) {
        if(!cfg.containsKey(name)) return fallback;
        if(cfg.get(name) instanceof Boolean b) return b;
        throw new IllegalArgumentException("Invalid boolean "+name);
    }
    private static double number(Object raw,double min,double max) {
        if(raw instanceof Number n && n.doubleValue()>=min && n.doubleValue()<=max) return n.doubleValue();
        throw new IllegalArgumentException("Expected number in "+min+".."+max);
    }
    private static List<Double> vector(Map<String,?> cfg,String name,int size) {
        if(!cfg.containsKey(name) && size==3) return List.of(0.,0.,0.);
        if(!(cfg.get(name) instanceof List<?> values) || values.size()!=size)
            throw new IllegalArgumentException("Expected "+size+" numbers for "+name);
        double limit=name.equals("offset")?64:4096;
        return values.stream().map(v->number(v,-limit,limit)).toList();
    }

    private static final class Index {
        final List<Node> nodes;
        final Map<String,List<Integer>> byName=new HashMap<>(), paths=new LinkedHashMap<>();
        final Map<String,Integer> keys=new HashMap<>();
        final List<String> names=new ArrayList<>();
        Index(List<Node> nodes) {
            this.nodes=nodes;
            for(int i=0;i<nodes.size();i++) {
                Node n=nodes.get(i);
                String parent=n.parent()<0?"":names.get(n.parent());
                String path=parent!=null && parent.length()+n.name().length()<4096?parent+"/"+n.name():null;
                names.add(path);
                if(path!=null) paths.computeIfAbsent(path,k->new ArrayList<>()).add(i);
                byName.computeIfAbsent(n.name(),k->new ArrayList<>()).add(i);
                if(!n.id().isBlank() && !n.id().equals(n.name()))
                    byName.computeIfAbsent(n.id(),k->new ArrayList<>()).add(i);
                keys.put(n.key(),i);
            }
        }
        String find(String selector,String label,List<String> issues) {
            var path=selector.startsWith("/")?selector:"/"+selector;
            var candidates=selector.contains("/")?paths.get(path):byName.get(selector);
            if(keys.containsKey(selector) && (candidates==null || !selector.contains("/"))) return selector;
            if(candidates!=null && candidates.size()==1) return nodes.get(candidates.getFirst()).key();
            String shortName=selector.substring(selector.lastIndexOf('/')+1);
            var alternatives=candidates!=null?candidates:byName.get(shortName);
            var hints=alternatives==null?paths.keySet().stream().limit(8).toList()
                :alternatives.stream().limit(16).map(i->names.get(i)+" ["+nodes.get(i).key()+"]").toList();
            issues.add(label+(candidates==null?" missing ":" ambiguous ")+selector+" candidates="+hints);
            return null;
        }
    }
    public static Result resolve(Map<String,?> cfg,List<Node> nodes,List<Clip> clips) {
        var issues=new ArrayList<String>();
        var slots=new LinkedHashMap<String,Slot>();
        var actions=new LinkedHashMap<String,Action>();
        var regions=new ArrayList<Region>();
        var parameters=new LinkedHashMap<String,Parameter>();
        String role="";
        boolean ready=true;
        try {
            role=word(cfg.get("role"),"role");
            check(role.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"),"Expected namespaced role");
            var index=new Index(nodes);
            for(var e:section(cfg,"slots").entrySet()) {
                var name=e.getKey();
                var s=row(e.getValue(),name);
                boolean required=flag(s,"required",false);
                String key=index.find(word(s.get("point"),"point"),(required?"required ":"optional ")+name,issues);
                if(key==null) { ready&=!required; continue; }
                slots.put(name,new Slot(key,vector(s,"offset",3),vector(s,"rotation",3),
                    s.containsKey("scale")?number(s.get("scale"),1./64,16):1));
            }
            for(var e:section(cfg,"actions").entrySet()) {
                var name=e.getKey();
                var a=row(e.getValue(),name);
                if(!(a.get("clips") instanceof List<?> variants) || variants.isEmpty() || variants.size()>64)
                    throw new IllegalArgumentException(name+" requires 1..64 clips");
                Clip chosen=null;
                for(var value:variants) {
                    String candidate=word(value,"clip");
                    var matches=clips.stream().filter(c->candidate.equals(c.name())).limit(2).toList();
                    if(matches.size()==1) { chosen=matches.getFirst(); break; }
                    if(matches.size()>1) issues.add(name+" ambiguous clip "+candidate);
                }
                boolean required=flag(a,"required",true);
                if(chosen==null) {
                    issues.add((required?"required ":"optional ")+name+" missing clips "+variants);
                    ready&=!required;
                    continue;
                }
                if(!chosen.name().equals(variants.getFirst())) issues.add(name+" alternate clip "+chosen.name());
                var marker=a.containsKey("marker")?word(a.get("marker"),"marker"):"";
                Double time=marker.isEmpty()?null:chosen.markers().get(marker);
                boolean fallback=false;
                if(!marker.isEmpty() && time==null) {
                    if(a.containsKey("fallback-phase") && chosen.seconds()>0) {
                        time=number(a.get("fallback-phase"),0,1)*chosen.seconds();
                        fallback=true;
                        issues.add(name+" missing "+marker+" fallback "+time+"s");
                    } else {
                        issues.add(name+" missing "+marker+", needs fallback-phase and clip duration");
                        ready&=!required;
                        continue;
                    }
                }
                actions.put(name,new Action(chosen,marker,time,fallback));
            }
            for(var e:section(cfg,"regions").entrySet()) {
                var def=row(e.getValue(),e.getKey());
                boolean fixed=flag(def,"fixed",false);
                check(fixed!=def.containsKey("slot"),"Use one of fixed: true or slot for "+e.getKey());
                var slot=fixed?null:slots.get(word(def.get("slot"),"slot"));
                if(!fixed && slot==null) { issues.add(e.getKey()+" region missing slot"); continue; }
                check(def.containsKey("box")!=def.containsKey("sphere"),"Expected box or sphere");
                var b=def.containsKey("box")?vector(def,"box",6):vector(def,"sphere",4);
                check(b.size()==4?b.get(3)>0:b.get(0)<=b.get(3)&&b.get(1)<=b.get(4)&&b.get(2)<=b.get(5),
                    "Invalid bounds for "+e.getKey());
                regions.add(new Region(e.getKey(),fixed?"":slot.node(),b));
            }
            int menu=0;
            var targets=new HashSet<String>();
            for(var e:section(cfg,"parameters").entrySet()) {
                String name=e.getKey();
                var p=row(e.getValue(),name);
                String type=word(p.get("type"),"type");
                check(Set.of("progress","boolean","item","visibility").contains(type),"Invalid type "+type);
                boolean slot=type.equals("item") || type.equals("visibility");
                String target=word(p.get(slot?"slot":"action"),name);
                if(!(slot?slots:actions).containsKey(target)) issues.add(name+" unavailable target "+target);
                String layer=p.containsKey("layer")?word(p.get("layer"),"layer"):name;
                check(layer.matches("[a-zA-Z0-9_./:-]{1,64}"),"Invalid layer "+layer);
                check(targets.add(slot?type+":"+target:"layer:"+layer),"Duplicate parameter target "+name);
                double priority=p.containsKey("priority")?number(p.get("priority"),-32768,32767):0;
                check(priority==Math.rint(priority),"Priority must be integral");
                boolean preview=flag(p,"menu",false);
                if(preview) check(!slot && ++menu<=1,"Select at most one menu action");
                parameters.put(name,new Parameter(type,target,layer,(int)priority,preview));
            }
        } catch(IllegalArgumentException invalid) {
            ready=false;
            issues.add("invalid mapping: "+invalid.getMessage());
        }
        return new Result(role,ready,Map.copyOf(slots),Map.copyOf(actions),List.copyOf(regions),
            Map.copyOf(parameters),List.copyOf(issues));
    }
}

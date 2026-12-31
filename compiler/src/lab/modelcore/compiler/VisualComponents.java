package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** Compile stable author selectors into virtual leaves. A leaf never changes the animation hierarchy. */
final class VisualComponents {
    record Leaf(String key,int parent,List<String> sources) {}
    private final Scene scene;
    final List<Leaf> leaves=new ArrayList<>();
    private final Map<String,Integer> named=new LinkedHashMap<>();
    private final Map<Geometry,Integer> owners=new IdentityHashMap<>();

    VisualComponents(Scene scene,List<Geometry> geometry,Map<String,Object> definitions) {
        this.scene=scene;
        require(definitions.size()<=2047,"At most 2047 visual components");
        if(definitions.isEmpty()) return;
        var sources=new IdentityHashMap<Map<String,Object>,List<Geometry>>();
        var aliases=new HashMap<String,List<Map<String,Object>>>();
        for(var part:geometry) {
            var source=scene.elements.get(part.box!=null?part.box:part.sourceTriangle);
            if(source==null) continue;
            var parts=sources.get(source);
            if(parts==null) {
                sources.put(source,parts=new ArrayList<>());
                String uuid=str(source,"uuid",""),name=str(source,"name","");
                if(!uuid.isBlank()) alias(aliases,"uuid:"+uuid,source);
                if(!name.isBlank()) {
                    alias(aliases,"name:"+name,source);
                    var path=new ArrayDeque<String>();
                    for(int j=part.bone;j>=0;j=scene.bones.get(j).parent()) path.addFirst(scene.bones.get(j).name());
                    alias(aliases,"path:"+String.join("/",path)+"/"+name,source);
                }
                for(var tag:rows(source,"modelcore_tags")) alias(aliases,"tag:"+tag,source);
            }
            parts.add(part);
        }
        var visited=Collections.newSetFromMap(new IdentityHashMap<Map<String,Object>,Boolean>());
        for(var entry:new TreeMap<>(definitions).entrySet()) {
            String id=entry.getKey();
            require(id.matches("[a-z0-9_.-]{1,48}"),"Invalid visual component "+id);
            int index=scene.bones.size()+leaves.size();
            var selectors=list(entry.getValue());
            require(!selectors.isEmpty() && selectors.size()<=1024,"Expected 1..1024 selectors for @"+id);
            int parent=-1;
            var ids=new ArrayList<String>();
            for(var raw:selectors) {
                Budget.poll();
                String ref=String.valueOf(raw);
                var matches=aliases.getOrDefault(ref,List.of());
                require(!matches.isEmpty(),"Missing geometry "+ref+" for @"+id);
                require(ref.startsWith("tag:") || matches.size()==1,"Ambiguous geometry "+ref+" for @"+id+" (use uuid: or path:)");
                for(var element:matches) {
                    require(visited.add(element),"Overlapping geometry "+ref+" for @"+id);
                    String uuid=str(element,"uuid","");
                    if(!uuid.isBlank()) require(aliases.get("uuid:"+uuid).size()==1,"Duplicate geometry UUID "+uuid);
                    ids.add(uuid.isBlank()?ref:"uuid:"+uuid);
                    for(var part:sources.get(element)) {
                        if(parent<0) parent=part.bone;
                        require(parent==part.bone,"@"+id+" spans motion bones. Define one leaf per bone and union their queries");
                        owners.put(part,index);
                    }
                }
            }
            named.put("@"+id,index);
            leaves.add(new Leaf("@"+id,parent,List.copyOf(ids)));
        }
    }
    private static void alias(Map<String,List<Map<String,Object>>> aliases,String key,Map<String,Object> element) {
        aliases.computeIfAbsent(key,k->new ArrayList<>()).add(element);
    }
    int owner(Geometry part) {
        if(owners.isEmpty()) return part.bone;
        var index=owners.get(part);
        return index==null?part.bone:index;
    }
    int size() { return scene.bones.size()+leaves.size(); }
    boolean visual(int index) { return index>=scene.bones.size(); }
    Leaf leaf(int index) { return leaves.get(index-scene.bones.size()); }
    int parent(int index) { return visual(index)?leaf(index).parent():scene.bones.get(index).parent(); }
    int resolve(String path) {
        if(named.containsKey(path)) return named.get(path);
        int index=ModelPose.resolve(scene,path).bone();
        require(index>=0 && index<scene.bones.size(),"Unknown component root "+path);
        return index;
    }
    Map<String,List<String>> report() {
        var map=new LinkedHashMap<String,List<String>>();
        for(var leaf:leaves) map.put(leaf.key,leaf.sources);
        return map;
    }
}

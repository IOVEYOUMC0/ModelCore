package lab.modelcore.pack;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import lab.modelcore.compiler.Budget;
import lab.modelcore.composer.Json;
import static lab.modelcore.compiler.Data.*;

/** Optional author-defined, namespaced variants. Only fully resolved rows reach the ordinary catalog. */
final class ResourceVariants {
    static final String FILE="model-resources.json";
    private final Map<String,Object> definitions=new LinkedHashMap<>();
    private final Map<String,Map<String,Object>> resolved=new LinkedHashMap<>();
    private final Map<String,List<String>> parents=new LinkedHashMap<>();
    private final Map<String,String> keys=new LinkedHashMap<>();
    private final Set<String> stack=new LinkedHashSet<>();
    private long expanded;

    static ResourceVariants load(Path root) throws IOException {
        var result=new ResourceVariants();
        var file=root.resolve(FILE);
        if(Files.notExists(file,LinkOption.NOFOLLOW_LINKS)) return result;
        try {
            var doc=obj(Json.parse(PackBuilder.config(file),Budget::poll,100_000));
            require(Set.of("templates","models").containsAll(doc.keySet()),"Expected templates and models");
            for(String group:List.of("templates","models")) {
                for(var e:sub(doc,group).entrySet()) {
                    var key=e.getKey();
                    require(key.matches("[a-z0-9_-]{1,32}:[a-z0-9_.-]{1,64}") && !key.contains(".."),"Invalid resource key "+key);
                    require(!result.definitions.containsKey(key),"Duplicate resource key "+key);
                    result.definitions.put(key,e.getValue());
                    require(result.definitions.size()<=1024,"Too many templates and models");
                    if(group.equals("models")) {
                        var options=obj(e.getValue());
                        var id=str(options,"id",key.replace(":","__")).toLowerCase(Locale.ROOT);
                        require(result.keys.putIfAbsent(id,key)==null,"Duplicate catalog ID "+id+" in "+key);
                    }
                }
            }
            for(var key:result.definitions.keySet()) result.resolve(key);
        } catch(IllegalArgumentException e) {
            throw new IllegalArgumentException(FILE+": "+e.getMessage(),e);
        }
        return result;
    }

    void append(List<Object> rows,PackBuilder.Profile profile) {
        keys.forEach((id,key)->{
            require(rows.size()<PackBuilder.LOGICAL_MODEL_LIMIT,"Too many logical models including "+key);
            var options=new LinkedHashMap<>(resolved.get(key));
            options.put("id",id);
            options.putIfAbsent("name",key.substring(key.indexOf(':')+1));
            require(!str(options,"file","").isEmpty(),FILE+" "+key+": missing file");
            if(profile==PackBuilder.Profile.NATIVE_ONLY) options.putIfAbsent("backend","native");
            rows.add(options);
        });
    }

    String key(String id) { return keys.get(id); }
    Map<String,List<String>> links() { return Collections.unmodifiableMap(parents); }

    private Map<String,Object> resolve(String key) {
        if(resolved.containsKey(key)) return resolved.get(key);
        Budget.poll();
        require(stack.size()<48,"Reference depth exceeded at "+key);
        require(stack.add(key),"Resource cycle "+String.join(" -> ",stack)+" -> "+key);
        require(definitions.containsKey(key),"Missing resource reference "+String.join(" -> ",stack));
        var raw=obj(definitions.get(key));
        var deps=new LinkedHashSet<String>();
        var result=new LinkedHashMap<String,Object>();
        if(raw.containsKey("extends")) {
            var parent=str(raw,"extends","");
            deps.add(parent);
            result.putAll(resolve(parent));
            result.remove("id");
            result.remove("name");
        }
        for(var e:sub(raw,"references").entrySet()) {
            String option=e.getKey(), target=Objects.toString(e.getValue(),"");
            require(!Set.of("extends","references","id","name").contains(option),key+" cannot reference "+option);
            deps.add(target);
            var source=resolve(target);
            require(source.containsKey(option),key+" cannot reference missing "+target+"."+option);
            result.put(option,source.get(option));
        }
        var own=new LinkedHashMap<>(raw);
        own.remove("extends");
        own.remove("references");
        merge(result,own);
        // Count repeated references as expanded content, even though immutable lists and maps are shared.
        expanded+=Json.compact(result).length();
        require(expanded<=8L<<20,"Expanded resource limit near "+key);
        stack.remove(key);
        parents.put(key,List.copyOf(deps));
        var frozen=Collections.unmodifiableMap(result);
        resolved.put(key,frozen);
        return frozen;
    }

    private static void merge(Map<String,Object> target,Map<String,Object> patch) {
        for(var e:patch.entrySet()) {
            var k=e.getKey();
            if(e.getValue()==null) target.remove(k);
            else if(e.getValue() instanceof Map<?,?>) {
                var fields=target.get(k) instanceof Map<?,?> ? new LinkedHashMap<>(sub(target,k)) : map();
                merge(fields,obj(e.getValue()));
                target.put(k,Collections.unmodifiableMap(fields));
            } else target.put(k,e.getValue());
        }
    }
}

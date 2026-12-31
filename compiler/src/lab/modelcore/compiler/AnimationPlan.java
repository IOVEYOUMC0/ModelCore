package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** Resolve one source namespace without touching tracks, bones or expressions. */
final class AnimationPlan {
    final Map<String,Map<String,Object>> actions=new LinkedHashMap<>();
    final Map<String,String> references=new LinkedHashMap<>();
    final Map<String,Object> visibility=new LinkedHashMap<>();
    private final Set<String> names;
    private final Map<String,Object> selection;
    private static final List<String> SELECTORS=List.of("animation","animations","import_clips",
        "layers","blend","duration","loop_mode","visibility","page_clips","invalid_clips","runtime_animation");

    static AnimationPlan select(Scene scene,Map<String,Object> options) {
        var plan=scene.importPlan;
        if(plan!=null && !options.containsKey("page_clips") && !"skip".equals(options.get("invalid_clips")) &&
            SELECTORS.stream().allMatch(k->Objects.equals(plan.selection.get(k),options.get(k)))) return plan;
        return new AnimationPlan(scene.clips.keySet(),options,false);
    }

    static boolean selective(Map<String,Object> options) {
        return options.containsKey("import_clips") || "selected".equals(options.get("animation_import"));
    }
    static boolean staticOnly(Map<String,Object> options) {
        return !RuntimeAnimation.enabled(options) && "static".equals(options.get("animation")) && !options.containsKey("animations") &&
            !options.containsKey("blend") && !options.containsKey("layers") && !options.containsKey("visibility");
    }
    // Full import includes every page in a shared scene. Selection and reports see just one page.
    AnimationPlan(Set<String> names,Map<String,Object> options,boolean fullImport) {
        this.names=names;
        selection=new HashMap<>();
        for(String key:SELECTORS) if(options.containsKey(key)) selection.put(key,options.get(key));
        var runtime=RuntimeAnimation.enabled(options)?RuntimeControllerSpec.referencePaths(sub(options,"runtime_animation"))
            :Map.<String,String>of();
        runtime.forEach((name,path)->{
            String via=path+" -> "+name;
            require(names.contains(name) && !"static".equals(name),"Missing clip "+via);
            if(options.containsKey("import_clips"))
                require(rows(options,"import_clips").contains(name),"Excluded by import_clips: "+via);
        });
        boolean page=options.containsKey("page_clips");
        if(options.containsKey("import_clips") || page) {
            String field=page && !fullImport?"page_clips":"import_clips";
            var imported=rows(options,field);
            int limit=fullImport && options.containsKey("clip_page_size")?256:16;
            require(!imported.isEmpty() && imported.size()<=limit,"Expected 1.."+limit+" import clips");
            if(fullImport && flag(options,"page_all",false))
                require(new ArrayList<>(names).equals(imported),"Animation library changed during discovery");
            for(Object raw:imported) {
                Budget.poll();
                if(!fullImport && "skip".equals(options.get("invalid_clips")) && !names.contains(raw)) continue;
                require(raw instanceof String s && !s.isBlank() && !s.equals("static") &&
                    names.contains(s) && !actions.containsKey(s),"Invalid, missing or duplicate import clip "+raw);
                // Root layers and duration belong to the logical primary action only.
                boolean primary=actions.isEmpty() && (fullImport || !page || integer(options.get("clip_page"))==1);
                actions.put((String)raw,primary?options:Map.of());
            }
            require(!actions.isEmpty(),"No usable clips on page "+options.get("clip_page"));
        } else {
            Object choice=options.getOrDefault("animation",
                selective(options) && !runtime.isEmpty()?runtime.keySet().iterator().next():fallback());
            String first=resolve(choice,"animation",true);
            actions.put(first,options);
            for(Object raw:"all".equals(options.get("animations"))?names:rows(options,"animations")) {
                Budget.poll();
                var cfg=raw instanceof Map?obj(raw):map("animation",raw);
                String key=resolve(cfg.get("animation"),"animations",true);
                require(cfg.size()==1 || !actions.containsKey(key),"Duplicate configured clip "+key);
                actions.putIfAbsent(key,cfg);
            }
            require(actions.size()<=16,"More than 16 clips ("+actions.size()+"). Use clip_page_size or select up to 16 by name");
            if(actions.containsKey("static") && names.contains("static"))
                require("static".equals(options.get("animation")) && !options.containsKey("animations"),
                    "Source action 'static' conflicts with the reserved bind pose. Rename the action before importing it.");
        }
        runtime.forEach((name,path)->{
            String via=path+" -> "+name;
            if(!options.containsKey("import_clips") && !actions.containsKey(name)) {
                require(actions.size()<16,"More than 16 actions via "+via+". Use clip_page_size");
                actions.put(name,Map.of());
            }
            if(actions.containsKey(name)) references.putIfAbsent(name,via);
        });
        for(String name:actions.keySet()) if(!name.equals("static")) references.putIfAbsent(name,"animation -> "+name);
        actions.replaceAll(this::dependencies);
        sub(options,"visibility").forEach((raw,settings)->{
            String name=resolve(raw,"visibility",false);
            require(!visibility.containsKey(name),"Duplicate visibility clip "+name);
            visibility.put(name,settings);
            references.putIfAbsent(name,"visibility -> "+name);
        });
    }
    private String fallback() {
        return names.stream().filter(n->n.equalsIgnoreCase("idle")).findFirst()
            .orElseGet(()->names.stream().filter(n->n.toLowerCase(Locale.ROOT).endsWith(".idle"))
                .findFirst().orElse(names.stream().findFirst().orElse("static")));
    }
    private String resolve(Object raw,String context,boolean allowStatic) {
        for(Object candidate:raw instanceof List?list(raw):Collections.singletonList(raw)) {
            Budget.poll();
            require(candidate instanceof String s && !s.isBlank(),"Invalid clip "+candidate+" in "+context);
            String name=(String)candidate;
            if("static".equals(name)) {
                require(allowStatic,"Reserved bind pose in "+context);
                return name;
            }
            if(names.contains(name)) return name;
            var matches=names.stream().filter(n->n.substring(n.lastIndexOf('.')+1).equalsIgnoreCase(name)).limit(2).toList();
            require(matches.size()<2,"Ambiguous clip "+name+" in "+context+": "+matches);
            if(!matches.isEmpty()) return matches.getFirst();
        }
        throw new IllegalArgumentException("Missing clip "+raw+" in "+context);
    }
    private Map<String,Object> dependencies(String action,Map<String,Object> cfg) {
        require(rows(cfg,"layers").size()<=32 && rows(cfg,"blend").size()<=32,"Too many animation layers");
        // A layer references the raw source track, never another composed action.
        if(!cfg.containsKey("layers") && !cfg.containsKey("blend")) return cfg;
        var result=new LinkedHashMap<>(cfg);
        for(String field:List.of("layers","blend")) {
            var resolved=new ArrayList<Object>();
            for(Object raw:rows(cfg,field)) {
                boolean blend=field.equals("blend");
                String via=action+" -> "+field+"["+resolved.size()+"]";
                String key=resolve(blend?obj(raw).get("animation"):raw,via,false);
                require(blend || !key.equals(action),"Duplicate layer "+key);
                references.putIfAbsent(key,via+" -> "+key);
                if(blend) {
                    var layer=new LinkedHashMap<>(obj(raw));
                    layer.put("animation",key);
                    resolved.add(layer);
                } else resolved.add(key);
            }
            result.put(field,resolved);
        }
        return result;
    }
    List<String> dependencies(String action) {
        var cfg=actions.getOrDefault(action,Map.of());
        var result=new LinkedHashSet<String>();
        for(Object item:rows(cfg,"layers")) result.add(item.toString());
        for(Object item:rows(cfg,"blend")) result.add(str(obj(item),"animation",""));
        return List.copyOf(result);
    }
    List<String> dependencies() {
        return references.keySet().stream().filter(n->!actions.containsKey(n)).toList();
    }
}

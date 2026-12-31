package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** Read-only source inspection. Individual errors never turn into usable production clips. */
final class AnimationDiagnostics {
    private AnimationDiagnostics() {}

    static Map<String,Object> scan(Scene scene,Map<String,Object> library,Map<String,Object> settings,
                                   boolean gecko,boolean mirror,Set<String> excluded,Set<String> parts) {
        var issues=new ArrayList<String>();
        try {
            scene.importPlan=new AnimationPlan(library.keySet(),settings,true);
        } catch(IllegalArgumentException failure) {
            issues.add(failure.getMessage());
        }
        var plan=scene.importPlan;
        var selected=plan==null?List.<String>of():List.copyOf(plan.actions.keySet());
        var dependencies=plan==null?List.<String>of():plan.dependencies();
        var skipped=new ArrayList<String>();
        var failed=new ArrayList<String>();
        var actions=new ArrayList<Map<String,Object>>();
        var bindings=new Animation.Bindings(scene);
        var strict=new LinkedHashMap<>(settings);
        for(String key:List.of("missing_bones","invalid_tracks","invalid_clips")) strict.put(key,"error");
        var visibility=plan==null?sub(settings,"visibility"):plan.visibility;
        String backend=str(settings,"backend","ray");
        boolean selective=AnimationPlan.selective(settings);
        for(var entry:library.entrySet()) {
            Budget.poll();
            String name=entry.getKey();
            String reason=plan==null?"selection_error":selective && !plan.references.containsKey(name)
                ?"unreferenced":!gecko && AnimationPlan.staticOnly(settings)?"static_pose":"";
            if(!reason.isEmpty()) skipped.add(name);
            var row=map("clip",name,"source",scene.clipSources.get(name),
                "selected",selected.contains(name),"dependency",dependencies.contains(name),
                "references",plan==null?List.of():plan.dependencies(name),
                "via",plan==null?null:plan.references.get(name),"skip_reason",reason,
                "backend_compiled",false);
            var conflicts=new ArrayList<String>();
            var raw=obj(entry.getValue());
            try {
                // skip_reason describes the production import. Diagnostics always attempt every
                // action, even if selection failed before binding (e.g. an unpaged library).
                if(gecko) Animation.geckoClips(scene,Map.of(name,raw),strict,bindings);
                else if(!scene.clips.containsKey(name))
                    Animation.blockbenchClip(scene,raw,strict,mirror,excluded,parts,bindings);
                if(visibility.containsKey(name))
                    Animation.visibilityClip(scene,bindings,name,visibility.get(name));
                var clip=scene.clips.get(name);
                var molang=new TreeMap<String,String>();
                clip.molangInputs().forEach((key,value)->molang.put(key,value.name()));
                row.putAll(map("parse_ok",true,"tracks",clip.trackCount(),"length",clip.length,
                    "loop_mode",clip.mode,"molang",molang,"missing_bones",List.of(),"issues",List.of()));
                if("native".equals(backend) || settings.containsKey("native_variant")) {
                    if(!flag(settings,"native_motion",false) && !"motion".equals(settings.get("native_variant")))
                        conflicts.add("Native static requires the bind pose");
                    else if(!RuntimeAnimation.enabled(settings) && clip.jumps().length!=0) conflicts.add("Native motion cannot interpolate jumps");
                    if(!scene.initiallyHidden.isEmpty()) conflicts.add("Native cannot toggle initially hidden bones");
                    if(!scene.triangles.isEmpty()) conflicts.add("Native cannot represent triangles");
                }
                if("mesh".equals(backend) && clip.length>0) conflicts.add("Mesh requires static animation");
            } catch(IllegalArgumentException failure) {
                failed.add(name);
                row.putAll(map("parse_ok",false,"issues",List.of(failure.getMessage()),
                    "missing_bones",missing(raw,gecko,bindings,excluded,parts)));
            } finally {
                // The source and skeleton are read once, at most one clip is retained here.
                scene.clips.clear();
                scene.bindings.clear();
            }
            row.put("backend_conflicts",conflicts);
            actions.add(row);
        }
        for(var row:actions) {
            var broken=rows(row,"references").stream().filter(failed::contains).toList();
            row.put("failed_dependencies",broken);
            row.put("selectable",Boolean.TRUE.equals(row.get("parse_ok")) && broken.isEmpty()
                && !"static".equals(row.get("clip")) && rows(row,"backend_conflicts").isEmpty());
        }
        return map("stage","source_binding","backend_compiled",false,"backend",backend,
            "discovered",List.copyOf(library.keySet()),"discovered_count",library.size(),
            "selected",selected,"selected_count",selected.size(),"dependencies",dependencies,
            "dependency_count",dependencies.size(),"skipped",skipped,"skipped_count",skipped.size(),
            "failed",failed,"failed_count",failed.size(),"parsed_count",actions.size(),
            "packed_slots",0,"selection_issues",issues,"actions",actions,"warnings",List.copyOf(scene.warnings));
    }

    // Also list unresolved labels beyond the first fatal binding in this action.
    private static List<String> missing(Map<String,Object> raw,boolean gecko,Animation.Bindings bindings,
                                        Set<String> excluded,Set<String> parts) {
        var missing=new LinkedHashSet<String>();
        if(!(raw.get(gecko?"bones":"animators") instanceof Map<?,?> tracks)) return List.of();
        tracks.forEach((key,value)->{
            Budget.poll();
            String label=key.toString();
            try {
                if(gecko) bindings.resolve(label);
                else if(!label.equals("effects") && !excluded.contains(label) && !parts.contains(label)
                        && !bindings.ids.containsKey(label) && value instanceof Map) {
                    label=str(obj(value),"name",label);
                    bindings.named(label);
                }
            } catch(IllegalArgumentException invalid) {
                missing.add(label);
            }
        });
        return List.copyOf(missing);
    }
}

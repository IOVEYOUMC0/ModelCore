package lab.modelcore.pack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import lab.modelcore.compiler.*;
import static lab.modelcore.compiler.Data.*;

/** Source-only report. Does not publish roles, modify models or assume a deployed transport. */
public final class RolePreflight {
    private RolePreflight() {}

    public static Map<String,Object> scan(Path project,PackBuilder.Options options,TemplateConfig templates)
            throws IOException {
        var models=PackBuilder.scan(project,options);
        var budget=new Budget(options.timeout(),options.memoryBudget());
        var results=new ArrayList<Object>();
        var groups=new TreeMap<String,List<String>>();
        int ready=0;
        try(var scope=budget.enter()) {
            for(var batch:PackBuilder.batches(models)) {
                var model=models.get(batch.getFirst());
                budget.check();
                var result=map("id",model.tag(),"file",model.file());
                results.add(result);
                var issues=new TreeSet<String>();
                try(var inputs=new Inputs(project,budget)) {
                    var source=new ModelReader(inputs,inputs.local(inputs.root,model.file()),model.options());
                    var scene=source.load();
                    result.put("geometry",map("bones",scene.bones.size(),"boxes",scene.boxes.size(),
                        "triangles",scene.triangles.size(),"warnings",List.copyOf(scene.warnings)));
                    var nodes=new ArrayList<RoleMappings.Node>();
                    var keys=ModelPose.nodes(scene);
                    for(var n:scene.bones) nodes.add(new RoleMappings.Node(keys.get(nodes.size()),n.id(),n.name(),n.parent()));
                    for(var n:scene.locators) nodes.add(new RoleMappings.Node(keys.get(nodes.size()),n.name(),n.name(),n.bone()));
                    var clips=new ArrayList<RoleMappings.Clip>();
                    var markers=sub(sub(model.options(),"runtime_animation"),"markers");
                    for(var clip:scene.clips.values()) {
                        var times=new HashMap<String,Double>();
                        for(var e:clip.runtimeEvents()) if(e.kind().equals("marker")) times.merge(e.id(),e.seconds(),Math::min);
                        for(var raw:rows(markers,clip.name)) {
                            var event=obj(raw);
                            double time=get(event,"time",-1);
                            if(str(event,"kind","marker").equals("marker") && time>=0 && time<=clip.length)
                                times.merge(str(event,"id",""),time,Math::min);
                        }
                        clips.add(new RoleMappings.Clip(clip.name,clips.size(),clip.length,times));
                    }
                    var stats=scene.importReport();
                    result.put("animation",map("clips",scene.clips.keySet().stream().toList(),"tracks",stats.get("tracks"),
                        "unbound",stats.get("unbound"),"imported",stats.get("imported_clips")));
                    var cfg=templates.role(model.tag(),model.file());
                    // Display suggestions only. Never infer a role, overwrite a file or resolve an ambiguity.
                    result.put("suggestions",nodes.stream().filter(n->n.key().startsWith("locator") ||
                        n.name().toLowerCase(Locale.ROOT).matches(".*(hand|grip|item|head|back|lid|socket|mount).*"))
                        .map(RoleMappings.Node::key).distinct().limit(32).toList());
                    if(cfg.isEmpty()) {
                        result.put("behavior",map("ready",false,"issues",List.of("unmapped")));
                        issues.add("unmapped");
                    } else {
                        var checked=RoleMappings.resolve(cfg,nodes,clips);
                        result.put("behavior",checked.report());
                        if(checked.ready()) ready++;
                        for(String issue:checked.issues()) issues.add(issue.split(" candidates=",2)[0]);
                        if(checked.ready()) issues.add("ready");
                    }
                } catch(IllegalArgumentException | IOException failure) {
                    result.put("error",String.valueOf(failure.getMessage()));
                    result.putIfAbsent("geometry","not verified");
                    result.putIfAbsent("animation","not verified");
                    result.put("behavior",map("ready",false,"issues",List.of("check failed")));
                    issues.add("check failed");
                }
                for(String issue:issues) groups.computeIfAbsent(issue,k->new ArrayList<>()).add(model.tag());
            }
        }
        return map("scope","source","total",results.size(),"ready",ready,"review",results.size()-ready,
            "groups",groups,"models",results);
    }
}

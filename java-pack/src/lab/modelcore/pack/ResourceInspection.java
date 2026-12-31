package lab.modelcore.pack;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import lab.modelcore.compiler.*;
import static lab.modelcore.compiler.Data.*;

/** The same source batches, path rules, animation binder and culling pass as the pack compiler. */
public final class ResourceInspection {
    private ResourceInspection() {}
    private final Map<String,Set<String>> forward=new TreeMap<>(),reverse=new TreeMap<>();
    private final List<Object> models=new ArrayList<>(),diagnostics=new ArrayList<>();
    /** Validate an existing build product without accessing project sources or rebuilding on a miss. */
    public static Map<String,Object> cached(PackBuilder.Options options,String key) throws IOException {
        require(key!=null && key.matches("[a-f0-9]{64}"),"Use --key with a product cacheKey from inspect");
        var cache=options.cache();
        require(cache!=null && Files.isDirectory(cache.resolve("modelcore-v5"),LinkOption.NOFOLLOW_LINKS),
            "Missing cache. Use --cache DIR");
        var budget=new Budget(options.timeout(),options.memoryBudget());
        try(var scope=budget.enter()) {
            var value=new ModelCache(cache,budget).read(key,options.target());
            require(value!=null,"Missing, incompatible or corrupt cached product");
            var report=value.product().report();
            // The pack publisher adds id later for ordinary products. The raw sprite already has that ID.
            String sprite=str(sub(value.product().model(),"textures"),"d","");
            String id=str(report,"id",sprite.startsWith("modelcore:item/")?sprite.substring("modelcore:item/".length()):"");
            return map("schema",1,"ok",true,"cacheKey",key,"target",options.target().client(),
                "id",id,"backend",report.get("backend"),"sprites",value.sprites().size(),
                "frames",value.frames().size(),"versions",ModelCache.versions(options.target(),report));
        }
    }
    private int links;
    private void edge(String output,String dependency) {
        require(++links<=131072,"Resource graph size limit");
        forward.computeIfAbsent(output,k->new TreeSet<>()).add(dependency);
        reverse.computeIfAbsent(dependency,k->new TreeSet<>()).add(output);
    }
    private static Map<String,Object> edges(Map<String,Set<String>> graph) {
        var result=new LinkedHashMap<String,Object>();
        graph.forEach((k,v)->result.put(k,List.copyOf(v)));
        return result;
    }
    public static Map<String,Object> inspect(Path project,PackBuilder.Options options,String selected,boolean optimize)
            throws IOException {
        var graph=new ResourceInspection();
        var budget=new Budget(options.timeout(),options.memoryBudget());
        try(var scope=budget.enter()) {
            var root=project.toRealPath();
            var resources=ResourceVariants.load(root);
            resources.links().forEach((key,parents)->{
                graph.edge(key,"file:"+ResourceVariants.FILE);
                for(String ref:parents) graph.edge(key,ref);
            });
            var entries=PackBuilder.catalog(root,options.profile());
            for(var indices:PackBuilder.batches(entries)) {
                var model=entries.get(indices.getFirst());
                String key=Objects.requireNonNullElse(resources.key(model.tag()),"model:"+model.tag());
                if(selected!=null && !selected.isBlank() && !selected.equals(key)
                    && indices.stream().noneMatch(i->entries.get(i).tag().equals(selected))) continue;
                try(var input=new Inputs(root,budget)) {
                    var reader=new ModelReader(input,input.local(root,model.file()),model.options());
                    var scene=reader.load();
                    var stats=scene.importReport();
                    var row=map("key",key,"id",model.tag(),"file",model.file(),"cubes",scene.boxes.size(),
                        "triangles",scene.triangles.size(),"bones",scene.bones.size(),"tracks",stats.get("tracks"),
                        "clips",List.copyOf(scene.clips.keySet()),"textureBytesRGBA",scene.textures.stream()
                            .mapToLong(t->4L*t.pixels().getWidth()*t.pixels().getHeight()).sum(),
                        "warnings",List.copyOf(scene.warnings),"inputs",Map.copyOf(input.dependencies));
                    graph.models.add(row);
                    var products=new ArrayList<Object>();
                    row.put("products",products);
                    for(int index:indices) {
                        var entry=entries.get(index);
                        String backend=str(entry.options(),"backend","ray");
                        var artifact="product:"+entry.tag();
                        graph.edge("pack:"+options.target().client(),artifact);
                        graph.edge(artifact,key);
                        var hash=ModelCache.key(input,entry.options(),options.raySteps(),options.target());
                        var record=map("id",entry.tag(),"backend",backend,
                            "cacheKey",scene.warnings.isEmpty()?hash:ModelCache.reportKey(hash));
                        products.add(record);
                    }
                    for(var file:input.dependencies.keySet()) {
                        var kind=file.endsWith(".png") || file.endsWith(".mcmeta")?"material":
                            file.endsWith(".animation.json") || file.endsWith(".animations.json")?"curves":
                            file.endsWith(".bbmodel") || file.endsWith(".geo.json")?"geometry":"source";
                        var part=kind+":"+file;
                        graph.edge(key,part);
                        graph.edge(part,"file:"+file);
                        if(kind.equals("geometry")) graph.edge("skeleton:"+file,"file:"+file);
                        if(kind.equals("geometry")) graph.edge(part,"skeleton:"+file);
                    }
                    if(resources.key(model.tag())==null) {
                        String f=model.file();
                        if(f.startsWith("blueprints/") || f.startsWith("models/")) {
                            var side=f.substring(0,f.length()-(f.endsWith(".geo.json")?9:8))+".ui.json";
                            graph.edge(key,"file:"+side);
                        }
                        if(Files.isRegularFile(root.resolve("pack/gallery.json"))) graph.edge(key,"file:pack/gallery.json");
                    }
                    if(optimize) {
                        var nativeEntry=indices.stream().map(entries::get)
                            .filter(m->"native".equals(m.options().get("backend"))).findFirst();
                        if(nativeEntry.isEmpty()) row.put("cull",map("enabled",false,"reason","backend_preserves_intersections"));
                        else {
                            var entry=nativeEntry.get();
                            var cfg=new LinkedHashMap<>(entry.options());
                            cfg.put("cull",true);
                            var product=NativeModel.compile(entry.tag(),scene,cfg,budget,options.target().sharedAtlas());
                            row.put("cull",product.report().get("cull"));
                        }
                    }
                } catch(IllegalArgumentException | IOException invalid) {
                    graph.diagnostics.add(map("level","error","key",key,"file",model.file(),
                        "reason",invalid.getMessage(),"suggestion","Check local file references, required_bones and action paths"));
                }
            }
            require(!graph.models.isEmpty() || !graph.diagnostics.isEmpty(),"Unknown model ID "+selected);
        }
        return map("schema",1,"ok",graph.diagnostics.isEmpty(),"target",options.target().client(),
            "models",graph.models,"diagnostics",graph.diagnostics,
            "dependencies",edges(graph.forward),"dependents",edges(graph.reverse));
    }
}

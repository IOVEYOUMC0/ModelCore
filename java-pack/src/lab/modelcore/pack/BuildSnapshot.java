package lab.modelcore.pack;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.Inputs;
import lab.modelcore.composer.Json;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Single-flight, in-memory journal. Holds digests only, never decoded images, IR or pack bytes. */
public final class BuildSnapshot {
    private Path root;
    private PackBuilder.Options options;
    private List<String> models;
    private final Map<String,String> files=new HashMap<>();
    private final Map<Path,String> wardrobe=new LinkedHashMap<>();
    private Map<String,String> templateAssets=Map.of();
    private Map<String,Object> outputs;
    private String receipt;
    private boolean reusable=true;

    private static List<String> signature(List<PackBuilder.Model> entries) {
        // Keep array and option insertion order, including layer and Molang binding order.
        return entries.stream().map(m->Inputs.hash(Json.write(m.options()).getBytes(UTF_8))).toList();
    }

    void begin(Path root,PackBuilder.Options options,List<PackBuilder.Model> entries) {
        if(this.root!=null) throw new IllegalStateException("Use a new snapshot for each build");
        this.root=root;
        this.options=options;
        this.models=signature(entries);
    }

    synchronized void record(Inputs inputs) {
        for(var dep:inputs.dependencies.entrySet()) {
            Budget.poll();
            // The retention limit must never disable consistency checks during this build.
            String previous=files.putIfAbsent(dep.getKey(),dep.getValue());
            if(previous!=null && !previous.equals(dep.getValue()))
                throw new IllegalArgumentException("Input changed between models: "+dep.getKey());
            if(files.size()>8192 || dep.getKey().length()>1024) reusable=false;
        }
    }

    void manifest(Path path,String text) {
        wardrobe.put(path,Inputs.hash(text.getBytes(UTF_8)));
    }

    synchronized void templateAssets(Map<String,String> assets) {
        templateAssets=Map.copyOf(assets);
    }

    void finish(Map<String,Object> outputs,String receipt) {
        if(!reusable) {
            files.clear();
            wardrobe.clear();
            templateAssets=Map.of();
            models=null;
            return;
        }
        this.outputs=Map.copyOf(outputs);
        this.receipt=receipt;
    }

    /**
     * Reuse only a previously validated deployment. Re-discover additions and removals, re-hash
     * every dependency (including previously absent sidecars) and all five files on disk.
     */
    public boolean matches(Path project,Path published,PackBuilder.Options requested,String activeReceipt,
                           boolean requireBlueprint) throws IOException {
        if(!reusable || receipt==null || !receipt.equals(activeReceipt) || !requested.equals(options)
            || !project.toAbsolutePath().normalize().equals(root) || !Files.isDirectory(published,NOFOLLOW_LINKS)) return false;
        var budget=new Budget(requested.timeout(),requested.memoryBudget());
        try(var scope=budget.enter();var inputs=new Inputs(root,budget)) {
            // Page discovery parses animation files. Check recorded digests first so even
            // malformed replacements invalidate the snapshot without parsing untrusted changes.
            for(var entry:files.entrySet()) {
                budget.check();
                Path file=inputs.local(root,entry.getKey());
                if(entry.getValue().equals("-")) {
                    if(!Files.notExists(file,NOFOLLOW_LINKS)) return false;
                } else if(!Files.isRegularFile(file,NOFOLLOW_LINKS) || Files.size(file)>32L<<20
                    || !entry.getValue().equals(PackBuilder.digest(file,"SHA-256"))) return false;
            }
            var entries=PackBuilder.catalog(root,requested.profile());
            if(requireBlueprint) PackBuilder.requireBlueprint(entries);
            if(!signature(entries).equals(models)) return false;
            if(requested.profile()!=PackBuilder.Profile.NATIVE_ONLY) {
                if(!PackBuilder.manifests(root).equals(List.copyOf(wardrobe.keySet()))) return false;
                for(var entry:wardrobe.entrySet())
                    if(!entry.getValue().equals(Inputs.hash(PackBuilder.config(entry.getKey()).getBytes(UTF_8)))) return false;
            }
            var currentAssets=new java.util.TreeMap<String,String>();
            Path templateConfig=project.resolve("templates.yml");
            currentAssets.put("templates.yml",Files.isRegularFile(templateConfig,NOFOLLOW_LINKS)
                ?Inputs.hash(Files.readAllBytes(templateConfig)):"-");
            Path imageRoot=root.resolve("templates/images");
            if(Files.exists(imageRoot,NOFOLLOW_LINKS)) {
                if(Files.isSymbolicLink(imageRoot) || !Files.isDirectory(imageRoot,NOFOLLOW_LINKS)) return false;
                try(var paths=Files.walk(imageRoot)) {
                    for(Path image:paths.toList()) {
                        if(image.equals(imageRoot)) continue;
                        // Files.walk does not follow directory links, but a symlink can still
                        // otherwise disappear from the filtered regular-file stream. Treat every
                        // link and special entry as a changed input so a stale pack is never reused.
                        if(Files.isSymbolicLink(image)) return false;
                        if(Files.isDirectory(image,NOFOLLOW_LINKS)) continue;
                        if(!Files.isRegularFile(image,NOFOLLOW_LINKS)) return false;
                        String name=imageRoot.relativize(image).toString().replace('\\','/');
                        if(name.toLowerCase(java.util.Locale.ROOT).endsWith(".png"))
                            currentAssets.put("templates/images/"+name,Inputs.hash(Files.readAllBytes(image)));
                    }
                }
            }
            if(!currentAssets.equals(new java.util.TreeMap<>(templateAssets))) return false;
            try(var paths=Files.list(published)) {
                if(paths.limit(6).count()!=5) return false;
            }
            for(var name:PackBuilder.ARTIFACTS)
                if(!matchesFile(published.resolve(name),(String)outputs.get(name))) return false;
            return matchesFile(published.resolve(PackBuilder.RECEIPT),receipt);
        }
    }

    private static boolean matchesFile(Path file,String expected) throws IOException {
        return Files.isRegularFile(file,NOFOLLOW_LINKS) && expected.equals(PackBuilder.digest(file,"SHA-256"));
    }
}

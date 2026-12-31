package lab.modelcore.pack;

import lab.modelcore.compiler.*;
import lab.modelcore.composer.*;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import java.util.zip.*;
import javax.imageio.ImageIO;

import static lab.modelcore.compiler.Data.*;

/**
 * Production resource-pack pipeline. The public entry point has no Bukkit types and can be used by
 * the Paper coordinator, a build tool, or the standalone command line.
 */
public final class PackBuilder {
    /** Public product name used by the compiler and generated reports. */
    public static final String PRODUCT_NAME = "ModelCore";
    public static final String VERSION = "2.0.0-java-27";
    public static final String PACK = "ModelCore.zip";
    public static final String MODULE = "ModelCore-module.zip";
    public static final String CATALOG = "models.tsv";
    public static final String REPORT = "models-report.json";
    public static final String RECEIPT = "build.json";
    public static final List<String> ARTIFACTS = List.of(PACK, CATALOG, REPORT, MODULE);
    /** Logical model quota. Native variants and clip pages are physical projections. */
    static final int LOGICAL_MODEL_LIMIT = 512;
    /** Physical catalog safety bound, kept separate from the logical model quota. */
    static final int PHYSICAL_ENTRY_LIMIT = 4096;
    static final String PREFIX = "assets/modelcore/";
    static final List<String> INCLUDES = shaderIncludes();

    private static List<String> shaderIncludes() {
        try {
            var names = new String(resource("/modelcore/shaders/includes.txt"), StandardCharsets.UTF_8).lines().toList();
            if (names.isEmpty() || new HashSet<>(names).size() != names.size() ||
                    names.stream().anyMatch(n -> !n.matches("[a-z0-9_]+(?:/[a-z0-9_]+)*")))
                throw new IOException("Invalid or duplicate shader include");
            return names;
        } catch (IOException bad) { throw new UncheckedIOException(bad); }
    }

    static final List<String> CONTROLS = List.of("jewel", "portrait", "card", "peek",
            "yaw_left", "yaw_right", "zoom_out", "zoom_in");
    // Reject names that would produce an unsafe ZIP path, including a trailing dot before .json.
    private static final Pattern TAG = Pattern.compile("(?!.*\\.\\.)[a-z0-9_.-]{0,63}[a-z0-9_-]");

    public enum Profile { MIXED, NATIVE_ONLY }
    public record Options(int jobs, int raySteps, Duration timeout, long memoryBudget, Path cache, Profile profile,
                          PackTarget target) {
        public Options(int jobs, int raySteps, Duration timeout, long memoryBudget, Path cache, Profile profile) {
            this(jobs, raySteps, timeout, memoryBudget, cache, profile, PackTarget.MC_26_3);
        }
        public Options(int jobs, int raySteps, Duration timeout, long memoryBudget, Path cache) {
            this(jobs, raySteps, timeout, memoryBudget, cache, Profile.MIXED);
        }
        public static Options defaults() {
            return new Options(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)),
                    900, Duration.ofMinutes(10), 512L << 20, null, Profile.MIXED);
        }
        public Options {
            Objects.requireNonNull(target, "target");
            if (jobs < 1 || jobs > 16) throw new IllegalArgumentException("jobs must be in 1..16");
            if (raySteps < 900 || raySteps > 8192 || timeout == null || timeout.isZero() || timeout.isNegative()
                    || memoryBudget < (32L << 20) || profile == null) throw new IllegalArgumentException("invalid build budget");
        }
    }

    public interface Progress {
        void update(int completed, int total, String current);
        default void diagnostic(String message) {}
    }

    /** Package-private instrumentation for deterministic pool lifecycle tests. Scoped to one build. */
    interface WorkerProbe extends Progress {
        void created(Thread worker);
        void entered(Budget budget);
    }

    public record Result(List<String> models, int outfits, int bytes, int cacheHits, Duration elapsed) {}
    public record Model(String tag, String label, String file, Map<String,Object> options) {}
    record Sprite(byte[] png,byte[] meta) {
        long bytes() { return (long)png.length+(meta==null?0:meta.length); }
    }
    private record Built(Model model, Product product, Map<String,Sprite> sprites, Map<String,byte[]> frames,
                         boolean cached, Budget.Reservation retained) {}
    private record BuiltOutfit(String id,String name,String file,String code,Wardrobe.Result result,byte[] png) {}
    private record Prepared(Product product,Map<String,Sprite> sprites,Map<String,byte[]> frames,boolean cached,String key) {}

    private PackBuilder() {}

    public static Result build(Path project, Path output, Options options,
                               Progress observer) throws IOException {
        return build(project,output,options,observer,null,null,false);
    }

    /** A selected ID builds just that source and its paired variant for a disposable preview. */
    public static Result build(Path project, Path output, Options options, Progress observer,
                               BuildSnapshot snapshot,String selected,boolean requireBlueprint) throws IOException {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(options, "options");
        options.target().checkBuild(options.profile() == Profile.NATIVE_ONLY);
        long started = System.nanoTime();
        Path root = project.toAbsolutePath().normalize();
        Path target = output.toAbsolutePath().normalize();
        require(Files.isDirectory(root), "project directory is missing: " + root);
        require(!Files.isSymbolicLink(target), "output must not be a symbolic link");
        Files.createDirectories(target);
        try (var existing = Files.list(target)) {
            require(existing.findAny().isEmpty(), "output directory must be new or empty: " + target);
        }
        var cancelled = new Budget(options.timeout(), options.memoryBudget());
        Progress progress = observer == null ? new Progress() {
            public void update(int completed, int total, String current) {}
        } : observer;
        List<Built> built=List.of();
        var retained=new ArrayList<Budget.Reservation>();
        try (var scope=cancelled.enter()) {
            var models = catalog(root,options.profile());
            if(requireBlueprint) requireBlueprint(models);
            if(selected!=null) {
                require(snapshot==null,"A single-source preview cannot replace a full build snapshot");
                var wanted=find(models,selected);
                models=models.stream().filter(m->m==wanted || m.options().containsKey("native_variant")
                    && (m.tag()+".native").equals(wanted.tag()) || wanted.options().containsKey("native_variant")
                    && m.tag().equals(wanted.tag()+".native")).toList();
            }
            if(snapshot!=null) snapshot.begin(root,options,models);
            if (options.profile() == Profile.NATIVE_ONLY)
                require(models.stream().allMatch(m -> "native".equals(m.options().get("backend"))),
                        "native-only profile requires backend=native for every model");
            if (options.target().fixed()) models.forEach(m -> LegacyNative.validate(m.options()));
            var cache=new ModelCache(options.cache(),cancelled);
            cache.clean();
            // Preview and CLI builds also reject different versions of one shared dependency.
            var journal=snapshot==null?new BuildSnapshot():snapshot;
            built = compile(root, models, options, cancelled, progress,journal);
            cancelled.check();
            var outfits = options.profile()==Profile.NATIVE_ONLY || selected!=null
                    ? List.<BuiltOutfit>of() : outfits(root,cancelled,cache,retained,progress,journal);
            if (options.profile()==Profile.NATIVE_ONLY)
                require(built.stream().allMatch(item -> "native".equals(str(item.product().report(),"backend",""))),
                        "native-only profile requires backend=native for every model");
            try(var zipMemory=cancelled.reserve((12L<<20)+built.size()*16384L)) {
                archives(root,target,built,outfits,options,cache,progress,journal);
            }
            var catalog = new StringBuilder();
            var report = new ArrayList<Object>();
            for (var item : built) {
                cancelled.check();
                catalog.append(item.model().tag()).append('\t').append(item.model().label()).append('\t')
                        .append("modelcore:item/").append(item.model().tag()).append('\t')
                        .append(String.join(",", clipNames(item.product()))).append('\t')
                        .append(String.format(Locale.ROOT, "%.3f", height(item.product()))).append('\t')
                        .append(String.join(",", clipSeconds(item.product()))).append('\t')
                        .append(String.join(",", clipModes(item.product()))).append('\n');
                var row = new LinkedHashMap<String,Object>(item.product().report());
                if(row.containsKey("clip_library"))
                    row.put("clip_bank",ClipBank.descriptor(item.model().options(),selected!=null));
                row.put("id", item.model().tag());
                row.put("name", item.model().label());
                row.put("file", item.model().file());
                row.put("sprite", "modelcore:item/" + item.model().tag());
                row.put("tile_version", 5);
                report.add(row);
            }
            for (var outfit : outfits) {
                catalog.append("#outfit\t").append(outfit.id()).append('\t').append(outfit.name())
                        .append('\t').append(outfit.code()).append('\n');
                var row = new LinkedHashMap<String,Object>(outfit.result().report());
                row.put("kind","outfit"); row.put("id",outfit.id()); row.put("name",outfit.name());
                row.put("code","U+"+outfit.code()); row.put("file",outfit.file());
                report.add(row);
            }
            cancelled.check();
            write(target.resolve(CATALOG), catalog.toString().getBytes(StandardCharsets.UTF_8));
            write(target.resolve(REPORT), json(report).getBytes(StandardCharsets.UTF_8));
            var receipt = receipt(target,options.target());
            write(target.resolve(RECEIPT), Json.write(receipt).getBytes(StandardCharsets.UTF_8));
            try(var verification=cancelled.reserve((1L<<20)+Files.size(target.resolve(REPORT))*10)) {
                verify(target,options.target());
            }
            cancelled.check();
            int bytes = Math.toIntExact(Files.size(target.resolve(PACK)));
            if(snapshot!=null) snapshot.finish(receipt,digest(target.resolve(RECEIPT),"SHA-256"));
            return new Result(built.stream().map(i -> i.model().tag()).toList(), outfits.size(), bytes,
                    (int) built.stream().filter(Built::cached).count(),
                    Duration.ofNanos(System.nanoTime() - started));
        } catch (IOException | RuntimeException error) {
            // The caller owns the staging parent, so only files created under our own output are removed.
            try (var files = Files.list(target)) {
                for (Path file : files.toList()) if ((ARTIFACTS.contains(file.getFileName().toString()) ||
                        RECEIPT.equals(file.getFileName().toString())) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    Files.deleteIfExists(file);
            } catch (IOException ignored) {}
            throw error;
        } finally {
            for(var item:built) item.retained().close();
            retained.forEach(Budget.Reservation::close);
        }
    }

    /** Vanilla-only items, including rigid parts. Motion tracks stay in the server report. */
    public static Result buildNativeOnly(Path project, Path output, Options options,
                                         Progress observer) throws IOException {
        Path root = project.toAbsolutePath().normalize();
        Path file = output.toAbsolutePath().normalize();
        require(Files.isDirectory(root) && !Files.isSymbolicLink(file), "invalid native output");
        require(Files.notExists(file), "native output already exists: " + file);
        Files.createDirectories(file.getParent());
        long started = System.nanoTime();
        var budget = new Budget(options.timeout(), options.memoryBudget());
        try (var scope=budget.enter()) {
            var selected = catalog(root,options.profile()).stream().filter(m -> "native".equals(str(m.options(), "backend", "ray")))
                    .toList();
            require(!selected.isEmpty(), "no model selects backend=native");
            if (options.target().fixed()) selected.forEach(m -> LegacyNative.validate(m.options()));
            int completed=0;
            long retained=0;
            var shared=new HashMap<String,String>();
            try(var zipMemory=budget.reserve((256L<<10)+selected.size()*16384L);
                var archive=new StagedZip(file)) {
                for (var indices:batches(selected)) {
                    var first=selected.get(indices.getFirst());
                    var cost=new ClipBank.Cost();
                    budget.check();
                    try(var inputs = new Inputs(root, budget)) {
                        var scene = new ModelReader(inputs, inputs.local(root, first.file()), first.options()).load();
                        var warnings=List.copyOf(scene.warnings);
                        try(var bank=new NativeBank(scene,budget)) {
                            for(int index:indices) {
                                budget.check();
                                var model=selected.get(index);
                                scene.warnings.clear();
                                scene.warnings.addAll(warnings);
                                try(var hold=budget.reserve(nativeBytes(scene)); var encoded=new EncodedSprites(budget)) {
                                    var product=bank.compile(model.tag(),model.options(),options.target().sharedAtlas());
                                    if(model.options().containsKey("clip_library"))
                                        cost.count(model.tag(),product.report());
                                    var sprites=encoded.encodeAll(product);
                                    var files=new TreeMap<String,byte[]>();
                                    product=publishSprites(product,sprites,shared,files);
                                    writeItem(model.tag(),product,options.target(),files);
                                    files.putAll(encoded.frames(model,product));
                                    if(observer!=null) for(var warning:scene.warnings)
                                        observer.diagnostic(model.tag()+": "+warning);
                                    for(var entry:files.entrySet()) {
                                        retained=Math.addExact(retained,entry.getValue().length);
                                        budget.check(Math.addExact(Math.multiplyExact(retained,2),selected.size()*16384L));
                                        archive.put(entry.getKey(),entry.getValue());
                                    }
                                }
                                completed++;
                                if (observer != null) observer.update(completed, selected.size(), model.tag());
                            }
                        }
                    }
                }
                archive.put("pack.mcmeta", options.target().nativeMetadata());
                budget.check();
                archive.finish();
            }
            return new Result(selected.stream().map(Model::tag).toList(), 0, Math.toIntExact(Files.size(file)), 0,
                    Duration.ofNanos(System.nanoTime() - started));
        }
    }

    private static long nativeBytes(Scene scene) {
        return (1L<<20)+scene.boxes.size()*8192L;
    }

    static String config(Path path) throws IOException {
        Budget.poll();
        require(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) && Files.size(path)<=2L<<20,"Invalid config "+path);
        return Files.readString(path);
    }

    /** Enumerate IDs without decoding images or creating a cache. Paged libraries read their action names. */
    public static List<Model> scan(Path project, Options options) throws IOException {
        var budget=new Budget(options.timeout(),options.memoryBudget());
        try(var scope=budget.enter()) {
            return catalog(project.toRealPath(),options.profile());
        }
    }

    public static List<String> nodes(Path project, Options options, String id) throws IOException {
        return query(project,options,id,(source,model)->ModelPose.nodes(source.load()));
    }

    public static List<String> clips(Path project, Options options, String id) throws IOException {
        return query(project,options,id,(source,model)->source.sourceClips());
    }

    public static ModelPose.Sample pose(Path project, Options options, String id, String clip, String node,
                                        double seconds) throws IOException {
        return query(project,options,id,(source,model)->ModelPose.sample(source.load(),model.options(),clip,node,seconds));
    }

    /** Prepare only the ancestry needed by the caller. Never bind edited sources to an older deployment. */
    public static ModelPose.Prepared prepareBones(Path project,Options options,String id,String expectedKey,
                                                  List<String> nodes) throws IOException {
        var budget=new Budget(options.timeout(),options.memoryBudget());
        try(var scope=budget.enter();var inputs=new Inputs(project,budget)) {
            var entries=catalog(inputs.root,options.profile());
            var model=find(entries,id);
            // A dual build parses the primary only, including texture and attachment options.
            var primary=entries.stream().filter(m->m.options().containsKey("native_variant")
                && (m.tag()+".native").equals(model.tag())).findFirst().orElse(model);
            var scene=new ModelReader(inputs,inputs.local(inputs.root,primary.file()),primary.options()).load();
            String key=ModelCache.key(inputs,model.options(),options.raySteps(),options.target());
            require(key.equals(expectedKey),"Model sources or compiler settings changed. Import again before sampling "+id);
            return ModelPose.prepare(scene,model.options(),nodes);
        }
    }

    private interface SourceQuery<T> { T read(ModelReader source,Model model) throws IOException; }
    private static <T> T query(Path project,Options options,String id, SourceQuery<T> action) throws IOException {
        var budget=new Budget(options.timeout(),options.memoryBudget());
        try(var scope=budget.enter();var inputs=new Inputs(project,budget)) {
            var model=find(catalog(inputs.root,options.profile()),id);
            var source=new ModelReader(inputs,inputs.local(inputs.root,model.file()),model.options());
            return action.read(source,model);
        }
    }

    private static Model find(List<Model> models,String id) {
        return models.stream().filter(m->m.tag().equalsIgnoreCase(id)).findFirst()
            .orElseThrow(()->new IllegalArgumentException("Unknown model ID "+id));
    }

    static List<Model> catalog(Path root) throws IOException {
        return catalog(root,Profile.MIXED);
    }

    static void requireBlueprint(List<Model> models) {
        require(models.stream().anyMatch(m->m.file().startsWith("blueprints/")),
            "No blueprint sources found. Add .bbmodel or .geo.json under blueprints/");
    }

    static List<Model> catalog(Path root,Profile profile) throws IOException {
        Path gallery = root.resolve("pack/gallery.json");
        var rows = new ArrayList<Object>();
        if (Files.isRegularFile(gallery)) rows.addAll(list(Json.parse(config(gallery),Budget::poll,100000)));
        require(rows.size()<=LOGICAL_MODEL_LIMIT,"Too many logical gallery entries (max "+LOGICAL_MODEL_LIMIT+")");
        var names = new HashSet<String>();
        var models = new ArrayList<Model>();
        Path folder = root.resolve("models");
        if (Files.isDirectory(folder)) {
            try (var files = Files.list(folder)) {
                for (Path file : files.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".bbmodel")
                                || p.getFileName().toString().endsWith(".geo.json"))
                        .limit(513).sorted(Comparator.comparing((Path p) -> p.getFileName().toString().toLowerCase(Locale.ROOT))
                                .thenComparing(p -> p.getFileName().toString())).toList()) {
                    require(rows.size()<LOGICAL_MODEL_LIMIT,"Too many logical models");
                    String filename = file.getFileName().toString();
                    String stem = filename.endsWith(".geo.json") ? filename.substring(0, filename.length() - 9)
                            : filename.substring(0, filename.length() - 8);
                    String tag = stem.matches("[A-Za-z0-9_.-]+") ? stem.toLowerCase(Locale.ROOT)
                            : "bb_" + Inputs.hash(stem.getBytes(StandardCharsets.UTF_8)).substring(0, 10);
                    Path sidecar = file.resolveSibling(stem + ".ui.json");
                    var row = new LinkedHashMap<String,Object>();
                    row.put("id", tag); row.put("name", stem);
                    if (Files.isRegularFile(sidecar)) row.putAll(obj(Json.parse(config(sidecar),Budget::poll,100000)));
                    row.put("file", "models/" + filename);
                    rows.add(row);
                }
            }
        }
        Blueprints.append(root,rows,profile);
        ResourceVariants.load(root).append(rows,profile);
        require(!rows.isEmpty() && rows.size()<=LOGICAL_MODEL_LIMIT,
            "Expected 1.."+LOGICAL_MODEL_LIMIT+" logical models in blueprints/, models/ or pack/gallery.json");
        for (Object raw : rows) {
            Budget.poll();
            var config=obj(raw);
            require(Collections.disjoint(config.keySet(),Set.of("page_all","page_clips","clip_page","clip_library")),
                "Reserved clip library configuration");
            for(var row:pages(root,config)) {
            var allowed=Set.of("id","name","file","texture","geometry","geometry_mode","sample_budget","clip_page_size","clip_page","clip_library","page_clips","page_all","animation_file","animation_files","clip_conflict",
                "required_bones","bone_aliases","retain_hidden","initially_hidden","missing_bones","invalid_tracks","invalid_clips","attach","molang","seed",
                "animation","layers","blend","animations","import_clips","animation_import","duration","loop_mode","raw_keyframes","visibility",
                "pitch","yaw","spin","fov","accent","background","opacity","border","pedestal","scale","offset",
                "views","light","world","tolerance","window","max_size","cull","geometry_lod","backend","lighting","texture_clock","bake_texture_interpolation","menu_thumbnail","menu_thumbnail_yaw","component_selection","component_groups","menu_viewports","menu_clock","menu_orbit","visual_components",
                "material_overrides","runtime_animation","runtime_bones","runtime_locators","runtime_springs","native_motion","native_group_error","native_variant","native_frames","native_double_sided_planes","native_block_textures");
            for(String key:row.keySet()) require(allowed.contains(key),"Unsupported model option "+key);
            NativeGeometry.validate(row);
            if(RuntimeAnimation.enabled(row))
                require(flag(row,"native_motion",false) || "motion".equals(row.get("native_variant")),
                    "runtime_animation requires Native motion or native_variant=motion");
            if(row.containsKey("runtime_springs")) require(!rows(row,"runtime_bones").isEmpty(),
                "runtime_springs requires writable runtime_bones");
            if(row.containsKey("runtime_bones") || row.containsKey("runtime_locators"))
                require(flag(row,"native_motion",false) || "motion".equals(row.get("native_variant")),
                    "runtime_bones and runtime_locators require Native motion");
            if(row.containsKey("animation_import"))
                require(Set.of("strict","selected").contains(row.get("animation_import")),
                    "animation_import must be strict or selected");
            if(row.containsKey("import_clips")) {
                var selected=rows(row,"import_clips");
                require(!selected.isEmpty() && selected.size()<=(row.containsKey("clip_page_size")?256:16) && !row.containsKey("animation")
                        && !row.containsKey("animations"),"import_clips requires 1..16 names and replaces animation/animations");
                row.put("animation",selected.getFirst());
                row.put("animations","all");
            }
            boolean dual=row.containsKey("native_variant");
            if(row.containsKey("native_double_sided_planes")) {
                require(dual || "native".equals(row.get("backend")),
                    "native_double_sided_planes requires backend=native or native_variant");
                flag(row,"native_double_sided_planes",false);
            }
            require(!flag(row,"bake_texture_interpolation",false) || "ray".equals(str(row,"backend","ray")),
                "bake_texture_interpolation requires backend=ray");
            require(!row.containsKey("menu_viewports") || "ray".equals(str(row,"backend","ray")),
                "menu_viewports requires backend=ray");
            require(!flag(row,"menu_clock",false) || "ray".equals(str(row,"backend","ray")),
                "menu_clock requires backend=ray");
            if(dual) require("ray".equals(str(row,"backend","ray")) && Set.of("motion","static").contains(row.get("native_variant")),
                "native_variant requires a Ray model and motion or static");
            require(!row.containsKey("native_group_error") || flag(row,"native_motion",false) || "motion".equals(row.get("native_variant")),
                "native_group_error requires native_motion=true");
            require(!flag(row,"native_motion",false) || "native".equals(row.get("backend")),
                "native_motion requires backend=native");
            if(row.containsKey("native_frames")) {
                NativeFrames.rate(row.get("native_frames"));
                require(flag(row,"native_motion",false) || "motion".equals(row.get("native_variant")),
                    "native_frames requires native_motion=true or native_variant=motion");
            }
            String tag = str(row,"id","").toLowerCase(Locale.ROOT), label = str(row,"name","").strip();
            String file = str(row,"file","");
            require(TAG.matcher(tag).matches() && names.add(tag), "invalid or duplicate id: " + tag+" in "+file+" (set id in .ui.json)");
            require(!label.isEmpty() && label.codePointCount(0,label.length()) <= 24
                    && label.codePoints().noneMatch(Character::isISOControl), "invalid display name: " + label);
            Path model = root.resolve(file).normalize();
            require(model.startsWith(root) && Files.isRegularFile(model, LinkOption.NOFOLLOW_LINKS)
                    && (file.endsWith(".bbmodel") || file.endsWith(".geo.json") || file.equals("pack/courier.json")),
                    "unsafe or unsupported model path: " + file);
            models.add(new Model(tag,label,file,row));
            if(dual) {
                String id=tag+".native";
                require(TAG.matcher(id).matches() && names.add(id),"invalid or duplicate Native variant: "+id);
                var variant=new LinkedHashMap<>(row);
                variant.put("id",id);
                variant.put("backend","native");
                variant.remove("bake_texture_interpolation");
                variant.remove("menu_viewports");
                variant.remove("menu_clock");
                variant.remove("menu_orbit");
                variant.remove("visual_components");
                variant.put("native_motion","motion".equals(variant.remove("native_variant")));
                row.remove("runtime_springs");
                row.remove("runtime_bones");
                row.remove("runtime_locators");
                row.remove("geometry_lod");
                row.remove("native_group_error");
                row.remove("native_frames");
                row.remove("native_double_sided_planes");
                models.add(new Model(id,label,file,variant));
            }
            require(models.size()<=PHYSICAL_ENTRY_LIMIT,
                "Too many physical catalog entries (max "+PHYSICAL_ENTRY_LIMIT+") after variants and clip pages");
            }
        }
        return List.copyOf(models);
    }

    private static List<Map<String,Object>> pages(Path root,Map<String,Object> source) throws IOException {
        if(!source.containsKey("clip_page_size")) return List.of(new LinkedHashMap<>(source));
        int size=integer(source.get("clip_page_size"));
        require(size>=1 && size<=16,"clip_page_size outside 1..16");
        boolean all=!source.containsKey("import_clips");
        require(!source.containsKey("animation") && (all?"all".equals(source.getOrDefault("animations","all")):
            !source.containsKey("animations")),"Use clip_page_size with import_clips or animations=all");
        var clips=new ArrayList<Object>();
        if(all) {
            // Only explicit paging reads an animation inventory during discovery.
            var budget=Budget.discovery();
            try(var scope=budget.enter();var inputs=new Inputs(root,budget)) {
                Path file=inputs.local(inputs.root,str(source,"file",""));
                require(file.toString().endsWith(".bbmodel") || file.toString().endsWith(".geo.json"),
                    "Clip libraries require a Blockbench or Bedrock model");
                clips.addAll(new ModelReader(inputs,file,source).sourceClips());
            }
        } else clips.addAll(rows(source,"import_clips"));
        require(!clips.isEmpty() && clips.size()<=256,"Expected 1..256 unique clips for paging");
        var names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for(var clip:clips) require(clip instanceof String name && !name.isBlank() && name.equals(name.strip())
            && !name.equalsIgnoreCase("static") && names.add(name),"Invalid or ambiguous animation name "+clip+" for paging");
        var pages=new ArrayList<Map<String,Object>>();
        String base=str(source,"id","").toLowerCase(Locale.ROOT);
        for(int i=0;i<clips.size();i+=size) {
            var row=new LinkedHashMap<>(source);
            int page=pages.size()+1;
            row.remove("animations");
            row.put("id",page==1?base:base+".p"+page);
            row.put("clip_library",base);
            row.put("clip_page",page);
            row.put("page_all",all);
            row.put("import_clips",clips);
            row.put("page_clips",List.copyOf(clips.subList(i,Math.min(clips.size(),i+size))));
            pages.add(row);
        }
        require(pages.size() <= PHYSICAL_ENTRY_LIMIT,
            "Too many physical clip pages (max "+PHYSICAL_ENTRY_LIMIT+") for "+base);
        return pages;
    }

    /** Keep source ownership explicit. A literal ".native" suffix by itself is not a pairing. */
    static List<List<Integer>> batches(List<Model> models) {
        var owners=new HashMap<String,String>();
        for(var model:models) if(model.options().containsKey("native_variant"))
            owners.put(model.tag()+".native",model.tag());
        var groups=new LinkedHashMap<String,List<Integer>>();
        for(int i=0;i<models.size();i++) {
            var model=models.get(i);
            String primary=owners.getOrDefault(model.tag(),model.tag());
            String source=str(model.options(),"clip_library",primary);
            groups.computeIfAbsent(source,ignored->new ArrayList<>()).add(i);
        }
        // Decode textures and attachments with the primary options, even for a preview of page 2.
        for(var indices:groups.values()) indices.sort(Comparator
            .comparingInt((Integer i)->integer(models.get(i).options().getOrDefault("clip_page",1)))
            .thenComparing(i->owners.containsKey(models.get(i).tag())));
        return List.copyOf(groups.values());
    }

    private static List<Built> compile(Path root, List<Model> models, Options options, Budget budget,
                                       Progress progress,BuildSnapshot snapshot) throws IOException {
        var out = new Built[models.size()];
        int jobs=(int)Math.min(Math.min(options.jobs(),models.size()),Math.max(1,budget.bytes/(64L<<20)));
        var factory = Thread.ofPlatform().daemon().priority(Thread.NORM_PRIORITY-1)
                .name("ModelCore compiler-", 0).factory();
        var pool = Executors.newFixedThreadPool(jobs,task -> {
            Thread thread=factory.newThread(task);
            if(progress instanceof WorkerProbe probe) probe.created(thread);
            return thread;
        });
        boolean complete=false;
        try {
            var completedTasks=new ExecutorCompletionService<List<Integer>>(pool);
            var batches=batches(models);
            for (var indices:batches) {
                int first=indices.getFirst();
                completedTasks.submit(() -> {
                    var worker=budget.worker(jobs);
                    var model=models.get(first);
                    try(var scope=worker.enter();var input=new Inputs(root,worker)) {
                        if(progress instanceof WorkerProbe probe) probe.entered(worker);
                        worker.check();
                        var cache=new ModelCache(options.cache(),worker);
                        var reader=new ModelReader(input,input.local(root,model.file()),model.options());
                        var scene=reader.load(options.cache()==null?null:cache);
                        snapshot.record(input);
                        var warnings=indices.size()==1?null:List.copyOf(scene.warnings);
                        var cost=new ClipBank.Cost();
                        // Both encoders share the parsed scene, decoded textures and input dependency list.
                        // Only the normalized products outlive the worker.
                        try(var bank=new NativeBank(scene,worker)) {
                            for(int index:indices) {
                                if(index!=first) {
                                    scene.warnings.clear();
                                    scene.warnings.addAll(warnings);
                                }
                                var selected=models.get(index);
                                var prepared=compileModel(input,scene,selected,options,worker,cache,bank);
                                var assets=new LinkedHashMap<>(prepared.frames());
                                MenuThumbnails.add(scene,selected,prepared.product().report(),assets,worker);
                                prepared=new Prepared(prepared.product(),prepared.sprites(),assets,prepared.cached(),prepared.key());
                                if(selected.options().containsKey("clip_library"))
                                    cost.count(selected.tag(),prepared.product().report());
                                out[index]=retain(selected,prepared,budget);
                            }
                        }
                        return indices;
                    } catch(IllegalArgumentException error) {
                        throw new IllegalArgumentException(model.tag()+" ("+model.file()+"): "+error.getMessage(),error);
                    }
                });
            }
            int completed=0;
            for(int i=0;i<batches.size();i++) {
                try {
                    var finished=completedTasks.poll(budget.remaining(),TimeUnit.NANOSECONDS);
                    if(finished==null) throw new TimeoutException();
                    for(int index:finished.get()) progress.update(++completed,models.size(),models.get(index).tag());
                } catch (TimeoutException error) {
                    throw new CancellationException("Build timed out");
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new CancellationException("Build interrupted");
                } catch (ExecutionException error) {
                    Throwable cause = error.getCause();
                    if (cause instanceof IOException io) throw io;
                    if (cause instanceof RuntimeException runtime) throw runtime;
                    throw new IOException(cause);
                }
            }
            complete=true;
        } finally {
            if(!complete) budget.cancel();
            pool.shutdownNow();
            boolean interrupted=Thread.interrupted();
            while(!pool.isTerminated()) {
                try { pool.awaitTermination(1,TimeUnit.SECONDS); }
                catch(InterruptedException e) { interrupted=true; budget.cancel(); }
            }
            if(interrupted) Thread.currentThread().interrupt();
            if(!complete) for(var item:out) if(item!=null) item.retained().close();
        }
        return List.of(out);
    }

    private static Built retain(Model model,Prepared prepared,Budget budget) {
        Product product=prepared.product();
        long pixels=prepared.sprites().values().stream().mapToLong(Sprite::bytes).sum();
        var row = new LinkedHashMap<String,Object>(product.report());
        if(model.options().containsKey("native_variant")) {
            row.put("native_variant",model.tag()+".native");
            row.put("capabilities",merge(sub(row,"capabilities"),map("native_variant",true)));
        }
        if(model.options().containsKey("clip_library")) {
            row.put("clip_library",model.options().get("clip_library"));
            row.put("clip_page",model.options().get("clip_page"));
            int page=integer(model.options().get("clip_page"));
            row.put("capabilities",merge(sub(row,"capabilities"),map("clip_page",true,
                "clip_page_primary",page==1)));
        }
        row.put("file",model.file());
        row.put("bone_source",prepared.key());
        row.put("sprite","modelcore:item/"+model.tag());
        row.put("tile_version",5);
        long retained=2L*pixels+4096L*rows(product.model(),"elements").size()
            +16384L+1024L*rows(row,"motion_groups").size()+2048L*rows(row,"animations").size();
        if(row.containsKey("import")) retained+=4L*compactJson(row.get("import")).length();
        if(row.containsKey("runtime_animation")) retained+=8L*compactJson(row.get("runtime_animation")).length();
        for(var clip:rows(row,"animations")) if(obj(clip).containsKey("events"))
            retained+=4L*compactJson(obj(clip).get("events")).length();
        for(var track:rows(sub(row,"native_motion"),"tracks")) retained+=8L*((String)track).length();
        for(var track:rows(sub(sub(row,"native_motion"),"controls"),"tracks")) retained+=8L*((String)track).length();
        if(row.containsKey("geometry_lod"))
            retained+=4L*compactJson(row.get("geometry_lod")).length()+4096L*rows(product.model(),"elements").size();
        for(var data:prepared.frames().values()) retained+=data.length;
        if(row.containsKey("warnings")) row.put("warnings",List.copyOf(rows(row,"warnings")));
        var normalized = new Product(null,product.item(),product.model(),row);
        var hold=budget.reserve(retained);
        return new Built(model,normalized,prepared.sprites(),prepared.frames(),prepared.cached(),hold);
    }

    private static Prepared compileModel(Inputs input,Scene scene,Model model,Options options,Budget worker,
                                         ModelCache cache,NativeBank bank) throws IOException {
        String source=ModelCache.key(input,model.options(),options.raySteps(),options.target());
        // The reader has already run. Warning-free inputs can reuse their original entries.
        String hash=scene.warnings.isEmpty()?source:ModelCache.reportKey(source);
        var entry=cache.read(hash,options.target());
        if(entry!=null && model.options().containsKey("native_frames")!=entry.frames().isEmpty())
            return new Prepared(entry.product(),entry.sprites(),entry.frames(),true,source);
        long records=scene.triangles.size()+6L*scene.boxes.size();
        long bytes=switch(str(model.options(),"backend","ray")) {
            case "native" -> nativeBytes(scene);
            case "mesh" -> (8L<<20)+records*4000;
            default -> (8L<<20)+records*480;
        };
        try(var workspace=worker.reserve(bytes)) {
            Product product;
            if("native".equals(str(model.options(),"backend","ray"))) {
                product=bank.compile(model.tag(),model.options(),options.target().sharedAtlas());
                var metadata=new LinkedHashMap<String,Object>(product.report());
                metadata.put("format",scene.format);
                metadata.put("backend","native");
                metadata.put("size",List.of(product.image().getWidth(),product.image().getHeight()));
                metadata.put("tile_version",5);
                metadata.put("input_cubes",scene.boxes.size());
                metadata.put("primitives",scene.boxes.size());
                boolean motion=metadata.containsKey("native_motion");
                metadata.putIfAbsent("instances",scene.boxes.size());
                metadata.put("bones",scene.bones.size());
                metadata.put("native_elements",rows(product.model(),"elements").size());
                metadata.put("raster_faces",0);
                if(!motion) {
                    metadata.put("animations",List.of(map("name","static","seconds",0,
                        "rate",0,"playback_seconds",0,"mode","loop","windows",1,"world_bounds",metadata.get("world_bounds"))));
                    metadata.put("pose",map("samples",1,"max_error",0,"tolerance",0));
                }
                metadata.put("warnings",scene.warnings);
                product=new Product(product.image(),product.item(),product.model(),metadata,product.animatedTextures());
            } else {
                product=new RayTile(scene,model.options(),worker).compile(model.tag());
            }
            product.report().put("import",scene.importReport(model.options(),rows(product.report(),"animations").size()));
            if(flag(model.options(),"cull",false) && !"native".equals(product.report().get("backend")))
                product.report().put("cull",map("enabled",false,"removed_faces",0,"reason","backend_preserves_intersections"));
            var dependencies=new TreeMap<String,String>();
            var selected=new HashMap<String,Animation>();
            if(!"native".equals(product.report().get("backend")) || product.report().containsKey("native_motion")) {
                // Include overlays and mounted actions. Re-selection must not duplicate scene warnings.
                Animation.selectedMetadata(scene,model.options()).forEach(a->selected.put(a.name,a));
            }
            for(var clip:rows(product.report(),"animations")) {
                var data=obj(clip);
                var action=selected.get(data.get("name"));
                if(action==null) continue;
                action.molangInputs().forEach((key,value)->dependencies.put(key,value.name()));
                if(!action.events().isEmpty()) data.put("events",action.events().stream().map(e->
                    map("seconds",e.seconds(),"kind",e.kind(),"payload",e.payload())).toList());
            }
            if(!dependencies.isEmpty()) product.report().put("molang_inputs",dependencies);
            try(var encoded=new EncodedSprites(worker)) {
                var sprites=encoded.encodeAll(product);
                var frames=encoded.frames(model,product);
                cache.write(hash,product,sprites,frames,options.target());
                return new Prepared(product,sprites,frames,false,source);
            }
        }
    }

    private static boolean usesMesh(List<Built> models) {
        return models.stream().anyMatch(i -> "mesh".equals(i.product().report().get("backend")));
    }

    static List<Path> manifests(Path root) throws IOException {
        Path fashion = root.resolve("fashion");
        if (!Files.isDirectory(fashion)) return List.of();
        var manifests = new ArrayList<Path>();
        try (var dirs = Files.list(fashion)) {
            for (var it=dirs.iterator();it.hasNext();) {
                Budget.poll();
                Path dir=it.next();
                if(!Files.isDirectory(dir)) continue;
                Path manifest = dir.resolve("manifest.json");
                if (Files.isRegularFile(manifest,LinkOption.NOFOLLOW_LINKS)) {
                    require(manifests.size()<64,"Too many wardrobe manifests");
                    manifests.add(manifest);
                }
            }
        }
        manifests.sort(Comparator.comparing(p -> root.relativize(p).toString().replace('\\','/')));
        return manifests;
    }

    private static List<BuiltOutfit> outfits(Path root, Budget budget, ModelCache cache,
                                            List<Budget.Reservation> retained,Progress progress,
                                            BuildSnapshot snapshot) throws IOException {
        var manifests=manifests(root);
        var out = new ArrayList<BuiltOutfit>();
        var seen = new HashSet<String>();
        for (int i=0;i<manifests.size();i++) {
            budget.check();
            Path manifest = manifests.get(i);
            var text=config(manifest);
            snapshot.manifest(manifest,text);
            var row = obj(Json.parse(text,Budget::poll,100000));
            require(integer(row.get("version")) == 1,"wardrobe manifest version");
            String id = str(row,"id",manifest.getParent().getFileName().toString());
            String name = str(row,"name",id).strip();
            require(TAG.matcher(id).matches() && !id.equals("none") && seen.add(id),"invalid wardrobe id " + id);
            require(!name.isEmpty() && name.codePointCount(0,name.length()) <= 24
                    && name.codePoints().noneMatch(Character::isISOControl),"invalid wardrobe name " + name);
            String model = str(row,"model","");
            Path source = manifest.getParent().resolve(model).normalize();
            require(source.startsWith(manifest.getParent().normalize()) && Files.isRegularFile(source,LinkOption.NOFOLLOW_LINKS)
                    && (model.endsWith(".bbmodel") || model.endsWith(".geo.json")),"unsafe wardrobe model " + model);
            String relative=root.relativize(source).toString().replace('\\','/');
            try(var inputs=new Inputs(root,budget)) {
                var prepared=Wardrobe.prepare(inputs,relative,row);
                snapshot.record(inputs);
                String sourceKey=ModelCache.key(inputs,map("backend","wardrobe","manifest",row,"file",relative),0);
                String key=ModelCache.reportKey(sourceKey);
                var hit=cache.read(key);
                byte[] png;
                Map<String,Object> metadata;
                if(hit==null) {
                    var result=prepared.compile();
                    png=encode(result.image(),budget);
                    metadata=result.report();
                    cache.write(key,new Product(null,map(),map(),merge(metadata,map("size",List.of(256,256)))),png);
                } else {
                    metadata=new LinkedHashMap<>(hit.product().report());
                    metadata.remove("size");
                    png=hit.png();
                    progress.diagnostic("wardrobe cache hit "+id);
                }
                retained.add(budget.reserve(2L*png.length+16384));
                out.add(new BuiltOutfit(id,name,relative,String.format(Locale.ROOT,"%04X",0xE300+i),
                        new Wardrobe.Result(null,metadata),png));
            }
        }
        return List.copyOf(out);
    }

    private static void writeItem(String id,Product product,PackTarget target,Map<String,byte[]> files) {
        if(product.report().containsKey("geometry_lod")) {
            // elements already contains the culled LOD0. Only the writer for the
            // other levels needs the untouched source when an occluder disappears.
            var clean=new LinkedHashMap<>(product.model());
            clean.remove("_unculled");
            NativeLod.write(id,product,target,files);
            product=new Product(null,product.item(),clean,product.report());
        }
        if (target.singleAxis()) {
            LegacyNative.writeLayers(id,product,files,target);
            return;
        }
        if (target.fixed()) product=LegacyNative.adapt(product);
        files.put(PREFIX+"items/"+id+".json",json(product.item()).getBytes(StandardCharsets.UTF_8));
        var exported="native".equals(product.report().get("backend")) && product.report().containsKey("cull")
            ? merge(product.model(),map("elements",NativeGeometry.visible(rows(product.model(),"elements"))))
            : product.model();
        files.put(PREFIX+"models/item/"+id+".json",compactJson(exported).getBytes(StandardCharsets.UTF_8));
        files.putAll(parts(id,product));
    }

    // One shared sprite and one ordinary item definition per rigid group. No motion data in the pack.
    private static Map<String,byte[]> parts(String id,Product product) {
        if(!product.report().containsKey("native_motion")) return Map.of();
        var rig=NativeRig.read(product.report());
        var elements=rows(product.model(),"elements");
        var files=new TreeMap<String,byte[]>();
        for(int i=0;i<rig.groups();i++) {
            Budget.poll();
            String name=NativeRig.path(id,i);
            var subset=rig.cubes(i).stream().map(elements::get).toList();
            if(product.report().containsKey("cull")) subset=NativeGeometry.visible(subset);
            var model=merge(product.model(),map("elements",subset));
            var item=map("model",NativeFrames.child(product,id,i));
            files.put(PREFIX+"items/"+name+".json",json(item).getBytes(StandardCharsets.UTF_8));
            files.put(PREFIX+"models/item/"+name+".json",compactJson(model).getBytes(StandardCharsets.UTF_8));
        }
        return files;
    }
    private static void archives(Path project,Path target,List<Built> built,List<BuiltOutfit> outfits,
                                 Options options,ModelCache cache,Progress progress,BuildSnapshot snapshot) throws IOException {
        var files = new TreeMap<String,byte[]>();
        var shared=new HashMap<String,String>();
        boolean nativeOnly=options.profile()==Profile.NATIVE_ONLY;
        if (!nativeOnly) {
            try (ZipInputStream in = new ZipInputStream(requireResource("/modelcore/base-module.zip"))) {
                for (ZipEntry entry; (entry = in.getNextEntry()) != null;) {
                    // The embedded archive supplies vanilla shader bases only. Models are always rebuilt.
                    if (entry.getName().startsWith("modelcore/vanilla/"))
                        files.put(entry.getName(), in.readAllBytes());
                }
            }
        }
        files.putAll(TemplatePackAssets.files(project,snapshot));
        boolean mesh = !nativeOnly && usesMesh(built);
        var digestBytes = new ByteArrayOutputStream();
        boolean viewports=!nativeOnly && built.stream().anyMatch(b -> b.product().report().containsKey("menu_viewports"));
        boolean clocks=!nativeOnly && built.stream().anyMatch(b -> b.product().report().containsKey("menu_clock"));
        boolean effects=!nativeOnly && built.stream().anyMatch(b -> b.product().report().containsKey("menu_effects"));
        boolean components=!nativeOnly && built.stream().anyMatch(b -> b.product().report().containsKey("component_nodes"));
        if (!nativeOnly) {
            for (String name : INCLUDES) {
                byte[] source = resource("/modelcore/shaders/" + name + ".glsl");
                var prefixed = new ByteArrayOutputStream();
                if (name.equals("trace") && options.raySteps() != 900)
                    prefixed.write(("#define LAB_STEPS " + options.raySteps() + "\n").getBytes(StandardCharsets.UTF_8));
                boolean gui=name.equals("gui_vertex") || name.equals("gui_fragment");
                if(effects && gui)
                    prefixed.write("#define LAB_MENU_EFFECTS\n".getBytes(StandardCharsets.UTF_8));
                if (clocks && name.equals("gui_vertex"))
                    prefixed.write("#define LAB_MENU_CLOCK\n".getBytes(StandardCharsets.UTF_8));
                if (components && gui)
                    prefixed.write("#define LAB_COMPONENTS\n".getBytes(StandardCharsets.UTF_8));
                if (viewports && gui)
                    prefixed.write("#define LAB_VIEWPORTS\n".getBytes(StandardCharsets.UTF_8));
                if (mesh && (name.equals("entry_item_vertex") || name.equals("entry_outline_vertex")))
                    prefixed.write("#define LAB_ENABLE_RASTER\n".getBytes(StandardCharsets.UTF_8));
                prefixed.write(source);
                byte[] data = prefixed.toByteArray();
                files.put("assets/modelcore/shaders/include/" + name + ".glsl", data);
                digestBytes.write(data);
            }
        }
        if (mesh) digestBytes.write("mesh".getBytes(StandardCharsets.UTF_8));
        String renderer = Inputs.hash(digestBytes.toByteArray()).substring(0,16);
        var info = map("protocol","1.0","tile_version",5,"client",options.target().client(),
                "pack_format",options.target().format(),"renderer",renderer);
        if (options.target().fixed()) info.put("item_display","fixed");
        if (nativeOnly) info.put("profile","native-only");
        else {
            info.put("tooltip",1);
            info.put("menu_phase",1);
            if(clocks) info.put("menu_clock",1);
            if(effects) info.put("menu_effects",1);
            if(viewports) info.put("menu_viewports",1);
            if(components) info.put("component_selection",1);
        }
        if (mesh) {
            info.put("mesh",true);
            info.put("extensions",map("core/item.vsh",List.of("GL_KHR_shader_subgroup_basic","GL_KHR_shader_subgroup_ballot"),
                    "core/rendertype_outline.vsh",List.of("GL_KHR_shader_subgroup_basic","GL_KHR_shader_subgroup_ballot")));
        }
        files.put("assets/modelcore/modelcore.json", Json.write(info).getBytes(StandardCharsets.UTF_8));
        files.put("modelcore/module.json", Json.write(merge(map("module",1), info)).getBytes(StandardCharsets.UTF_8));
        String composerKey=nativeOnly?null:
                ModelCache.contentKey("standalone-composer/"+Inputs.hash(resource("/adapters/26.3.json")),files);
        if (!nativeOnly) {
            files.put("assets/modelcore/font/space.json", resource("/modelcore/controls/space.json"));
            files.put("assets/modelcore/font/controls.json", resource("/modelcore/controls/controls.json"));
            files.putAll(TooltipFont.files());
            for (String control : CONTROLS)
                files.put("assets/modelcore/textures/gui/modelcore_" + control + ".png",
                        optimizedPngResource("/modelcore/controls/modelcore_" + control + ".png"));
        }
        for (var item : built) {
            String tag = item.model().tag();
            Product product=publishSprites(item.product(),item.sprites(),shared,files);
            writeItem(tag,product,options.target(),files);
            files.putAll(item.frames());
        }
        if (!nativeOnly && !outfits.isEmpty()) {
            var providers = new ArrayList<Object>();
            for (var outfit : outfits) {
                files.put("assets/modelcore/textures/wardrobe/" + outfit.id() + ".png", outfit.png());
                providers.add(map("type","bitmap","file","modelcore:wardrobe/" + outfit.id() + ".png",
                        "height",8,"ascent",8,"chars",List.of(new String(Character.toChars(
                                0xE300 + outfits.indexOf(outfit))))));
            }
            files.put("assets/modelcore/font/wardrobe.json",
                    Json.write(map("providers",providers)).getBytes(StandardCharsets.UTF_8));
        }
        String moduleKey=ModelCache.contentKey("module",files);
        Path module=target.resolve(MODULE);
        if(cache.restore(moduleKey,module)) progress.diagnostic("module cache hit");
        else {
            writeZip(module,files);
            cache.store(moduleKey,module);
        }
        Map<String,byte[]> core;
        if (nativeOnly) core=Map.of();
        else {
            core=cache.readFiles(composerKey);
            if(core==null) {
                var composerModule=lab.modelcore.composer.Module.fromEntries(files);
                var plan=new Composer(composerModule,List.of(),null).standalone(Budget::poll);
                require(plan.ready() && !plan.report().failed(), "Shader Composer rejected the generated module:\n"+plan.report());
                core=new TreeMap<>(plan.output());
                core.keySet().removeAll(files.keySet());
                cache.writeFiles(composerKey,core);
            } else progress.diagnostic("composer cache hit");
        }
        files.keySet().removeIf(key->!key.startsWith("assets/"));
        files.putAll(core);
        if (nativeOnly) files.put("pack.mcmeta", options.target().nativeMetadata());
        Path pack=target.resolve(PACK);
        String packKey=ModelCache.contentKey("standalone",files);
        if(cache.restore(packKey,pack)) progress.diagnostic("pack cache hit");
        else {
            writeZip(pack,files);
            cache.store(packKey,pack);
        }
    }

    // Keep compressed bytes charged during the cache write or streaming ZIP append.
    private static final class EncodedSprites implements AutoCloseable {
        private final Budget budget;
        private final List<Budget.Reservation> held=new ArrayList<>();
        EncodedSprites(Budget budget) { this.budget=budget; }
        public void close() { held.forEach(Budget.Reservation::close); }
        Map<String,byte[]> frames(Model model,Product product) {
            if(!model.options().containsKey("native_frames")) return Map.of();
            return NativeFrames.bake(model.tag(),product,model.options().get("native_frames"),budget,held);
        }
        Map<String,Sprite> encodeAll(Product product) throws IOException {
            // A block material table points into the client's atlas. The UV canvas is not a sprite.
            if(product.report().containsKey("native_block_textures")) return Map.of();
            var encoded=new TreeMap<String,Sprite>();
            if(!product.animatedTextures().containsKey("d")) {
                byte[] png=encode(product.image(),budget);
                encoded.put("d",new Sprite(png,null));
                held.add(budget.reserve(png.length));
            }
            for(var entry:product.animatedTextures().entrySet()) {
                var t=entry.getValue();
                var meta=json(map("animation",t.animation())).getBytes(StandardCharsets.UTF_8);
                var sprite=new Sprite(encode(t.nativePixels(),budget),meta);
                held.add(budget.reserve(sprite.bytes()));
                encoded.put(entry.getKey(),sprite);
            }
            return encoded;
        }
    }

    // Vanilla ticks a sprite by resource path. Identical pixels with different schedules
    // must stay separate. Keep only digests across models in the streaming Native exporter.
    private static Product publishSprites(Product product,Map<String,Sprite> sprites,
                                          Map<String,String> shared,Map<String,byte[]> files) {
        if(product.report().containsKey("native_block_textures"))
            return new Product(null,product.item(),product.model(),product.report());
        var textures=new LinkedHashMap<>(sub(product.model(),"textures"));
        for(var entry:sprites.entrySet()) {
            String slot=entry.getKey(),source=str(textures,slot,"");
            require(source.startsWith("modelcore:item/"),"Missing texture slot "+slot);
            var sprite=entry.getValue();
            String key=Inputs.hash(sprite.png())+(sprite.meta()==null?"":Inputs.hash(sprite.meta()));
            String canonical=shared.putIfAbsent(key,source);
            // GUI components and CE images resolve item/<id> directly, bypassing item JSON.
            boolean direct=slot.equals("d") && flag(sub(product.report(),"capabilities"),"gui",false);
            if(canonical==null || direct) {
                String path=PREFIX+"textures/"+source.substring("modelcore:".length())+".png";
                files.put(path,sprite.png());
                if(sprite.meta()!=null) files.put(path+".mcmeta",sprite.meta());
            }
            if(canonical!=null) {
                textures.put(slot,canonical);
                if(slot.equals("d")) textures.put("particle",canonical);
            }
        }
        return new Product(null,product.item(),merge(product.model(),map("textures",textures)),product.report());
    }

    private static Map<String,Object> merge(Map<String,Object> a, Map<String,Object> b) {
        var out = new LinkedHashMap<String,Object>(a);
        out.putAll(b);
        return out;
    }

    /** Deterministic archive output without first constructing the complete ZIP in memory. */
    static void writeZip(Path destination, Map<String,byte[]> files) throws IOException {
        try(var staged=new StagedZip(destination)) {
            for(var file:files.entrySet()) staged.put(file.getKey(),file.getValue());
            staged.finish();
        }
    }

    static void writeZip(OutputStream outputStream, Map<String,byte[]> files) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(outputStream)) {
            for (var file : files.entrySet()) {
                putEntry(zip,file.getKey(),file.getValue());
            }
        }
    }

    private static void putEntry(ZipOutputStream zip,String name,byte[] data) throws IOException {
        Budget.poll();
        ZipEntry entry=new ZipEntry(name);
        // Keep the DOS date fields stable without changing the server JVM default timezone.
        // setTime(long) converts the instant through the current timezone and therefore
        // produced different ZIP bytes in UTC and Asia/Shanghai.
        entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
        zip.putNextEntry(entry);
        for(int i=0;i<data.length;i+=65536) {
            Budget.poll();
            zip.write(data,i,Math.min(65536,data.length-i));
        }
        zip.closeEntry();
    }

    /** Writes entries while compressing; finish() publishes the archive and close() discards failures. */
    private static final class StagedZip implements AutoCloseable {
        private final Path destination,temporary;
        private final ZipOutputStream zip;
        private boolean finished;
        StagedZip(Path destination) throws IOException {
            this.destination=destination.toAbsolutePath();
            Files.createDirectories(this.destination.getParent());
            temporary=Files.createTempFile(this.destination.getParent(),".modelcore-pack-",".tmp");
            try {
                zip=new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary),65536));
            } catch(IOException | RuntimeException e) {
                Files.deleteIfExists(temporary);
                throw e;
            }
        }
        void put(String name,byte[] data) throws IOException { putEntry(zip,name,data); }
        void finish() throws IOException {
            zip.finish();
            zip.flush();
            zip.close();
            Budget.poll();
            Files.move(temporary,destination);
            finished=true;
        }
        @Override public void close() throws IOException {
            if(!finished) {
                try { zip.close(); } finally { Files.deleteIfExists(temporary); }
            }
        }
    }

    private static byte[] encode(BufferedImage image,Budget budget) throws IOException {
        try(var encoding=budget.reserve((256L<<10)+20L*image.getWidth()*image.getHeight())) {
            return png(image);
        }
    }
    static byte[] png(BufferedImage image) throws IOException {
        var out = new ByteArrayOutputStream();
        Budget.poll();
        try(var stream=new javax.imageio.stream.MemoryCacheImageOutputStream(out)) {
            var writer=ImageIO.getImageWritersByFormatName("png").next();
            try {
                writer.setOutput(stream);
                writer.addIIOWriteProgressListener(new javax.imageio.event.IIOWriteProgressListener() {
                    public void imageStarted(javax.imageio.ImageWriter w,int i) { Budget.poll(); }
                    public void imageProgress(javax.imageio.ImageWriter w,float percent) { Budget.poll(); }
                    public void imageComplete(javax.imageio.ImageWriter w) { Budget.poll(); }
                    public void thumbnailStarted(javax.imageio.ImageWriter w,int i,int j) {}
                    public void thumbnailProgress(javax.imageio.ImageWriter w,float p) {}
                    public void thumbnailComplete(javax.imageio.ImageWriter w) {}
                    public void writeAborted(javax.imageio.ImageWriter w) {}
                });
                var params=writer.getDefaultWriteParam();
                params.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
                params.setCompressionQuality(0f);
                // ModelEngine uses indexed PNGs for palette-sized artwork. Build the
                // palette only when every source pixel is represented exactly, so this
                // path cannot trade visual precision for a smaller resource.
                BufferedImage encoded = indexed(image);
                writer.write(null,new javax.imageio.IIOImage(encoded == null ? image : encoded,null,null),params);
            } finally { writer.dispose(); }
        }
        return out.toByteArray();
    }

    /** Returns an exact indexed copy, or null when the source needs more than 256 colors. */
    private static BufferedImage indexed(BufferedImage source) {
        int width = source.getWidth(), height = source.getHeight();
        if (width <= 0 || height <= 0) return null;
        int[] palette=new int[256],slots=new int[512],row=new int[width];
        int count=0, size=Math.multiplyExact(width,height);
        // A high-color data tile usually exceeds 256 colors in its first rows.
        // Allocate the full index buffer only after surviving this small prefix.
        byte[] indices=new byte[Math.min(size,Math.max(4096,width))];
        int at=0;
        for(int y=0;y<height;y++) {
            Budget.poll();
            source.getRGB(0,y,width,1,row,0,width);
            if(at+width>indices.length) indices=Arrays.copyOf(indices,size);
            for(int argb:row) {
                int hash=(argb*0x9e3779b9)>>>23;
                while(slots[hash]!=0 && palette[slots[hash]-1]!=argb) hash=(hash+1)&511;
                if(slots[hash]==0) {
                    if(count==256) return null;
                    palette[count]=argb;
                    slots[hash]=++count;
                }
                indices[at++]=(byte)(slots[hash]-1);
            }
        }
        var model=new IndexColorModel(8,count,palette,0,true,-1,java.awt.image.DataBuffer.TYPE_BYTE);
        var data=new DataBufferByte(indices,size);
        WritableRaster raster=Raster.createInterleavedRaster(data,width,height,width,1,new int[]{0},null);
        return new BufferedImage(model,raster,false,null);
    }

    private static byte[] resource(String name) throws IOException {
        try (var in = requireResource(name)) { return in.readAllBytes(); }
    }

    private static byte[] optimizedPngResource(String name) throws IOException {
        byte[] original = resource(name);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(original));
        if (image == null) return original;
        byte[] optimized = png(image);
        return optimized.length < original.length ? optimized : original;
    }

    private static InputStream requireResource(String name) throws IOException {
        InputStream in = PackBuilder.class.getResourceAsStream(name);
        if (in == null) throw new IOException("Embedded resource " + name + " is missing");
        return in;
    }
    private static void write(Path file, byte[] bytes) throws IOException {
        try(var stream=Files.newOutputStream(file,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
            for(int i=0;i<bytes.length;i+=65536) {
                Budget.poll();
                stream.write(bytes,i,Math.min(65536,bytes.length-i));
            }
        }
    }

    static Map<String,Object> receipt(Path dir,PackTarget target) throws IOException {
        var receipt = new TreeMap<String,Object>();
        // The original 26.3 receipt is also consumed by the reference tooling.
        if (target != PackTarget.MC_26_3) receipt.put("client",target.client());
        for (String name : ARTIFACTS) receipt.put(name,digest(dir.resolve(name),"SHA-256"));
        receipt.put("sha1",digest(dir.resolve(PACK),"SHA-1"));
        return receipt;
    }
    static String digest(Path file,String algorithm) throws IOException {
        try {
            var digest = MessageDigest.getInstance(algorithm);
            try (var input = Files.newInputStream(file)) {
                byte[] buffer = new byte[65536];
                for(int n; (n=input.read(buffer))>=0;) { Budget.poll(); digest.update(buffer,0,n); }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException error) { throw new IOException(error); }
    }

    /** Digests, resolved Native sprites and extra composite layers of moving parts. */
    public record Verified(String sha1, Map<String,String> pack, Map<String,String> module,
                           Map<String,List<String>> motionTextures, Map<String,List<String>> motionLayers) {
        public Verified(String sha1,Map<String,String> pack,Map<String,String> module,Map<String,List<String>> motionTextures) {
            this(sha1,pack,module,motionTextures,Map.of());
        }
    }

    public static void verify(Path dir) throws IOException {
        verify(dir,false,null);
    }
    public static void verify(Path dir,PackTarget target) throws IOException {
        verify(dir,false,Objects.requireNonNull(target));
    }
    public static Verified verifyAndIndex(Path dir) throws IOException {
        return verify(dir,true,null);
    }
    public static Verified verifyAndIndex(Path dir,PackTarget target) throws IOException {
        return verify(dir,true,Objects.requireNonNull(target));
    }
    private static Verified verify(Path dir,boolean index,PackTarget expected) throws IOException {
        try {
            return verifyUnchecked(dir,index,expected);
        } catch (IllegalArgumentException error) {
            throw new IOException(error.getMessage(), error);
        }
    }

    private static Verified verifyUnchecked(Path dir,boolean index,PackTarget expected) throws IOException {
        Path receipt = dir.resolve(RECEIPT);
        require(Files.size(dir.resolve(REPORT))<=32L<<20 && Files.size(dir.resolve(CATALOG))<=2L<<20,
            "Report or catalog too large");
        require(Files.isRegularFile(receipt, LinkOption.NOFOLLOW_LINKS) && Files.size(receipt)<4096,
                "build.json");
        try (var entries=Files.list(dir)) {
            var allowed=new HashSet<String>(ARTIFACTS);
            allowed.add(RECEIPT);
            for (Path entry : entries.toList()) {
                require(Files.isRegularFile(entry,LinkOption.NOFOLLOW_LINKS) &&
                        allowed.contains(entry.getFileName().toString()),
                        "unexpected output file "+entry.getFileName());
            }
        }
        for (String file : ARTIFACTS) require(Files.isRegularFile(dir.resolve(file),LinkOption.NOFOLLOW_LINKS)
                && Files.size(dir.resolve(file))<=512L<<20,file);
        Map<String,String> files,assets;
        PackTarget target;
        var sprites=new HashMap<String,List<String>>();
        var layers=new HashMap<String,List<String>>();
        try (ZipFile pack = new ZipFile(dir.resolve(PACK).toFile());
             ZipFile module = new ZipFile(dir.resolve(MODULE).toFile())) {
            files=verifyZip(pack,index);
            assets=verifyZip(module,index);
            require(pack.getEntry("pack.mcmeta") != null && pack.getEntry("assets/modelcore/modelcore.json") != null,
                    "pack manifest");
            require(module.getEntry("modelcore/module.json")!=null &&
                module.getEntry("modelcore/module.json").getSize()<=65536 &&
                pack.getEntry("assets/modelcore/modelcore.json").getSize()<=65536,"Invalid manifest size");
            var info = obj(Json.parse(new String(module.getInputStream(module.getEntry("modelcore/module.json")).readAllBytes(),StandardCharsets.UTF_8)));
            require("1".equals(String.valueOf(info.get("module"))) && "1.0".equals(info.get("protocol"))
                    && "5".equals(String.valueOf(info.get("tile_version"))),
                    "module protocol");
            var about = obj(Json.parse(new String(pack.getInputStream(pack.getEntry("assets/modelcore/modelcore.json")).readAllBytes(),StandardCharsets.UTF_8)));
            var copy = new LinkedHashMap<String,Object>(info); copy.remove("module");
            require(copy.equals(about),"pack and module manifests differ");
            target=PackTarget.parse(str(about,"client",""));
            if (expected!=null) require(target==expected,"Minecraft target mismatch: expected "
                    +expected.client()+", found "+target.client());
            target.validate(about,sub(zipJson(pack,"pack.mcmeta"),"pack"));
            boolean nativeOnly="native-only".equals(about.get("profile"));
            if (nativeOnly) {
                for (var archive:List.of(pack,module)) for (var entries=archive.entries(); entries.hasMoreElements();) {
                    String name=entries.nextElement().getName();
                    require(!name.contains("/shaders/") && !name.startsWith("modelcore/vanilla/"),
                            "native-only contains shader " + name);
                }
            }
            var rows = list(Json.parse(Files.readString(dir.resolve(REPORT)),Budget::poll,1_000_000));
            var catalog=Files.readAllLines(dir.resolve(CATALOG));
            int lines=catalog.size();
            require(!rows.isEmpty() && lines == rows.size(),
                    "catalog/report mismatch (catalog="+lines+", report="+rows.size()+")");
            ClipBank.verify(rows,catalog,pack);
            var checkedAnimations=new HashSet<String>();
            var frameAssets=new HashSet<String>();
            var lodAssets=new HashSet<String>();
            for(var raw:rows) {
                var row=obj(raw);
                if (nativeOnly) require("native".equals(row.get("backend")) && !"outfit".equals(row.get("kind")),
                        "native-only contains a non-Native model");
                if (!"outfit".equals(row.get("kind")))
                    verifyModelTexture(pack,module,row,checkedAnimations,index?sprites:null,target);
                NativeLod.verify(row,pack,files,assets,lodAssets,target);
                boolean baked=row.containsKey("native_frames");
                require(baked==flag(sub(row,"capabilities"),"native_frames",false) && (!baked ||
                    !target.fixed() && "native".equals(row.get("backend")) && row.containsKey("native_motion")),
                    "Invalid native_frames backend or capabilities");
                boolean runtime=row.containsKey("runtime_animation");
                require(runtime==flag(sub(row,"capabilities"),"runtime_animation",false) &&
                    (!runtime || row.containsKey("native_motion") && "native".equals(row.get("backend"))),
                    "Invalid runtime animation capability");
                if(!row.containsKey("native_motion")) continue;
                var rig=NativeRig.read(row);
                if(runtime && !row.containsKey("clip_page"))
                    require(rig.runtimeAnimation().controller().durations().size()==rig.runtimeAnimation().clips(),
                        "Invalid standalone runtime duration table");
                if(baked) {
                    var frames=NativeFrames.read(row,rig);
                    var hashes=rows(sub(row,"native_frames"),"sha256");
                    long bytes=0;
                    for(int i=0;i<frames.clips();i++) if(frames.frameCount(i)>0) {
                        String path=NativeFrames.asset(str(row,"id",""),i);
                        require(frameAssets.add(path) && hashes.get(i).equals(files.get(path)) &&
                            hashes.get(i).equals(assets.get(path)),"Missing or damaged Native frames "+path);
                        bytes+=pack.getEntry(path).getSize();
                    }
                    require(bytes<=NativeFrames.MAX_BYTES,"Oversized Native frames");
                }
                var extra=target.singleAxis()?new ArrayList<String>():null;
                String id=str(row,"id","");
                for(int i=0;i<rig.groups();i++) {
                    String name=NativeRig.path(id,i);
                    for(String folder:List.of("items/","models/item/")) {
                        String part=PREFIX+folder+name+".json";
                        require(pack.getEntry(part)!=null && module.getEntry(part)!=null,"Missing Native part "+part);
                    }
                    if (extra!=null) LegacyNative.verifyLayers(name,pack,module,extra);
                }
                if(index && extra!=null && !extra.isEmpty()) layers.put(id,List.copyOf(extra));
            }
            for(var archive:List.of(files,assets)) for(var name:archive.keySet())
                if(NativeLod.asset(name)) require(lodAssets.contains(name),"Unexpected Native LOD asset "+name);
                else if(name.startsWith(PREFIX+"items/native_frames/"))
                    require(frameAssets.contains(name),"Unexpected Native frame asset "+name);
        }
        var hashes=receipt(dir,target);
        require(Json.object(Json.parse(Files.readString(receipt)),"receipt").equals(hashes),"receipt mismatch");
        return new Verified((String)hashes.get("sha1"),files,assets,Map.copyOf(sprites),Map.copyOf(layers));
    }

    private static void verifyModelTexture(ZipFile pack,ZipFile module,Map<String,Object> row,Set<String> checked,
                                           Map<String,List<String>> sprites,PackTarget target) throws IOException {
        String id=str(row,"id","");
        require(TAG.matcher(id).matches(), "invalid model id " + id);
        String modelPath = PREFIX + "models/item/" + id + ".json";
        var model = zipJson(pack, modelPath);
        if(target.singleAxis()) LegacyNative.verifyLayers(id,pack,module,null);
        var textures=sub(model,"textures");
        var animated=rows(row,"animated_textures");
        require(textures.containsKey("d") && textures.keySet().containsAll(animated),"Missing model textures "+id);
        require(animated.isEmpty() || "native".equals(row.get("backend")),"Unexpected animated sprite "+id);
        if(row.containsKey("native_block_textures")) {
            var blocks=rows(row,"native_block_textures");
            require("native".equals(row.get("backend")) && animated.isEmpty() && !row.containsKey("native_motion")
                && flag(sub(row,"capabilities"),"client_block_textures",false)
                && !flag(sub(row,"capabilities"),"gui",false) && !blocks.isEmpty() && blocks.size()<=256
                && textures.size()==blocks.size()+1 && Objects.equals(textures.get("particle"),blocks.getFirst()),
                "Invalid block texture table "+id);
            for(int i=0;i<blocks.size();i++) {
                String name=str(textures,i==0?"d":"b"+i,"");
                NativeBlockTextures.check(name);
                require(name.equals(blocks.get(i)),"Block texture mismatch "+id);
            }
            for(Object element:rows(model,"elements")) for(Object raw:sub(obj(element),"faces").values()) {
                String ref=str(obj(raw),"texture","");
                require(ref.startsWith("#") && textures.containsKey(ref.substring(1)) && !"#particle".equals(ref),
                    "Unbound block texture "+ref+" in "+id);
            }
            require(model.equals(zipJson(module,modelPath)),"Block model differs in module "+id);
            return;
        }
        var paths=sprites!=null && row.containsKey("native_motion")?new TreeSet<String>():null;
        for(var slot:textures.keySet()) {
            String texture=str(textures,slot,"");
            require(texture.startsWith("modelcore:item/"),"invalid sprite "+texture);
            String textureId = texture.substring("modelcore:item/".length());
            require(TAG.matcher(textureId).matches() || textureId.matches("animated/[a-z0-9_.-]{1,64}/a[0-9]{1,2}"),
                    "invalid texture reference "+texture);
            String png=PREFIX+"textures/item/"+textureId+".png",side=png+".mcmeta";
            require(pack.getEntry(png)!=null && module.getEntry(png)!=null,"missing texture "+texture);
            if(slot.equals("d") && flag(sub(row,"capabilities"),"gui",false)) {
                String direct=PREFIX+"textures/item/"+id+".png";
                require(("modelcore:item/"+id).equals(row.get("sprite")),"Invalid GUI sprite "+id);
                for(var archive:List.of(pack,module)) {
                    var sprite=archive.getEntry(direct);
                    require(sprite!=null && sprite.getSize()==archive.getEntry(png).getSize() &&
                        sprite.getCrc()==archive.getEntry(png).getCrc() && archive.getEntry(direct+".mcmeta")==null,
                        "Missing or mismatched GUI sprite "+direct);
                }
            }
            if(paths!=null) paths.add(png);
            boolean expected=animated.contains(slot.equals("particle")?"d":slot);
            require((pack.getEntry(side)!=null)==expected && (module.getEntry(side)!=null)==expected,
                "Animation metadata mismatch "+texture);
            if((expected || target.sharedAtlas()) && checked.add(png)) {
                require((!expected || module.getEntry(side).getCrc()==pack.getEntry(side).getCrc())
                    && module.getEntry(png).getCrc()==pack.getEntry(png).getCrc(),"Different Native sprite "+texture);
                try(var in=new DataInputStream(pack.getInputStream(pack.getEntry(png)))) {
                    require(in.readLong()==0x89504e470d0a1a0aL && in.readInt()==13 && in.readInt()==0x49484452,
                        "Invalid Native PNG "+texture);
                    int width=in.readInt(),height=in.readInt();
                    if(expected) NativeModel.validateAnimation(zipJson(pack,side),width,height,target.sharedAtlas());
                    else require(width>0 && width<=4096 && height>0 && height<=4096 && width%16==0 && height%16==0,
                            "Invalid shared atlas sprite dimensions "+texture);
                }
            }
        }
        if(paths!=null) require(sprites.putIfAbsent(id,List.copyOf(paths))==null,"Duplicate motion model "+id);
    }

    static Map<String,Object> zipJson(ZipFile zip, String path) throws IOException {
        var entry = zip.getEntry(path);
        require(entry != null && entry.getSize() <= 4L << 20, "missing JSON " + path);
        try (var input = zip.getInputStream(entry)) {
            return obj(Json.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8)));
        }
    }

    private static final Pattern ZIP_PATH=Pattern.compile("[a-z0-9_./-]+");
    private static final Pattern DOT_SEGMENT=Pattern.compile("(.*/)?\\.{1,2}(/.*)?");
    /** Verify the central directory CRC even when ZipFile only checks decompression. */
    public static Map<String,String> indexArchive(ZipFile zip) throws IOException {
        try { return verifyZip(zip,true); }
        catch(IllegalArgumentException error) { throw new IOException(error.getMessage(),error); }
    }
    private static Map<String,String> verifyZip(ZipFile zip,boolean index) throws IOException {
        byte[] buffer = new byte[65536];
        var names = new HashMap<String,String>();
        MessageDigest sha;
        try { sha=MessageDigest.getInstance("SHA-256"); }
        catch(java.security.NoSuchAlgorithmException error) { throw new IOException(error); }
        long total=0;
        for (var entries = zip.entries(); entries.hasMoreElements();) {
            var entry = entries.nextElement();
            String path=entry.getName();
            boolean hash=index || NativeLod.asset(path) || path.startsWith(PREFIX+"items/native_frames/");
            require(!entry.isDirectory() && !path.startsWith("/") && !path.contains("..")
                    && !names.containsKey(path),"unsafe or duplicate ZIP entry " + path);
            if(index) require(ZIP_PATH.matcher(path).matches() && !path.contains("//")
                    && !DOT_SEGMENT.matcher(path).matches() && entry.getSize()>0
                    && entry.getSize()<=128L<<20 && names.size()<100000,path);
            var crc = new CRC32(); long size = 0;
            try (var in = zip.getInputStream(entry)) {
                for (int n; (n=in.read(buffer))>=0;) {
                    Budget.poll();
                    require((total+=n)<=512L<<20 && (size+=n)<=128L<<20 && size<=entry.getSize(),"ZIP expansion limit");
                    crc.update(buffer,0,n);
                    if(hash) sha.update(buffer,0,n);
                }
            }
            require(size == entry.getSize() && crc.getValue() == entry.getCrc(),"CRC " + entry.getName());
            names.put(path,hash?HexFormat.of().formatHex(sha.digest()):"");
        }
        require(!names.isEmpty(),zip.getName());
        if(!index) names.values().removeIf(String::isEmpty);
        return Collections.unmodifiableMap(names);
    }
    private static List<String> clipNames(Product product) { return clips(product).stream().map(a->str(a,"name","")).toList(); }
    private static List<String> clipModes(Product product) { return clips(product).stream().map(a->str(a,"mode","loop")).toList(); }
    private static List<String> clipSeconds(Product product) {
        return clips(product).stream().map(a -> Double.toString(
                get(a,"playback_seconds",get(a,"seconds",0)))).toList();
    }
    private static List<Map<String,Object>> clips(Product product) {
        return rows(product.report(),"animations").stream().map(Data::obj).toList();
    }
    private static double height(Product product) {
        var world = list(product.report().get("world_bounds"));
        var low = vec(world.get(0),3); var high = vec(world.get(1),3);
        return Math.max(.001, Math.round((high[1]-low[1])*1000)/1000.);
    }
}

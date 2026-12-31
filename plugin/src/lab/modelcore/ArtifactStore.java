package lab.modelcore;

import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.*;
import lab.modelcore.api.ModelAnalysis;
import lab.modelcore.api.ModelDetails;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.NativeRig;
import lab.modelcore.composer.Json;
import lab.modelcore.composer.Module;
import lab.modelcore.pack.PackBuilder;
import lab.modelcore.pack.NativeFrames;
import lab.modelcore.pack.PackTarget;

/** Heavy validation runs on the worker. Only sibling renames belong on the commit thread. */
final class ArtifactStore {
    static final String PACK = "ModelCore.zip", MODULE = "ModelCore-module.zip";
    static final List<String> ARTIFACTS = List.of(PACK, "models.tsv", "models-report.json", MODULE);
    private static final String CORE = "assets/minecraft/shaders/core/";
    private static final String MANIFEST = "assets/modelcore/modelcore.json";

    record Stamp(long size, java.nio.file.attribute.FileTime modified, Object key) {}
    private static Map<String, Stamp> stamps(Path directory) throws IOException {
        ModelCoreStorage.checkDirectory(directory.toAbsolutePath().getParent(),directory.toAbsolutePath());
        Map<String, Stamp> stamps = new HashMap<>();
        try (var paths = Files.list(directory)) {
            for (var path : paths.limit(6).toList()) {
                var a = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                require(a.isRegularFile(), path.toString());
                stamps.put(path.getFileName().toString(), new Stamp(a.size(), a.lastModifiedTime(), a.fileKey()));
            }
        }
        return Map.copyOf(stamps);
    }

    record Build(Catalog catalog, PackPublisher.Published pack, Module module, Map<String, ModelDetails> details,
                 Map<String, Stamp> validated,Map<String,NativeRig> rigs,Map<String,String> rigVersions,
                 Map<String,NativeFrames> frames, String receiptHash, Map<String,ModelAnalysis> analyses,
                 Map<String,String> boneSources,Map<String,List<String>> libraries,
                 Map<String,lab.modelcore.pack.NativeLod> lods) {
        Build(Catalog catalog, PackPublisher.Published pack, Module module, Map<String, ModelDetails> details,
              Map<String, Stamp> validated, Map<String,NativeRig> rigs, Map<String,String> rigVersions,
              Map<String,NativeFrames> frames,String receiptHash,Map<String,ModelAnalysis> analyses,Map<String,String> boneSources) {
            this(catalog,pack,module,details,validated,rigs,rigVersions,frames,receiptHash,analyses,boneSources,Map.of(),Map.of());
        }
        Build(Catalog catalog, PackPublisher.Published pack, Module module, Map<String, ModelDetails> details,
              Map<String, Stamp> validated, Map<String,NativeRig> rigs, Map<String,String> rigVersions,
              Map<String,NativeFrames> frames, String receiptHash) {
            this(catalog,pack,module,details,validated,rigs,rigVersions,frames,receiptHash,Map.of(),Map.of(),Map.of(),Map.of());
        }
        Build(Catalog catalog,PackPublisher.Published pack,Module module,Map<String,ModelDetails> details,
              Map<String,Stamp> validated,Map<String,NativeRig> rigs,Map<String,String> rigVersions) {
            this(catalog,pack,module,details,validated,rigs,rigVersions,Map.of(),null,Map.of(),Map.of(),Map.of(),Map.of());
        }
        boolean sameArtifacts(Build other) {
            return receiptHash != null && receiptHash.equals(other.receiptHash);
        }
        /** Candidate only. The worker must verify all digests and recheck these stamps before reuse. */
        Build withCurrentStamps(Path directory) throws IOException {
            require(Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS),"invalid deployment");
            var before=stamps(directory);
            require(before.size()==validated.size(),"changed file count");
            for(var entry:validated.entrySet()) {
                var stamp=before.get(entry.getKey());
                require(stamp!=null && stamp.size()==entry.getValue().size(),"changed file size");
            }
            return before.equals(validated)?this:new Build(catalog,pack,module,details,before,rigs,rigVersions,
                frames,receiptHash,analyses,boneSources,libraries,lods);
        }
        void checkUnchanged(Path directory) throws IOException {
            require(validated.equals(stamps(directory)), "staging changed after validation");
        }
        Build {
            details=Map.copyOf(details); rigs=Map.copyOf(rigs); analyses=Map.copyOf(analyses);
            boneSources=Map.copyOf(boneSources);
            libraries=Map.copyOf(libraries);
            lods=Map.copyOf(lods);
            rigVersions=Map.copyOf(rigVersions); frames=Map.copyOf(frames);
        }
        static Build manual(Path file) throws IOException {
            var catalog = Catalog.strict(file);
            return new Build(catalog, new PackPublisher.Published("catalog-" + hash(file, "SHA-256")), null, Map.of(), Map.of(),Map.of(),Map.of());
        }
        static Build local(Catalog catalog) { return new Build(catalog, null, null, Map.of(), Map.of(),Map.of(),Map.of()); }
    }

    static MessageDigest digest(String algorithm) {
        try { return MessageDigest.getInstance(algorithm); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static String hash(Path file, String algorithm) throws IOException {
        MessageDigest hash = digest(algorithm);
        try (var in = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = in.read(buffer)) >= 0;) {
                Budget.poll();
                hash.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(hash.digest());
    }

    private static void require(boolean ok, String name) throws IOException {
        if (!ok) throw new IOException("Invalid ModelCore artifact: " + name);
    }

    static Build validate(Path dir) throws IOException {
        return validate(dir,PackTarget.MC_26_3);
    }
    static Build validate(Path dir, PackTarget target) throws IOException {
        return validate(dir,target,new Budget(java.time.Duration.ofMinutes(10),512L<<20),false);
    }
    static Build validate(Path dir, PackTarget target, Budget budget, boolean preview) throws IOException {
        require(Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS), dir.toString());
        // Keep the Bukkit-free structural checks identical to CLI `check` before
        // applying the plugin-specific catalog and runtime checks below.
        var validated = stamps(dir);
        require(validated.size() == ARTIFACTS.size() + 1, "unexpected directory contents");
        var report=validated.get(PackBuilder.REPORT);
        require(report!=null && report.size()<=32L<<20,"report size");
        try(var scope=budget.enter(); var held=budget.reserve((1L<<20)+report.size()*10)) {
            return validateContents(dir,target,budget,preview,validated);
        }
    }

    private static Build validateContents(Path dir,PackTarget target,Budget budget,boolean preview,
                                          Map<String,Stamp> validated) throws IOException {
        var checked = PackBuilder.verifyAndIndex(dir,target);
        var pack = new PackPublisher.Published(checked.sha1());
        Catalog catalog = Catalog.strict(dir.resolve("models.tsv"));
        var rows = Json.list(Json.parse(Files.readString(dir.resolve(PackBuilder.REPORT)),budget::check,Integer.MAX_VALUE), "report");
        require(rows.size() == catalog.size() + catalog.looks() - 1, "report size");
        Map<String, ModelDetails> details = new HashMap<>();
        Map<String, ModelAnalysis> analyses = new HashMap<>();
        Map<String,String> boneSources=new HashMap<>();
        Map<String,List<String>> libraries=new HashMap<>();
        Map<String,NativeRig> rigs = new HashMap<>();
        Map<String,NativeFrames> frames=new HashMap<>();
        Map<String,lab.modelcore.pack.NativeLod> lods=new HashMap<>();
        Map<String,String> versions=new HashMap<>();
        Module runtimeModule;
        try (ZipFile archive = new ZipFile(dir.resolve(PACK).toFile());
             ZipFile module = new ZipFile(dir.resolve(MODULE).toFile())) {
            var files = checked.pack();
            var assets = checked.module();
            var about = json(archive, MANIFEST);
            boolean nativeOnly = "native-only".equals(about.get("profile"));
            String descriptor = "modelcore/module.json";
            byte[] manifest = readJson(module,descriptor);
            var info = Json.object(Json.parse(new String(manifest, java.nio.charset.StandardCharsets.UTF_8)), descriptor);
            require("1".equals(String.valueOf(info.remove("module"))) && info.equals(about), "module protocol");
            var meta = Json.object(json(archive, "pack.mcmeta").get("pack"), "pack");
            require("1.0".equals(about.get("protocol")) && "5".equals(String.valueOf(about.get("tile_version")))
                && target.client().equals(about.get("client")) && target.format().equals(about.get("pack_format"))
                && target.matchesMetadata(meta), "client protocol");
            if (!nativeOnly) {
                for (String stage : List.of("text.vsh","text.fsh","item.vsh","item.fsh","rendertype_outline.vsh","rendertype_outline.fsh"))
                    require(files.containsKey(CORE + stage) && assets.containsKey("modelcore/vanilla/core/" + stage), stage);
                require(files.containsKey(CORE + "lightmap.fsh") == Boolean.TRUE.equals(about.get("lightmap_telemetry")), "lightmap");
            } else {
                require(files.keySet().stream().noneMatch(path -> path.startsWith(CORE) || path.startsWith("assets/modelcore/shaders/")),
                    "native-only shader content");
            }
            Set<String> expectedItems = new HashSet<>(catalog.ids());
            for(int i=0;i<catalog.size();i++) {
                budget.check();
                var row=Json.object(rows.get(i),"row");
                String id=catalog.get(i).id();
                boolean nativeMotion=row.containsKey("native_motion");
                boolean geometryLod=row.containsKey("geometry_lod");
                // A static Native model can still publish geometry LOD assets. Keep
                // this path independent from the animated Native rig so the report
                // is validated and the per-viewer selector can discover it.
                if(!nativeMotion && !geometryLod) continue;
                require("native".equals(row.get("backend")),id+" Native backend");
                var rig=nativeMotion ? NativeRig.read(row) : null;
                if(nativeMotion) rigs.put(id,rig);
                if(geometryLod) lods.put(id,lab.modelcore.pack.NativeLod.read(id,row,rig));
                // ZIP identity alone misses server-only changes to timing, grouping and tracks.
                var identity=digest("SHA-256");
                if(nativeMotion) {
                    identity.update(Json.write(row.get("native_motion")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    if(row.containsKey("runtime_animation"))
                        identity.update(Json.write(row.get("runtime_animation")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    identity.update(Json.write(row.get("animations")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                if(nativeMotion && row.containsKey("native_frames")) {
                    var baked=NativeFrames.read(row,rig);
                    frames.put(id,baked);
                    // Includes the item digest for every clip, checked against both ZIPs in verifyAndIndex.
                    identity.update(Json.write(row.get("native_frames")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    for(int clip=0;clip<baked.clips();clip++) if(baked.frameCount(clip)>0)
                        expectedItems.add(NativeFrames.path(id,clip));
                }
                if(nativeMotion) {
                    var textures=checked.motionTextures().get(id);
                    require(textures!=null && !textures.isEmpty(),id+" Native textures");
                    for(String path:textures) {
                        identity.update(files.get(path).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                        String metadata=files.get(path+".mcmeta");
                        if(metadata!=null) identity.update(metadata.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    }
                    for(String path:checked.motionLayers().getOrDefault(id,List.of()))
                        identity.update(files.get(path).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    for(int g=0;g<rig.groups();g++) {
                        String path=NativeRig.path(id,g);
                        expectedItems.add(path);
                        for(String folder:List.of("models/item/","items/")) {
                            String hash=files.get("assets/modelcore/"+folder+path+".json");
                            require(hash!=null,path);
                            identity.update(hash.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                        }
                    }
                }
                if(geometryLod) {
                    var lod=lods.get(id);
                    identity.update(Json.write(row.get("geometry_lod")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    for(var level:lod.levels()) for(String ref:level.items()) {
                        expectedItems.add(ref);
                        // NativeLod.verify checks each nonempty model, its legacy layers and their digests.
                        // Empty parts intentionally have only an item definition (minecraft:empty).
                        String path="assets/modelcore/items/"+ref+".json";
                        String hash=files.get(path);
                        require(hash!=null,path);
                        identity.update(hash.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    }
                }
                versions.put(id,HexFormat.of().formatHex(identity.digest()));
            }
            for (String path : files.keySet()) {
                budget.check();
                if (path.startsWith("assets/modelcore/items/"))
                    require(expectedItems.remove(path.substring("assets/modelcore/items/".length()).replaceFirst("\\.json$", "")), path);
                if (path.startsWith("assets/modelcore/") || (!nativeOnly && path.equals(CORE + "lightmap.fsh")))
                    require(files.get(path).equals(assets.get(path)), path);
                else require(path.equals("pack.mcmeta") || (!nativeOnly && path.matches(CORE + "(text|item|rendertype_outline)\\.[vf]sh")), path);
            }
            require(expectedItems.isEmpty(),"missing item definitions");
            for (String path : assets.keySet()) {
                budget.check();
                require((!nativeOnly && path.startsWith("modelcore/vanilla/")) || path.equals("modelcore/module.json")
                    || assets.get(path).equals(files.get(path)), path);
            }
            for (int i = 0; i < rows.size(); i++) {
                Budget.poll();
                var row = Json.object(rows.get(i), "row");
                if (i >= catalog.size()) {
                    var outfit = catalog.outfit(1 + i - catalog.size());
                    require("outfit".equals(row.get("kind")) && outfit.id().equals(row.get("id"))
                        && outfit.name().equals(row.get("name")) && ("U+%04X".formatted(outfit.point())).equals(row.get("code"))
                        && files.containsKey("assets/modelcore/textures/wardrobe/" + outfit.id() + ".png"), outfit.id());
                    continue;
                }
                var model = catalog.get(i);
                String id = model.id();
                require(id.equals(row.get("id")) && model.name().equals(row.get("name"))
                    && model.sprite().asString().equals(row.get("sprite")) && ("modelcore:item/" + id).equals(row.get("sprite"))
                    && about.get("tile_version").equals(row.get("tile_version"))
                    && files.containsKey("assets/modelcore/items/" + id + ".json")
                    && files.containsKey("assets/modelcore/models/item/" + id + ".json"), id);
                List<ModelDetails.Bounds> animationBounds = new ArrayList<>();
                var animations = Json.list(row.get("animations"), id);
                require(animations.size() == model.clips().size(), id);
                for (int k = 0; k < animations.size(); k++) {
                    var clip = Json.object(animations.get(k), id);
                    animationBounds.add(bounds(clip, id));
                    var motion = model.motions().get(k);
                    String name = ((String) clip.get("name")).replaceAll("[\t\r\n,]", " ").strip();
                    double seconds = number(clip.get("playback_seconds"));
                    double rate = number(clip.get("rate"));
                    require(model.clips().get(k).equals(name.isEmpty() ? String.valueOf(k) : name)
                        && motion.mode().equals(clip.get("mode")) && seconds == (rate == 0 ? 0 : 307200 / rate)
                        && Math.abs(motion.seconds() - seconds) <= seconds * 1e-8, id + " animation " + k);
                }
                var box = bounds(row, id);
                require(Math.abs(model.blocks() - (box.maxY() - box.minY())) <= .0011, id + " height");
                String backend = (String) row.get("backend");
                require(Set.of("ray","mesh","native").contains(backend), id + " backend");
                Set<String> capabilities = new HashSet<>();
                Json.object(row.get("capabilities"), id).forEach((key, value) -> {
                    if (Boolean.TRUE.equals(value)) capabilities.add(key);
                });
                // Older Ray reports set animated for the backend even on the reserved bind pose.
                if(backend.equals("ray")) capabilities.add("supports_animation");
                if(model.clips().isEmpty() || model.clips().equals(List.of("static"))) capabilities.remove("animated");
                if(capabilities.contains("clip_page")) {
                    if(row.containsKey("clip_bank"))
                        require(preview || !Boolean.TRUE.equals(Json.object(row.get("clip_bank"),id).get("preview")),
                            id+" standalone preview page cannot be deployed");
                    var base=(String)row.get("clip_library");
                    double page=number(row.get("clip_page"));
                    require(base!=null && page>=1 && page<=256 && page==Math.rint(page),id+" page index");
                    String key=base+(page==1?"":".p"+(int)page);
                    require(id.equals(key) || backend.equals("native") && id.equals(key+".native"),id+" page ID");
                    String library=id.equals(key)?base:base+".native";
                    var pages=libraries.computeIfAbsent(library,k->new ArrayList<>());
                    // A disposable single-model check can start at any physical page.
                    require((preview && pages.isEmpty() || pages.size()+1==page)
                        && (pages.isEmpty() || details.get(library).backend().equals(backend)),
                        id+" inconsistent clip library");
                    pages.add(id);
                }
                capabilities.remove("bone_source");
                if(row.containsKey("bone_source")) {
                    String key=String.valueOf(row.get("bone_source"));
                    require(key.matches("[0-9a-f]{64}"),id+" bone source fingerprint");
                    boneSources.put(id,key);
                    capabilities.add("bone_source");
                }
                // Text sprites bypass item JSON. World items can share another model's texture.
                String direct="assets/modelcore/textures/item/"+id+".png";
                capabilities.remove("text_image");
                if(files.containsKey(direct) && files.get(direct).equals(assets.get(direct))) capabilities.add("text_image");
                capabilities.remove("menu_thumbnail");
                capabilities.remove("menu_phase");
                String menuFont="assets/modelcore/font/menu/"+id+".json";
                String menuTexture="assets/modelcore/textures/menu/"+id+".png";
                if(files.containsKey(menuFont) && files.containsKey(menuTexture)
                        && files.get(menuFont).equals(assets.get(menuFont))
                        && files.get(menuTexture).equals(assets.get(menuTexture))) capabilities.add("menu_thumbnail");
                capabilities.remove("model_tooltip");
                if (!nativeOnly && "26.3".equals(about.get("client")) && "ray".equals(backend)
                        && "1".equals(String.valueOf(about.get("tooltip")))
                        && capabilities.contains("gui") && capabilities.contains("text_image")
                        && files.containsKey("assets/modelcore/font/space.json")
                        && files.containsKey("assets/modelcore/font/tooltip.json"))
                    capabilities.add("model_tooltip");
                if(capabilities.contains("model_tooltip") && "1".equals(String.valueOf(about.get("menu_phase"))))
                    capabilities.add("menu_phase");
                capabilities.remove("menu_clock");
                if(capabilities.contains("menu_phase") && "1".equals(String.valueOf(about.get("menu_clock")))
                        && "1".equals(String.valueOf(row.get("menu_clock")))) capabilities.add("menu_clock");
                capabilities.remove("menu_orbit");
                if(capabilities.contains("menu_clock") && "1".equals(String.valueOf(row.get("menu_orbit"))))
                    capabilities.add("menu_orbit");
                require(capabilities.contains("native_motion") == rigs.containsKey(id), id + " Native motion capabilities");
                var controls=rigs.containsKey(id)?rigs.get(id).controls():null;
                if(rigs.containsKey(id) && rigs.get(id).runtimeAnimation()!=null) capabilities.add("runtime_animation");
                else require(!capabilities.contains("runtime_animation"),id+" Runtime animation capabilities");
                require(capabilities.contains("runtime_bones")==(controls!=null) &&
                    capabilities.contains("bone_control")==(controls!=null && controls.nodes().stream()
                        .anyMatch(lab.modelcore.compiler.NativeControls.Node::writable)),id+" Native control capabilities");
                require(capabilities.contains("native_frames") == frames.containsKey(id), id + " Native frames capabilities");
                require(capabilities.contains("geometry_lod") == lods.containsKey(id), id + " Native LOD capabilities");
                require(!capabilities.contains("vanilla_world") || "native".equals(backend), id + " vanilla world backend");
                if(capabilities.contains("native_variant")) {
                    String variant=id+".native";
                    int slot=catalog.find(variant);
                    require(backend.equals("ray") && variant.equals(row.get("native_variant")) && slot>=0
                        && "native".equals(Json.object(rows.get(slot),variant).get("backend"))
                        && model.clips().equals(catalog.get(slot).clips())
                        && model.motions().equals(catalog.get(slot).motions()),id+" invalid Native variant");
                }
                var components=lab.modelcore.api.Components.Index.EMPTY;
                capabilities.remove("component_selection");
                if(capabilities.contains("menu_phase") && "1".equals(String.valueOf(about.get("component_selection"))) &&
                        row.containsKey("component_nodes")) {
                    var nodes=new ArrayList<lab.modelcore.api.BoneNode>();
                    var masks=new ArrayList<Integer>();
                    var used=new BitSet();
                    for(var entry:Json.list(row.get("component_nodes"),id)) {
                        var data=Json.list(entry,id);
                        require(data.size()==5 && nodes.size()<65536,id+" component metadata");
                        int mask=(int)number(data.get(4)),parent=(int)number(data.get(3));
                        require(mask>=0 && mask<(1<<22) && (mask==0 || ((mask>>11)>0 && !used.get(mask>>11)
                            && Integer.bitCount(mask&2047)==1)) &&
                            mask==number(data.get(4)) && parent==number(data.get(3)),id+" component mask");
                        masks.add(mask);
                        if(mask!=0) used.set(mask>>11);
                        nodes.add(new lab.modelcore.api.BoneNode((String)data.get(0),(String)data.get(1),(String)data.get(2),parent,false,false));
                    }
                    require(!used.isEmpty(),id+" missing component mask");
                    components=new lab.modelcore.api.Components.Index(nodes,masks);
                    capabilities.add("component_selection");
                    if(row.containsKey("visual_components")) capabilities.add("visual_components");
                }
                capabilities.remove("menu_viewports");
                var viewports=new ArrayList<String>();
                if(capabilities.contains("menu_phase") && "1".equals(String.valueOf(about.get("menu_viewports")))
                        && row.containsKey("menu_viewports")) {
                    for(var name:Json.list(row.get("menu_viewports"),id)) {
                        require(name instanceof String && viewports.size()<16,id+" invalid menu viewport");
                        viewports.add((String)name);
                    }
                    if(!viewports.isEmpty()) capabilities.add("menu_viewports");
                }
                var regions=new LinkedHashMap<String,ModelDetails.MenuRegion>();
                if(!viewports.isEmpty() && row.containsKey("menu_regions")) {
                    var values=Json.list(row.get("menu_regions"),id);
                    require(values.size()==viewports.size(),id+" mismatched menu regions");
                    for(int panel=0;panel<values.size();panel++) {
                        var coords=Json.list(values.get(panel),id);
                        require(coords.size()==4,id+" menu region must have four coordinates");
                        int[] edges=new int[4];
                        for(int n=0;n<4;n++) {
                            double val=number(coords.get(n));
                            require(val==(int)val,id+" region coordinates must be integers");
                            edges[n]=(int)val;
                        }
                        regions.put(viewports.get(panel),new ModelDetails.MenuRegion(edges[0],edges[1],edges[2],edges[3]));
                    }
                }
                var metadata = new ModelDetails(backend, capabilities, box, pack.hash(), "1.0", 5, animationBounds,components,viewports,regions);
                details.put(id, metadata);
                analyses.put(id, analysis(row, model, metadata, rigs.get(id)));
            }
            // Both ZIPs were streamed, hashed and checked above. Native-only has no shader
            // injection step. Keep the validated descriptor for CE, target and GUI checks
            // without unzipping every model and texture into a second, permanent map.
            runtimeModule=nativeOnly ? Module.fromEntries(Map.of(descriptor,manifest))
                : loadModule(module,assets,manifest,budget,preview);
        }
        // The validated receipt covers the pack, module, catalog and report (including
        // server-only motion). Keep just its digest for a constant-time main-thread check.
        libraries.replaceAll((key,value)->List.copyOf(value));
        // A controller can keep a voice on any physical page. Retire all related instances
        // if any page's server-only definition, item layout or mappings changed.
        for(var pages:libraries.values()) {
            if(pages.stream().noneMatch(id->rigs.containsKey(id) && rigs.get(id).runtimeAnimation()!=null)) continue;
            var identity=digest("SHA-256");
            for(var id:pages) {
                require(rigs.containsKey(id) && rigs.get(id).runtimeAnimation()!=null,id+" missing runtime animation page");
                identity.update(versions.get(id).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
            String version=HexFormat.of().formatHex(identity.digest());
            for(var id:pages) versions.put(id,version);
        }
        var build=new Build(catalog,pack,runtimeModule,details,validated,preview?Map.of():rigs,versions,preview?Map.of():frames,
            hash(dir.resolve(PackBuilder.RECEIPT), "SHA-256"), analyses,boneSources,libraries,preview?Map.of():lods);
        build.checkUnchanged(dir);
        return build;
    }

    // Account for the entry arrays, maps and decoded shader strings before allocating any payload.
    // CHECK applies the same admission and module rules without retaining a second copy of the ZIP.
    private static Module loadModule(ZipFile zip,Map<String,String> index,byte[] manifest,
                                     Budget budget,boolean preview) throws IOException {
        long bytes=0;
        for(String path:index.keySet()) {
            budget.check();
            var entry=zip.getEntry(path);
            require(entry!=null && entry.getSize()>0 && entry.getSize()<=128L<<20,path);
            long copies=path.startsWith("modelcore/") || path.endsWith(".fsh") ? 3L : 1L;
            bytes=Math.addExact(bytes,512L+copies*entry.getSize());
        }
        try(var memory=budget.reserve(bytes)) {
            if(preview) {
                Module.validateIndex(manifest,index.keySet());
                return null;
            }
            var entries=new HashMap<String,byte[]>();
            var sha=digest("SHA-256");
            for(var item:index.entrySet()) {
                budget.check();
                String path=item.getKey();
                var entry=zip.getEntry(path);
                byte[] data=new byte[Math.toIntExact(entry.getSize())];
                try(var in=zip.getInputStream(entry)) {
                    for(int offset=0;offset<data.length;) {
                        budget.check();
                        int n=in.read(data,offset,Math.min(65536,data.length-offset));
                        require(n>0,path);
                        sha.update(data,offset,n);
                        offset+=n;
                    }
                    require(in.read()==-1 && item.getValue().equals(HexFormat.of().formatHex(sha.digest())),path);
                }
                entries.put(path,data);
            }
            return Module.fromEntries(entries);
        }
    }

    // Only keep small immutable values after the worker releases the parsed report and encoded tracks.
    private static ModelAnalysis analysis(Map<String,Object> row, Catalog.Model model, ModelDetails details,
                                          NativeRig rig) throws IOException {
        String id = model.id();
        boolean vanilla = details.backend().equals("native");
        var size = Json.list(row.get("size"), id + " texture size");
        require(size.size() == 2, id + " texture size");
        int instances = count(row.get("instances"), id, "instances");
        require(rig == null || instances == rig.groups(), id + " Native group count");
        // Static Native's report counts cubes as instances, even though they share one item.
        int groups = vanilla && rig == null ? 1 : instances;
        var pose = rig == null ? Json.object(row.get("pose"), id + " pose") : row;
        String sampleKey = rig == null ? "samples" : "native_samples";
        String errorKey = rig == null ? "max_error" : "native_track_error";
        OptionalDouble error = OptionalDouble.empty();
        if (pose.containsKey(errorKey)) {
            require(pose.get(errorKey) instanceof Number, id + " " + errorKey);
            error = OptionalDouble.of(number(pose.get(errorKey)));
        }
        require(vanilla || row.get("unit") instanceof Number, id + " unit");
        var warnings = Json.list(row.getOrDefault("warnings", List.of()), id + " warnings");
        var preview = new ArrayList<String>();
        for (int i = 0; i < Math.min(3, warnings.size()); i++) {
            require(warnings.get(i) instanceof String, id + " warning");
            var text = new StringBuilder();
            ((String) warnings.get(i)).codePoints().limit(160)
                .forEach(cp -> text.appendCodePoint(Character.isISOControl(cp) ? ' ' : cp));
            preview.add(text.toString());
        }
        try {
            return new ModelAnalysis(ApiBridge.info(model), details, sourceFile(row.get("file")),
                count(row.get("input_cubes"), id, "input_cubes"),
                count(row.getOrDefault("input_triangles", 0), id, "input_triangles"),
                count(row.get("primitives"), id, "primitives"), count(row.get("bones"), id, "bones"), groups,
                count(size.get(0), id, "width"), count(size.get(1), id, "height"),
                count(pose.get(sampleKey), id, sampleKey), error, vanilla ? 1 : number(row.get("unit")),
                warnings.size(), preview,imports(row,id));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid ModelCore measurements for " + id, e);
        }
    }

    private static Optional<ModelAnalysis.ImportStats> imports(Map<String,Object> row,String id) throws IOException {
        if(!row.containsKey("import")) return Optional.empty();
        var m=Json.object(row.get("import"),id);
        if(!m.containsKey("source_bones")) return Optional.empty();
        var stats=new ModelAnalysis.ImportStats(count(m.get("source_bones"),id,"source_bones"),
            count(m.get("initially_hidden"),id,"initially_hidden"),count(m.get("excluded_elements"),id,"excluded_elements"),
            count(m.get("geometry_roundoff_axes"),id,"geometry_roundoff_axes"),
            count(m.get("geometry_reflected_axes"),id,"geometry_reflected_axes"),
            count(m.get("geometry_thin_cubes"),id,"geometry_thin_cubes"),
            count(m.get("source_clips"),id,"source_clips"),count(m.get("imported_clips"),id,"imported_clips"),
            count(m.get("tracks"),id,"tracks"),count(m.get("bound"),id,"bound"));
        require(stats.unbound()==count(m.get("unbound"),id,"unbound") &&
            stats.initiallyHidden()<=count(row.get("bones"),id,"bones"),id+" inconsistent import totals");
        return Optional.of(stats);
    }

    private static String sourceFile(Object value) {
        if (!(value instanceof String file) || file.length() > 512 || file.contains(":")
            || file.codePoints().anyMatch(Character::isISOControl)) return "";
        String path = file.replace('\\', '/');
        if (path.startsWith("/") || Arrays.asList(path.split("/")).contains("..")) return "";
        return path;
    }

    private static int count(Object value, String id, String field) throws IOException {
        // Json.parse returns Integer for every in-range integer token. Avoid narrowing a Long
        // or rounding a fractional BigDecimal into a valid-looking statistic.
        if (value instanceof Integer n && n >= 0) return n;
        throw new IOException("Invalid ModelCore measurement " + id + " " + field);
    }

    private static ModelDetails.Bounds bounds(Map<String, Object> row, String id) throws IOException {
        var bounds = Json.list(row.get("world_bounds"), id);
        require(bounds.size() == 2, id + " bounds");
        var lo = Json.list(bounds.getFirst(), id);
        var hi = Json.list(bounds.getLast(), id);
        require(lo.size() == 3 && hi.size() == 3, id + " axes");
        return new ModelDetails.Bounds(number(lo.get(0)), number(lo.get(1)), number(lo.get(2)),
            number(hi.get(0)), number(hi.get(1)), number(hi.get(2)));
    }

    private static double number(Object value) { return ((Number) value).doubleValue(); }

    private static Map<String, Object> json(ZipFile file, String name) throws IOException {
        return Json.object(Json.parse(new String(readJson(file,name), java.nio.charset.StandardCharsets.UTF_8)), name);
    }

    private static byte[] readJson(ZipFile file, String name) throws IOException {
        var entry = file.getEntry(name);
        require(entry != null && entry.getSize() >= 0 && entry.getSize() <= 65536, name);
        try (var input = file.getInputStream(entry)) {
            var bytes=input.readNBytes(65537);
            require(bytes.length==entry.getSize(), name);
            return bytes;
        }
    }

    static Map<String,String> verify(ZipFile file) throws IOException {
        return PackBuilder.indexArchive(file);
    }

    /** The caller owns cleanup of the returned backup, only after a successful commit. */
    static Path install(Path staging, Path target, Runnable commit) throws IOException {
        Path root = target.toAbsolutePath().normalize().getParent();
        Path incoming = staging.toAbsolutePath().normalize();
        target = target.toAbsolutePath().normalize();
        require(root != null && root.equals(incoming.getParent()) && !incoming.equals(target)
            && Files.isDirectory(incoming, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(target), "unsafe swap");
        ModelCoreStorage.checkDirectory(root,incoming);
        ModelCoreStorage.checkDirectory(root,target);
        Path backup = root.resolve(".published-backup-" + UUID.randomUUID());
        boolean moved = Files.exists(target);
        if (moved) {
            require(Files.isDirectory(target) && Files.isRegularFile(target.resolve("models.tsv"))
                && Files.isRegularFile(target.resolve(PACK)), "refusing to replace unrelated directory");
            try (var existing = Files.list(target)) {
                require(existing.allMatch(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    && (ARTIFACTS.contains(path.getFileName().toString()) || path.getFileName().toString().equals("build.json"))),
                    "unexpected file in output directory");
            }
            move(target, backup);
        }
        boolean installed = false;
        try {
            move(incoming, target);
            installed = true;
            commit.run();
            return moved ? backup : null;
        } catch (IOException | RuntimeException | Error error) {
            try {
                if (installed) move(target, incoming);
                if (moved) move(backup, target);
            } catch (IOException restore) {
                error.addSuppressed(restore);
            }
            throw error;
        }
    }

    static void deleteTree(Path directory, Path allowedRoot) {
        if (directory == null || !allowedRoot.toAbsolutePath().normalize().equals(directory.toAbsolutePath().normalize().getParent())) return;
        if (Files.notExists(directory)) return;
        try {
            // A Windows junction can be reported as a directory in a no-follow walk.
            // Check the whole tree before deleting anything in it.
            var entries=new ArrayList<Path>();
            Files.walkFileTree(directory,new SimpleFileVisitor<>() {
                @Override public FileVisitResult preVisitDirectory(Path dir,java.nio.file.attribute.BasicFileAttributes attrs)
                        throws IOException {
                    if(attrs.isOther() || attrs.isSymbolicLink()) throw new IOException("Redirected directory "+dir);
                    entries.add(dir);
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path path,java.nio.file.attribute.BasicFileAttributes attrs)
                        throws IOException {
                    if(!attrs.isRegularFile() || attrs.isOther()) throw new IOException("Unexpected entry "+path);
                    entries.add(path);
                    return FileVisitResult.CONTINUE;
                }
            });
            for (Path path : entries.reversed()) Files.deleteIfExists(path);
        } catch (IOException error) {
            System.getLogger("ModelCore").log(System.Logger.Level.WARNING, "Cleanup failed: " + directory, error);
        }
    }

    private static void move(Path source, Path target) throws IOException {
        try { Files.move(source, target, StandardCopyOption.ATOMIC_MOVE); }
        catch (AtomicMoveNotSupportedException error) { Files.move(source, target); }
    }
}

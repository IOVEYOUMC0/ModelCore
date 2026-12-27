package lab.modelcore;

import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.*;
import lab.modelcore.api.ModelDetails;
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
                 Map<String,NativeFrames> frames, String receiptHash) {
        Build(Catalog catalog,PackPublisher.Published pack,Module module,Map<String,ModelDetails> details,
              Map<String,Stamp> validated,Map<String,NativeRig> rigs,Map<String,String> rigVersions) {
            this(catalog,pack,module,details,validated,rigs,rigVersions,Map.of(),null);
        }
        boolean sameArtifacts(Build other) {
            return receiptHash != null && receiptHash.equals(other.receiptHash);
        }
        void checkUnchanged(Path directory) throws IOException {
            require(validated.equals(stamps(directory)), "staging changed after validation");
        }
        Build {
            details=Map.copyOf(details); rigs=Map.copyOf(rigs);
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
                if(Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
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
        require(Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS), dir.toString());
        // Keep the Bukkit-free structural checks identical to CLI `check` before
        // applying the plugin-specific catalog and runtime checks below.
        var validated = stamps(dir);
        require(validated.size() == ARTIFACTS.size() + 1, "unexpected directory contents");
        var checked = PackBuilder.verifyAndIndex(dir,target);
        var pack = new PackPublisher.Published(checked.sha1());
        Catalog catalog = Catalog.strict(dir.resolve("models.tsv"));
        var rows = Json.list(Json.parse(Files.readString(dir.resolve("models-report.json"))), "report");
        require(rows.size() == catalog.size() + catalog.looks() - 1, "report size");
        Map<String, ModelDetails> details = new HashMap<>();
        Map<String,NativeRig> rigs = new HashMap<>();
        Map<String,NativeFrames> frames=new HashMap<>();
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
                var row=Json.object(rows.get(i),"row");
                if(!row.containsKey("native_motion")) continue;
                String id=catalog.get(i).id();
                require("native".equals(row.get("backend")),id+" Native backend");
                var rig=NativeRig.read(row);
                rigs.put(id,rig);
                // ZIP identity alone misses server-only changes to timing, grouping and tracks.
                var identity=digest("SHA-256");
                identity.update(Json.write(row.get("native_motion")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                identity.update(Json.write(row.get("animations")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                if(row.containsKey("native_frames")) {
                    var baked=NativeFrames.read(row,rig);
                    frames.put(id,baked);
                    // Includes the item digest for every clip, checked against both ZIPs in verifyAndIndex.
                    identity.update(Json.write(row.get("native_frames")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    for(int clip=0;clip<baked.clips();clip++) if(baked.frameCount(clip)>0)
                        expectedItems.add(NativeFrames.path(id,clip));
                }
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
                versions.put(id,HexFormat.of().formatHex(identity.digest()));
            }
            for (String path : files.keySet()) {
                if (path.startsWith("assets/modelcore/items/"))
                    require(expectedItems.remove(path.substring("assets/modelcore/items/".length()).replaceFirst("\\.json$", "")), path);
                if (path.startsWith("assets/modelcore/") || (!nativeOnly && path.equals(CORE + "lightmap.fsh")))
                    require(files.get(path).equals(assets.get(path)), path);
                else require(path.equals("pack.mcmeta") || (!nativeOnly && path.matches(CORE + "(text|item|rendertype_outline)\\.[vf]sh")), path);
            }
            require(expectedItems.isEmpty(),"missing item definitions");
            for (String path : assets.keySet())
                require((!nativeOnly && path.startsWith("modelcore/vanilla/")) || path.equals("modelcore/module.json")
                    || assets.get(path).equals(files.get(path)), path);
            for (int i = 0; i < rows.size(); i++) {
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
                // Text sprites bypass item JSON. World items can share another model's texture.
                String direct="assets/modelcore/textures/item/"+id+".png";
                capabilities.remove("text_image");
                if(files.containsKey(direct) && files.get(direct).equals(assets.get(direct))) capabilities.add("text_image");
                require(capabilities.contains("native_motion") == rigs.containsKey(id), id + " Native motion capabilities");
                require(capabilities.contains("native_frames") == frames.containsKey(id), id + " Native frames capabilities");
                require(!capabilities.contains("vanilla_world") || "native".equals(backend), id + " vanilla world backend");
                if(capabilities.contains("native_variant")) {
                    String variant=id+".native";
                    int slot=catalog.find(variant);
                    require(backend.equals("ray") && variant.equals(row.get("native_variant")) && slot>=0
                        && "native".equals(Json.object(rows.get(slot),variant).get("backend"))
                        && model.clips().equals(catalog.get(slot).clips())
                        && model.motions().equals(catalog.get(slot).motions()),id+" invalid Native variant");
                }
                details.put(id, new ModelDetails(backend, capabilities, box, pack.hash(), "1.0", 5, animationBounds));
            }
            // Both ZIPs were streamed, hashed and checked above. Native-only has no shader
            // injection step. Keep the validated descriptor for CE, target and GUI checks
            // without unzipping every model and texture into a second, permanent map.
            runtimeModule=nativeOnly ? Module.fromEntries(Map.of(descriptor,manifest)) : Module.open(dir.resolve(MODULE));
        }
        // The validated receipt covers the pack, module, catalog and report (including
        // server-only motion). Keep just its digest for a constant-time main-thread check.
        var build=new Build(catalog,pack,runtimeModule,details,validated,rigs,versions,frames,
            hash(dir.resolve(PackBuilder.RECEIPT), "SHA-256"));
        build.checkUnchanged(dir);
        return build;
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
            List<Path> entries;
            try (var paths = Files.walk(directory)) {
                entries = paths.sorted(Comparator.reverseOrder()).toList();
            }
            for (Path path : entries) Files.deleteIfExists(path);
        } catch (IOException error) {
            System.getLogger("ModelCore").log(System.Logger.Level.WARNING, "Cleanup failed: " + directory, error);
        }
    }

    private static void move(Path source, Path target) throws IOException {
        try { Files.move(source, target, StandardCopyOption.ATOMIC_MOVE); }
        catch (AtomicMoveNotSupportedException error) { Files.move(source, target); }
    }
}

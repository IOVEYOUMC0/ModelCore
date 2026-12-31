package lab.modelcore.pack;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import lab.modelcore.composer.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.checks.TestWorkspace.V3;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.pack.PackBuilder.*;
import static org.junit.jupiter.api.Assertions.*;

class BlueprintTest {
    @TempDir Path root;

    private Options options(Profile profile) {
        return new Options(2, 900, Duration.ofMinutes(1), 256L << 20, root.resolve("cache"), profile);
    }

    private static void rejects(String diagnostic, Executable action) {
        var error = assertThrows(IllegalArgumentException.class, action);
        assertTrue(error.getMessage().contains(diagnostic), error::getMessage);
    }

    private static Map<String,Object> firstModel(Path output) throws IOException {
        return obj(list(Json.parse(Files.readString(output.resolve(REPORT)))).getFirst());
    }

    @Test void nativeBlockFacesReferenceClientSpritesWithoutCopyingPixels() throws IOException {
        Path rootDir=Files.createDirectories(root.resolve("blueprints"));
        String source="""
            {"format_version":"1.12.0","minecraft:geometry":[{"description":{"identifier":"geometry.wall"},
            "bones":[{"name":"wall","cubes":[{"origin":[0,0,0],"size":[16,16,16],"uv":{
              "south":{"uv":[0,0],"uv_size":[16,16],"material_instance":"minecraft:block/stone_bricks"},
              "up":{"uv":[0,0],"uv_size":[16,16],"uv_rotation":90,"material_instance":"workshop:block/meter"}
            }}]}]}]}
            """;
        Path geo=Files.writeString(rootDir.resolve("wall.geo.json"),source);
        Path ui=Files.writeString(rootDir.resolve("wall.ui.json"),"""
            {"backend":"native","native_block_textures":true}
            """);
        var config=options(Profile.NATIVE_ONLY);
        Path cold=root.resolve("cold"),warm=root.resolve("warm");
        build(root,cold,config,null);
        verify(cold);
        for(String name:List.of(PACK,MODULE)) try(var zip=new ZipFile(cold.resolve(name).toFile())) {
            assertNull(zip.getEntry("assets/modelcore/textures/item/wall.png"));
            var model=zipJson(zip,"assets/modelcore/models/item/wall.json");
            var bindings=sub(model,"textures");
            var faces=sub(obj(rows(model,"elements").getFirst()),"faces");
            assertEquals(2,faces.size());
            assertEquals("minecraft:block/stone_bricks",bindings.get(str(sub(faces,"south"),"texture","").substring(1)));
            assertEquals("workshop:block/meter",bindings.get(str(sub(faces,"up"),"texture","").substring(1)));
            assertEquals(90,integer(sub(faces,"up").get("rotation")));
        }
        assertEquals(1,build(root,warm,config,null).cacheHits());
        assertEquals(-1,Files.mismatch(cold.resolve(PACK),warm.resolve(PACK)));
        int cached=0;
        try(var entries=Files.newDirectoryStream(root.resolve("cache/modelcore-v5"),"*.zip")) {
            for(var path:entries) try(var zip=new ZipFile(path.toFile())) {
                if(zip.getEntry("report.json")==null) continue;
                cached++;
                assertNull(zip.getEntry("image.png"),"A client sprite reference has no local bitmap");
            }
        }
        assertEquals(1,cached);
        var sidecar=Files.writeString(rootDir.resolve("wall.animation.json"),"{\"animations\":{}}");
        rejects("animation sidecar",()->build(root,root.resolve("animated"),config,null));
        Files.delete(sidecar);
        Files.writeString(geo,source.replace("workshop:block/meter","workshop:block/../meter"));
        rejects("block texture",()->build(root,root.resolve("bad"),config,null));
        Files.writeString(ui,"{\"backend\":\"native\",\"native_block_textures\":true,\"native_motion\":true}");
        rejects("static Native",()->build(root,root.resolve("motion"),config,null));
    }

    private Path gecko() throws IOException {
        Path dir = Files.createDirectories(root.resolve("blueprints/water"));
        Files.writeString(dir.resolve("fish.geo.json"), """
            {"format_version":"1.12.0","minecraft:geometry":[{
              "description":{"identifier":"geometry.fish","texture_width":16,"texture_height":16},
              "bones":[{"name":"body","pivot":[0,0,0],"locators":{"socket":[1,2,3]},
                "cubes":[{"origin":[-1,0,-1],"size":[2,3,2],"uv":[0,0]}]}]}]}
            """);
        var strip = new BufferedImage(16, 32, BufferedImage.TYPE_INT_ARGB);
        for (int y=0; y<32; ++y) for (int x=0; x<16; ++x)
            strip.setRGB(x, y, y<16 ? 0xffff0000 : 0xff0000ff);
        assertTrue(ImageIO.write(strip, "png", dir.resolve("fish.png").toFile()));
        return dir;
    }

    @Test void pagedLibrariesPreserveOrderAndJournalEveryFile() throws Exception {
        Path dir=gecko();
        var source=map();
        for(int i=0;i<18;i++) source.put("a%02d".formatted(i),map("animation_length",1,
            "bones",map("body",map("position",List.of(0,i,0)))));
        Files.writeString(dir.resolve("first.json"),json(map("animations",source)));
        var second=Files.writeString(dir.resolve("second.json"),json(map("animations",
            map("a17",map("animation_length",2,"bones",map("body",map("position",List.of(0,99,0))))))));
        var cfg=map("animation_files",List.of("first.json","second.json"),"clip_page_size",16);
        var side=Files.writeString(dir.resolve("fish.ui.json"),json(cfg));
        var options=options(Profile.MIXED);
        rejects("Duplicate clip",()->scan(root,options));
        cfg.put("clip_conflict","last");
        Files.writeString(side,json(cfg));
        assertEquals(List.of("fish","fish.p2"),scan(root,options).stream().map(Model::tag).toList());
        assertEquals(99,pose(root,options,"fish.p2","a17","body",.5).y());
        Path out=root.resolve("out");
        var snapshot=new BuildSnapshot();
        var result=build(root,out,options,null,snapshot,null,true);
        assertEquals(2,result.models().size());
        var rows=list(Json.parse(Files.readString(out.resolve(REPORT))));
        assertEquals(16,rows(obj(rows.getFirst()),"animations").size());
        var last=obj(rows.getLast());
        assertEquals("fish",last.get("clip_library"));
        assertEquals(2,integer(last.get("clip_page")));
        var names=List.of("a16","a17");
        assertEquals(names,prepareBones(root,options,"fish.p2",(String)last.get("bone_source"),List.of("body")).clips());
        var warm=root.resolve("warm");
        assertEquals(2,build(root,warm,options,null).cacheHits());
        assertEquals(-1,Files.mismatch(out.resolve(PACK),warm.resolve(PACK)));
        assertEquals(-1,Files.mismatch(out.resolve(REPORT),warm.resolve(REPORT)));
        verifyMutation(snapshot,options,out,digest(out.resolve(RECEIPT),"SHA-256"),second);
        cfg.put("clip_page_size",17);
        Files.writeString(side,json(cfg));
        rejects("clip_page_size",()->scan(root,options));
    }

    @Test void importsExactGeckoSelectionInOrderAndPreservesVanillaTextureClock() throws Exception {
        Path dir = gecko(), settings = dir.resolve("fish.ui.json");
        var options = options(Profile.NATIVE_ONLY);
        Files.writeString(dir.resolve("fish.animations.json"), """
            {"animations":{
              "idle":{"animation_length":1,"loop":true,"bones":{"body":{"rotation":[0,0,0]}}},
              "foreign":{"animation_length":1,"bones":{"missing_wing":{"rotation":[0,0,90]}}},
              "swim":{"animation_length":1,"loop":true,"bones":{"body":{
                "position":{"0":[0,0,0],"0.5":[0,4,0],"1":[0,0,0]}}}}
            }}
            """);
        Files.writeString(dir.resolve("fish.png.mcmeta"), """
            {"animation":{"frames":[1,{"index":0,"time":3}],"interpolate":true}}
            """);
        Files.writeString(settings, json(map("import_clips", List.of("swim","idle"))));
        var entry = scan(root, options).getFirst();
        assertEquals("fish.animations.json", entry.options().get("animation_file"));
        assertEquals("native", entry.options().get("backend"));
        assertEquals(true, entry.options().get("native_motion"));
        assertEquals(List.of("idle","foreign","swim"), clips(root,options,"fish"));
        assertEquals(List.of("bone:body","locator:socket"), nodes(root, options, "fish"));
        var spot = pose(root, options, "FISH", "", "locator:socket", .5);
        assertTrue(spot.locator());
        assertEquals("swim", spot.clip());
        assertEquals(6, spot.y(), 1e-10);
        Path output = root.resolve("generated");
        var snapshot = new BuildSnapshot();
        assertEquals(List.of("fish"), build(root, output, options, null, snapshot, null, true).models());
        var report = firstModel(output);
        String sourceKey=(String)report.get("bone_source");
        assertTrue(sourceKey.matches("[0-9a-f]{64}"));
        var prepared=prepareBones(root,options,"fish",sourceKey,List.of("locator:socket"));
        assertEquals(List.of("swim","idle"),prepared.clips());
        var values=new double[12];
        prepared.cursor().sample(0,.5,values,new boolean[1]);
        assertEquals(spot.y(),values[7],0);
        Files.writeString(dir.resolve("fish.animations.json")," ",StandardOpenOption.APPEND);
        rejects("sources",()->prepareBones(root,options,"fish",sourceKey,List.of("body")));
        var side=dir.resolve("fish.animations.json");
        var edited=Files.readString(side);
        Files.writeString(side,edited.substring(0,edited.length()-1));
        assertEquals(List.of("swim","idle"), rows(report,"animations").stream().map(c->obj(c).get("name")).toList());
        assertTrue(rows(report,"warnings").stream().anyMatch(w -> w.toString().contains("import_clips selected 2 of 3")
            && w.toString().contains("foreign")));
        assertEquals(List.of("d"), report.get("animated_textures"));
        for (String name : List.of(PACK, MODULE)) try (var zip = new ZipFile(output.resolve(name).toFile())) {
            String png = "assets/modelcore/textures/item/fish.png";
            try (var meta = zip.getInputStream(zip.getEntry(png+".mcmeta"));
                 var pixels = zip.getInputStream(zip.getEntry(png))) {
                var timing = sub(obj(Json.parse(new String(meta.readAllBytes(), UTF_8))),"animation");
                assertEquals(true, timing.get("interpolate"));
                assertEquals(List.of(1,map("index",0,"time",3)), timing.get("frames"));
                var image = ImageIO.read(pixels);
                assertEquals(0xffff0000, image.getRGB(0,0));
                assertEquals(0xff0000ff, image.getRGB(0,16));
            }
        }
        String receipt = digest(output.resolve(RECEIPT), "SHA-256");
        for (String name : List.of("fish.png","fish.png.mcmeta","fish.animations.json"))
            verifyMutation(snapshot, options, output, receipt, dir.resolve(name));
        Files.writeString(settings, json(map("import_clips", List.of("swim","foreign"))));
        rejects("missing_wing", () -> build(root, root.resolve("rejected"), options, null));
        for (var invalid : List.of(List.of("Swim"), List.of("swim","swim"), List.of("static"))) {
            Files.writeString(settings, json(map("import_clips", invalid)));
            rejects("import clip", () -> nodes(root, options, "fish"));
        }
        Files.delete(settings);
        rejects("missing_wing", () -> nodes(root, options, "fish"));
        Files.writeString(dir.resolve("fish.animation.json"), "{}");
        rejects("Ambiguous animation sidecars", () -> scan(root, options));
    }

    @Test void neverRenderRemainsHiddenInSourceQueriesAndBlocksAttachments() throws Exception {
        var options=options(Profile.MIXED);
        var dir=gecko();
        var source=dir.resolve("fish.geo.json");
        var geometry=obj(Json.parse(Files.readString(source)));
        var bones=rows(obj(rows(geometry,"minecraft:geometry").getFirst()),"bones");
        bones.add(map("name","tip","parent","secret"));
        bones.add(map("name","secret","neverRender",true));
        Files.writeString(source,Json.write(geometry));
        for(String node:List.of("secret","tip"))
            assertFalse(pose(root,options,"fish","static",node,0).visible());
        assertTrue(pose(root,options,"fish","static","body",0).visible());
        Files.copy(V3.resolve("examples/lantern.bbmodel"),dir.resolve("light.bbmodel"));
        Files.writeString(dir.resolve("fish.ui.json"),json(map("attach",List.of(
            map("to","tip","file","light.bbmodel","animation","static")))));
        rejects("neverRender",()->nodes(root,options,"fish"));
    }

    @Test void largeJournalStillRejectsChangesToSharedDependencies() throws Exception {
        var journal=new BuildSnapshot();
        var budget=new lab.modelcore.compiler.Budget(Duration.ofSeconds(10),32L<<20);
        try(var input=new lab.modelcore.compiler.Inputs(root,budget)) {
            for(int i=0;i<8200;i++) input.dependencies.put("texture"+i,"-");
            input.dependencies.put("zzz.png","before");
            journal.record(input);
            input.dependencies.clear();
            input.dependencies.put("zzz.png","after");
            rejects("changed between models",()->journal.record(input));
        }
    }

    @Test void selectedBlockbenchPreviewKeepsPairAndIgnoresUnrelatedBrokenPayload() throws Exception {
        var options = options(Profile.MIXED);
        Path dir = Files.createDirectories(root.resolve("blueprints/models"));
        var bb = obj(Json.parse(Files.readString(V3.resolve("examples/manta.bbmodel"))));
        rows(bb,"animations").add(map("name","other","animators",map("unknown_arm",map("type","bone"))));
        Files.writeString(dir.resolve("ray.bbmodel"), Json.write(bb));
        Path settings = dir.resolve("ray.ui.json");
        Files.writeString(settings, json(map("import_clips",List.of("idle"),"native_variant","motion")));
        Files.writeString(dir.resolve("broken.bbmodel"), "not json");
        assertEquals(List.of("broken","ray","ray.native"),
            scan(root, options).stream().map(Model::tag).toList());
        Path preview = root.resolve("preview");
        var result = build(root, preview, options, null, null, "RAY.NATIVE", true);
        assertEquals(List.of("ray","ray.native"), result.models());
        assertEquals(34, firstModel(preview).get("input_cubes"));
        var primary=(String)firstModel(preview).get("bone_source");
        var variant=(String)obj(list(Json.parse(Files.readString(preview.resolve(REPORT)))).get(1)).get("bone_source");
        assertNotEquals(primary,variant);
        assertEquals(List.of("idle"),prepareBones(root,options,"ray.native",variant,List.of("bone#0")).clips());
        rejects("sources",()->prepareBones(root,options,"ray",variant,List.of("bone#0")));
        assertTrue(rows(firstModel(preview),"warnings").stream().anyMatch(w -> w.toString().contains("other")));
        // Source diagnostics version the cached report, never the sampler identity.
        Path repeated = root.resolve("cached-preview");
        assertEquals(2, build(root, repeated, options, null, null, "RAY.NATIVE", true).cacheHits());
        assertEquals(-1, Files.mismatch(preview.resolve(REPORT), repeated.resolve(REPORT)));
        assertEquals(List.of("idle"),prepareBones(root,options,"ray",
            (String)firstModel(repeated).get("bone_source"),List.of("bone#0")).clips());
        rejects("snapshot", () -> build(root, root.resolve("bad"), options, null, new BuildSnapshot(), "ray", true));
        Files.writeString(settings, json(map("import_clips", List.of("other"))));
        rejects("unknown_arm", () -> nodes(root, options, "ray"));
        Files.writeString(settings, json(map("import_clips", List.of("idle"), "animation", "idle")));
        rejects("import_clips", () -> scan(root, options));
    }

    @Test void selectedAnimationImportFiltersUnreferencedBlockbenchTracks() throws Exception {
        var options = options(Profile.MIXED);
        Path dir = Files.createDirectories(root.resolve("blueprints/selective"));
        var bb = obj(Json.parse(Files.readString(V3.resolve("examples/manta.bbmodel"))));
        rows(bb,"animations").add(map("name","broken_track","animators",
            map("missing-bone",map("type","bone","keyframes",List.of(
                map("channel","rotation","time",0,"data_points",List.of(map("x",0,"y",0,"z",0))))))));
        Files.writeString(dir.resolve("selective.bbmodel"), Json.write(bb));
        Files.writeString(dir.resolve("selective.ui.json"), json(map(
            "animation_import","selected", "animation","idle")));
        var entry=scan(root,options).stream().filter(m->m.tag().equals("selective")).findFirst().orElseThrow();
        assertEquals("selected",entry.options().get("animation_import"));
        assertDoesNotThrow(() -> nodes(root,options,"selective"));
        var result=build(root,root.resolve("selective-out"),options,null,null,"selective",true);
        assertEquals(List.of("selective"),result.models());
        var report=firstModel(root.resolve("selective-out"));
        assertTrue(rows(report,"animations").stream().anyMatch(v->"idle".equals(obj(v).get("name"))));
        assertFalse(rows(report,"animations").stream().anyMatch(v->"broken_track".equals(obj(v).get("name"))));
    }

    @Test void duplicateIdsUnsafeOverridesAndAttachmentTraversalAreRejected() throws Exception {
        var options = options(Profile.MIXED);
        Path a = Files.createDirectories(root.resolve("blueprints/a"));
        Path b = Files.createDirectories(root.resolve("blueprints/b"));
        Files.copy(V3.resolve("examples/manta.bbmodel"), a.resolve("pet.bbmodel"));
        Files.copy(V3.resolve("examples/lantern.bbmodel"), b.resolve("pet.bbmodel"));
        rejects("duplicate id", () -> scan(root, options));
        Path settings = b.resolve("pet.ui.json");
        for(String invalid:List.of(".","..","pet.","pet..part")) {
            Files.writeString(settings,json(map("id",invalid)));
            rejects("invalid or duplicate id",()->scan(root,options));
        }
        Files.writeString(settings, json(map("id","lamp")));
        assertEquals(List.of("pet","lamp"), scan(root, options).stream().map(Model::tag).toList());
        Files.writeString(settings, json(map("file","../a/pet.bbmodel")));
        rejects("file is determined", () -> scan(root, options));
        Files.writeString(settings, json(map("standalone",false,"id","lamp")));
        rejects("attachment-only", () -> scan(root, options));
        Files.writeString(settings, json(map("standalone",false)));
        Files.writeString(a.resolve("pet.ui.json"), json(map("attach", List.of(
            map("to","body","file","../b/pet.bbmodel")))));
        rejects("Path escapes model", () -> nodes(root, options, "pet"));
        Files.writeString(a.resolve("unsupported.ajmodel"), "{}");
        rejects(".ajmodel", () -> scan(root, options));
    }

    @Test void externalPngFallbackTracksMissingCandidatesAndNeverOpensParents() throws Exception {
        var options=options(Profile.MIXED);
        Path dir=Files.createDirectories(root.resolve("blueprints/creatures"));
        Path file=dir.resolve("pet.bbmodel");
        var doc=obj(Json.parse(Files.readString(V3.resolve("examples/manta.bbmodel"))));
        var texture=obj(rows(doc,"textures").getFirst());
        byte[] png=Base64.getDecoder().decode(str(texture,"source","").split(",",2)[1]);
        Files.write(dir.resolve("local.png"),png);
        texture.put("relative_path","missing.png");
        texture.put("path","C:/editor/old.png");
        texture.put("source","local.png");
        Files.writeString(file,Json.write(doc));
        var snapshot=new BuildSnapshot();
        Path output=root.resolve("output");
        build(root,output,options,null,snapshot,null,true);
        assertTrue(rows(firstModel(output),"warnings").stream().anyMatch(w->w.toString().contains("via source: local.png")));
        var receipt=digest(output.resolve(RECEIPT),"SHA-256");
        assertTrue(snapshot.matches(root,output,options,receipt,true));
        Files.write(dir.resolve("manta.png"),png);
        assertFalse(snapshot.matches(root,output,options,receipt,true));
        texture.put("relative_path","../local.png");
        Files.write(dir.getParent().resolve("local.png"),new byte[]{1});
        Files.writeString(file,Json.write(doc));
        rejects("Path escapes model",()->nodes(root,options,"pet"));
        sub(doc,"meta").put("format_version","4.9");
        Files.writeString(file,Json.write(doc));
        assertFalse(nodes(root,options,"pet").isEmpty());
    }

    @Test void snapshotsCoverAttachmentsAbsentSidecarsManifestsAndAllPublishedFiles() throws Exception {
        var options = options(Profile.MIXED);
        Path dir = gecko(), child = dir.resolve("light.bbmodel"), parent = dir.resolve("fish.ui.json");
        Files.copy(V3.resolve("examples/lantern.bbmodel"), child);
        Files.writeString(dir.resolve("light.ui.json"), json(map("standalone",false)));
        Files.writeString(parent, json(map("attach",List.of(
            map("name","lamp","file","light.bbmodel","to","socket","animation","static")))));
        Path pet = dir.resolve("manta.bbmodel");
        Files.copy(V3.resolve("examples/manta.bbmodel"), pet);
        Path outfit = Files.createDirectories(root.resolve("fashion/aurora"));
        for (String name : List.of("manifest.json","aurora.bbmodel"))
            Files.copy(Path.of("fashion/aurora", name), outfit.resolve(name));
        assertTrue(nodes(root, options, "fish").contains("bone:lamp/bracket"));
        Path cold = root.resolve("cold"), hot = root.resolve("hot");
        var snapshot = new BuildSnapshot();
        var first = build(root, cold, options, null, null, null, true);
        var next = build(root, hot, options, null, snapshot, null, true);
        assertEquals(List.of("fish","manta"), first.models());
        assertEquals(39, firstModel(cold).get("input_cubes"));
        assertEquals(1, next.outfits());
        assertEquals(0, first.cacheHits());
        assertEquals(2, next.cacheHits());
        String receipt = digest(hot.resolve(RECEIPT), "SHA-256");
        assertTrue(snapshot.matches(root, hot, options, receipt, true));
        assertFalse(snapshot.matches(root, hot, options, "old-receipt", true));
        assertFalse(snapshot.matches(root, hot, options(Profile.NATIVE_ONLY), receipt, true));
        var outputs = new ArrayList<>(ARTIFACTS);
        outputs.add(RECEIPT);
        for (String file : outputs) {
            assertEquals(-1L, Files.mismatch(cold.resolve(file), hot.resolve(file)), file);
            verifyMutation(snapshot, options, hot, receipt, hot.resolve(file));
        }
        for (Path source : List.of(child, pet, dir.resolve("fish.geo.json"), outfit.resolve("aurora.bbmodel")))
            verifyMutation(snapshot, options, hot, receipt, source);
        for (Path extra : List.of(dir.resolve("extra.bbmodel"), dir.resolve("fish.animation.json"),
                dir.resolve("fish.png.mcmeta"), dir.resolve("light.animation.json"), dir.resolve("light.animations.json"),
                hot.resolve("unexpected"))) {
            Files.writeString(extra, "{}");
            assertFalse(snapshot.matches(root, hot, options, receipt, true), extra.toString());
            Files.delete(extra);
            assertTrue(snapshot.matches(root, hot, options, receipt, true));
        }
        for (Path file : List.of(parent, pet, dir.resolve("fish.png"), outfit.resolve("manifest.json"), hot.resolve(PACK))) {
            var saved = Files.readAllBytes(file);
            Files.delete(file);
            assertFalse(snapshot.matches(root, hot, options, receipt, true), file.toString());
            Files.write(file, saved);
            assertTrue(snapshot.matches(root, hot, options, receipt, true));
        }
        Files.writeString(outfit.resolve("manifest.json"), " ", StandardOpenOption.APPEND);
        assertFalse(snapshot.matches(root, hot, options, receipt, true));
    }

    private void verifyMutation(BuildSnapshot snapshot, Options options, Path output, String receipt,
                                Path file) throws IOException {
        var time = Files.getLastModifiedTime(file);
        byte[] bytes = Files.readAllBytes(file);
        int at = bytes.length / 2;
        bytes[at] ^= 1;
        Files.write(file, bytes);
        Files.setLastModifiedTime(file, time);
        assertFalse(snapshot.matches(root, output, options, receipt, true), file.toString());
        bytes[at] ^= 1;
        Files.write(file, bytes);
        assertTrue(snapshot.matches(root, output, options, receipt, true));
    }
}

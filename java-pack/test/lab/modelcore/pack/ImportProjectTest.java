package lab.modelcore.pack;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.checks.TestWorkspace.V3;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class ImportProjectTest {
    @TempDir Path root;
    private static final PackBuilder.Options OPTIONS=PackBuilder.Options.defaults();

    private ImportProject.Policy policy(String json) throws IOException {
        var file=root.resolve("policy.json");
        Files.writeString(file,json);
        return ImportProject.Policy.read(file);
    }
    private ModelImporter.Entry entry(String id,String key,boolean enabled,boolean authorized,
                                      Map<String,ModelImporter.Asset> files) {
        return new ModelImporter.Entry(id,key,"Sample","mob",enabled,authorized,files,map(),List.of());
    }
    private static Map<String,ModelImporter.Asset> example() {
        return Map.of("model.bbmodel",()->Files.newInputStream(V3.resolve("examples/manta.bbmodel")));
    }

    @Test void authorizationPrecedesOpeningAssetsAndOnlyAnExplicitAllowListImports() throws Exception {
        var forbidden=Map.<String,ModelImporter.Asset>of("model.bbmodel",()->fail("Unauthorized asset opened"));
        ModelImporter importer=sink->{
            sink.accept(entry("test:active","active",true,true,example()));
            sink.accept(entry("test:disabled","off",false,true,forbidden));
            sink.accept(entry("test:restricted","private",true,false,forbidden));
            sink.accept(entry("test:denied","denied",true,true,forbidden));
            sink.accept(entry("disabled:otherwise","otherwise",true,true,forbidden));
            sink.accept(entry("test:unlisted","unlisted",true,true,forbidden));
        };
        assertThrows(IllegalArgumentException.class,()->policy("{}"));
        var rules=policy("""
            {"allow":["test:active","test:disabled","test:restricted","test:denied","disabled:otherwise"],
             "deny":["test:denied"],"disabled_namespaces":["DISABLED"]}
            """);
        var out=root.resolve("out");
        var result=ImportProject.write(importer,rules,out,null,OPTIONS);
        assertEquals(1,result.models());
        assertEquals(5,result.excluded());
        assertEquals("active",PackBuilder.scan(out,OPTIONS).getFirst().tag());
        assertTrue(PackBuilder.nodes(out,OPTIONS,"active").contains("bone:body"));
        assertThrows(IllegalArgumentException.class,()->ImportProject.write(importer,rules,out,null,OPTIONS));
    }

    @Test void stableIdReservesSpaceForPagesAndNativeAndFingerprintsDetectChanges() throws Exception {
        var rules=policy("{\"allow\":[\"*\"]}");
        String longKey="project_"+"full_length_".repeat(8);
        String id=ImportProject.stableId(longKey);
        assertEquals(64,(id+".p256.native").length());
        assertNotEquals(id,ImportProject.stableId(longKey+"b"));
        var first=root.resolve("first");
        var second=root.resolve("second");
        ModelImporter single=sink->sink.accept(entry("x",longKey,true,true,example()));
        assertEquals(1,ImportProject.write(single,rules,first,null,OPTIONS).added());
        assertEquals(1,ImportProject.write(single,rules,second,first,OPTIONS).unchanged());
        assertEquals(-1,Files.mismatch(first.resolve(ImportProject.INDEX),second.resolve(ImportProject.INDEX)));
        var modified=policy("""
            {"allow":["*"],"overrides":{"x":{"native_variant":"motion","yaw":90}}}
            """);
        var third=root.resolve("third");
        var changed=ImportProject.write(single,modified,third,second,OPTIONS);
        assertEquals(1,changed.changed());
        assertEquals(2,changed.catalogEntries());
        assertEquals(List.of(id,id+".native"),PackBuilder.scan(third,OPTIONS).stream().map(PackBuilder.Model::tag).toList());
        ModelImporter replacement=sink->sink.accept(entry("y","another",true,true,example()));
        var next=ImportProject.write(replacement,rules,root.resolve("next"),third,OPTIONS);
        assertEquals(1,next.removed());
        assertEquals(1,next.added());
    }

    @Test void fileAndAnimationChangesAreDetectedWithContentHashes() throws Exception {
        var rules=policy("{\"allow\":[\"*\"]}");
        Files.copy(V3.resolve("examples/manta.bbmodel"),root.resolve("pet.bbmodel"));
        var side=root.resolve("walk.json");
        Files.writeString(side,"""
            {"animations":{"play":{"bones":{"body":{"rotation":[0,0,1]}}}}}
            """);
        Files.writeString(root.resolve("manifest.json"),"""
            [{"model_id":"pet:one","file":"pet.bbmodel","key":"pet",
              "assets":{"walk.json":"walk.json"},"options":{"animation_files":["walk.json"]}}]
            """);
        var source=new ManifestImporter(root,"manifest.json");
        Path first=root.resolve("one"),second=root.resolve("two");
        ImportProject.write(source,rules,first,null,OPTIONS);
        assertEquals(List.of("play"),PackBuilder.clips(first,OPTIONS,"pet"));
        assertTrue(PackBuilder.nodes(first,OPTIONS,"pet").contains("bone:body"));
        Files.writeString(side,Files.readString(side).replace("0,0,1","0,0,2"));
        assertEquals(1,ImportProject.write(source,rules,second,first,OPTIONS).changed());
        assertNotEquals(-1,Files.mismatch(first.resolve(ImportProject.INDEX),second.resolve(ImportProject.INDEX)));
    }

    @Test void bedrockGeometryAndPngSidecarsUseTheStandardCompiler() throws Exception {
        Files.writeString(root.resolve("box.geo.json"),"""
            {"format_version":"1.12.0","minecraft:geometry":[{
              "description":{"identifier":"geometry.box","texture_width":16,"texture_height":16},
              "bones":[{"name":"body","pivot":[0,0,0],"cubes":[{"origin":[0,0,0],"size":[1,2,3],"uv":[0,0]}]}]}]}
            """);
        var strip=new java.awt.image.BufferedImage(16,32,java.awt.image.BufferedImage.TYPE_INT_ARGB);
        assertTrue(javax.imageio.ImageIO.write(strip,"png",root.resolve("strip.png").toFile()));
        Files.writeString(root.resolve("strip.png.mcmeta"),"{\"animation\":{\"frametime\":3}}");
        Files.writeString(root.resolve("models.json"),"""
            [{"model_id":"box","file":"box.geo.json",
              "assets":{"model.png":"strip.png","model.png.mcmeta":"strip.png.mcmeta"}}]
            """);
        Path out=root.resolve("bedrock");
        ImportProject.write(new ManifestImporter(root,"models.json"),policy("{\"allow\":[\"box\"]}"),out,null,OPTIONS);
        assertTrue(PackBuilder.nodes(out,OPTIONS,"box").contains("bone:body"));
        assertEquals(-1,Files.mismatch(root.resolve("strip.png.mcmeta"),
            out.resolve("blueprints/model-box/model.png.mcmeta")));
    }

    @Test void manifestAdapterKeepsSelfVisibilityAliasesAndAppliedPackDisables() throws Exception {
        Files.createDirectories(root.resolve("models"));
        Files.createDirectories(root.resolve("runtime/gecko"));
        Files.copy(V3.resolve("examples/manta.bbmodel"),root.resolve("models/pet.bbmodel"));
        Files.writeString(root.resolve("runtime/disabled-model-packs.txt"),"hidden\n");
        Files.writeString(root.resolve("runtime/tlm_models.json"),"""
            [{"model_id":"x:a","kind":"mob","key":"pet","display_name":"P","gecko":true,
              "hidden_bones":["body","child"],"self_hidden_bones":["body"],
              "bone_aliases":{"main":"body"},"procedural_animations":["never.js"],
              "render_entity_scale":0.65,"render_item_scale":1.2},
             {"model_id":"hidden:b","kind":"mob","key":"missing"}]
            """);
        Files.writeString(root.resolve("runtime/gecko/pet.json"),"""
            {"animations":{"play":{"bones":{"main":{"position":[0,1,0]}}}}}
            """);
        var out=root.resolve("out");
        var result=ImportProject.write(new MaidTalesImporter(root),policy("{\"allow\":[\"*\"]}"),out,null,OPTIONS);
        assertEquals(1,result.warnings());
        assertEquals(1,result.excluded());
        var row=PackBuilder.scan(out,OPTIONS).getFirst().options();
        assertEquals(List.of("body"),rows(row,"initially_hidden"));
        assertEquals("body",sub(row,"bone_aliases").get("main"));
        assertEquals(.65,get(sub(row,"world"),"scale",0));
        assertEquals(1.2,get(row,"scale",0));
        assertFalse(PackBuilder.pose(out,OPTIONS,"pet","play","body",0).visible());
        assertTrue(Files.readString(out.resolve(ImportProject.INDEX)).contains("not executed"));
    }

    @Test void invalidPathsDuplicatesAndCancellationLeaveNoPartialProject() throws Exception {
        var rules=policy("{\"allow\":[\"*\"]}");
        var out=root.resolve("out");
        for(String path:List.of("../escape.png","/absolute.json","bad\\file.png","model.ui.json","x.bbmodel","device:bad.png")) {
            var files=new LinkedHashMap<>(example());
            files.put(path,()->new ByteArrayInputStream(new byte[]{1}));
            assertThrows(IllegalArgumentException.class,()->ImportProject.write(
                sink->sink.accept(entry("id","id",true,true,files)),rules,out,null,OPTIONS));
        }
        for(var next:List.of(entry("id","other",true,true,example()),entry("other","ID",true,true,example())))
            assertThrows(IllegalArgumentException.class,()->ImportProject.write(sink->{
                sink.accept(entry("id","id",true,true,example())); sink.accept(next);
            },rules,out,null,OPTIONS));
        assertThrows(CancellationException.class,()->ImportProject.write(sink->{
            sink.accept(entry("id","id",true,true,example())); throw new CancellationException();
        },rules,out,null,OPTIONS));
        Files.writeString(root.resolve("models.json"),"""
            [{"model_id":"malformed","file":"../outside.bbmodel"}]
            """);
        assertThrows(IllegalArgumentException.class,()->ImportProject.write(
            new ManifestImporter(root,"models.json"),rules,out,null,OPTIONS));
        try(var files=Files.list(root)) {
            assertEquals(Set.of("models.json","policy.json"),
                new HashSet<>(files.map(p->p.getFileName().toString()).toList()));
        }
    }
}

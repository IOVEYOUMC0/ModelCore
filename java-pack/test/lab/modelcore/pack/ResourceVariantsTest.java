package lab.modelcore.pack;

import lab.modelcore.compiler.*;
import lab.modelcore.composer.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import javax.imageio.ImageIO;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class ResourceVariantsTest {
    @TempDir Path root;
    private static final String DOC="""
        {"templates":{"fixture:base":{"file":"parts/worker.geo.json","backend":"native","native_motion":true,
          "animation_file":"shared.animation.json","animation":"idle","texture":"base.png",
          "required_bones":["/body/right_arm/grip"],"world":{"origin":[0,0,0],"scale":1.0}}},
        "models":{
          "demo:one":{"extends":"fixture:base","texture":"one.png","world":{"origin":null}},
          "demo:two":{"extends":"fixture:base","references":{"animation_file":"demo:one"}},
          "other:one":{"extends":"demo:two","world":{"origin":[1,2,3]}}}}
        """;
    private void setup() throws Exception {
        var parts=Files.createDirectory(root.resolve("parts"));
        var example=Path.of("examples/roles/blueprints/workers");
        for(var ext:List.of(".geo.json",".animation.json",".png"))
            Files.copy(example.resolve("maid_a"+ext),parts.resolve((ext.startsWith(".geo")?"worker":ext.equals(".png")?"base":"shared")+ext));
        Files.copy(parts.resolve("base.png"),parts.resolve("one.png"));
        Files.writeString(root.resolve(ResourceVariants.FILE),DOC);
    }
    private PackBuilder.Options options() {
        return new PackBuilder.Options(1,900,Duration.ofSeconds(60),256L<<20,root.resolve("cache"),PackBuilder.Profile.NATIVE_ONLY);
    }
    @Test void graphsAndInheritedOverridesAreIsolated() throws Exception {
        setup();
        var rows=PackBuilder.scan(root,options());
        assertEquals(List.of("demo__one","demo__two","other__one"),rows.stream().map(PackBuilder.Model::tag).toList());
        assertFalse(sub(rows.get(0).options(),"world").containsKey("origin"));
        assertEquals(List.of(0,0,0),sub(rows.get(1).options(),"world").get("origin"));
        assertEquals(List.of(1,2,3),sub(rows.get(2).options(),"world").get("origin"));
        var result=ResourceInspection.inspect(root,options(),"",true);
        assertEquals(true,result.get("ok"),result::toString);
        assertEquals(List.of("demo:one","demo:two","other:one"),sub(result,"dependents").get("curves:parts/shared.animation.json"));
        assertTrue(rows(sub(result,"dependencies"),"demo:two").contains("demo:one"));
        assertEquals(List.of("demo:one"),sub(result,"dependents").get("material:parts/one.png"));
        assertEquals(true,sub(obj(rows(result,"models").getFirst()),"cull").get("enabled"));
    }
    @Test void variantsReuseOnlyCompatibleStagesAndPreservePublishedOutput() throws Exception {
        setup();
        var cold=root.resolve("published");
        var result=PackBuilder.build(root,cold,options(),null);
        assertEquals(0,result.cacheHits());
        var hot=root.resolve("hot");
        assertEquals(3,PackBuilder.build(root,hot,options(),null).cacheHits());
        for(var name:PackBuilder.ARTIFACTS) assertEquals(-1,Files.mismatch(cold.resolve(name),hot.resolve(name)));
        var skin=root.resolve("parts/one.png");
        var image=ImageIO.read(skin.toFile());
        image.setRGB(0,0,image.getRGB(0,0)^0x00ff00);
        ImageIO.write(image,"png",skin.toFile());
        assertEquals(2,PackBuilder.build(root,root.resolve("skin"),options(),null).cacheHits());
        var animation=root.resolve("parts/shared.animation.json");
        var parsed=obj(Json.parse(Files.readString(animation)));
        sub(sub(parsed,"animations"),"idle").put("animation_length",1.25);
        Files.writeString(animation,json(parsed));
        var budget=new Budget(Duration.ofSeconds(60),256L<<20);
        for(var row:PackBuilder.scan(root,options())) {
            try(var inputs=new Inputs(root,budget)) {
                var reader=new ModelReader(inputs,inputs.local(inputs.root,row.file()),row.options());
                var scene=reader.load(new ModelCache(options().cache(),budget));
                assertTrue(reader.geometryHit());
                assertEquals(1.25,scene.clips.get("idle").length);
            }
        }
        assertEquals(0,PackBuilder.build(root,root.resolve("animation"),options(),null).cacheHits());
        Files.delete(animation);
        assertThrows(java.io.IOException.class,()->PackBuilder.build(root,root.resolve("missing"),options(),null));
        PackBuilder.verify(cold);
        var check=ResourceInspection.inspect(root,options(),"demo:two",false);
        assertEquals(false,check.get("ok"));
        assertEquals("demo:two",obj(rows(check,"diagnostics").getFirst()).get("key"));
    }
    @Test void brokenGraphAndSkeletonGiveExactLocations() throws Exception {
        setup();
        for(var failure:List.of(DOC.replace("\"extends\":\"fixture:base\",\"texture\"","\"extends\":\"other:one\",\"texture\""),
                DOC.replace("\"references\":{\"animation_file\":\"demo:one\"}","\"references\":{\"animation_file\":\"demo:missing\"}"))) {
            Files.writeString(root.resolve(ResourceVariants.FILE),failure);
            var e=assertThrows(IllegalArgumentException.class,()->PackBuilder.scan(root,options()));
            assertTrue(e.getMessage().contains("demo:two") && e.getMessage().contains(ResourceVariants.FILE),e::getMessage);
        }
        Files.writeString(root.resolve(ResourceVariants.FILE),DOC.replace("/body/right_arm/grip","/body/other/grip"));
        var report=ResourceInspection.inspect(root,options(),"",false);
        assertEquals(3,rows(report,"diagnostics").size());
        assertTrue(report.toString().contains("/body/other/grip"));
    }
}

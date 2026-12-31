package lab.modelcore.compiler;

import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import lab.modelcore.composer.Json;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class VisualComponentsTest {
    @TempDir Path root;
    final Budget budget=new Budget(Duration.ofSeconds(45),256L<<20);
    Map<String,Object> document;
    List<Object> cubes;
    @BeforeEach void prepare() throws Exception {
        var path=Path.of("examples/machine-plugin/src/main/resources/modelcore/models");
        for(var ext:List.of(".animation.json",".png")) Files.copy(path.resolve("crusher"+ext),root.resolve("crusher"+ext));
        document=obj(Json.parse(Files.readString(path.resolve("crusher.geo.json"))));
        var bone=obj(rows(obj(rows(document,"minecraft:geometry").getFirst()),"bones").getFirst());
        cubes=list(bone.get("cubes"));
        for(int i=0;i<cubes.size();i++) {
            var c=obj(cubes.get(i));
            c.put("name",i<2?"ambiguous":"bolt"+i);
            c.put("uuid","source-"+i);
            c.put("modelcore_tags",i>=4?List.of("vents"):List.of());
        }
    }
    Map<String,Object> compile(Map<String,Object> parts,List<?> groups) throws Exception {
        Files.writeString(root.resolve("crusher.geo.json"),Json.compact(document));
        var options=map("id","crusher","animations","all","backend","ray","component_selection",true,
            "visual_components",parts,"component_groups",groups,"menu_viewports",List.of(map("id","fit")));
        try(var in=new Inputs(root,budget)) {
            var scene=new ModelReader(in,in.local(root,"crusher.geo.json"),options).load();
            return new RayTile(scene,options,budget).compile("crusher").report();
        }
    }
    @Test void sameMotionAndTextureWithStableLeafIdsAcrossReorder() throws Exception {
        var labels=map("front",List.of("uuid:source-0"),"guard",List.of("path:case/bolt2"),"vents",List.of("tag:vents"));
        var before=compile(map(),List.of());
        var after=compile(labels,List.of());
        assertEquals(before.get("bones"),after.get("bones"));
        assertEquals(before.get("primitives"),after.get("primitives"));
        assertEquals(before.get("motion_groups"),after.get("motion_groups"));
        assertEquals(3,sub(after,"visual_components").size());
        assertEquals(List.of("uuid:source-0"),sub(after,"visual_components").get("@front"));
        Collections.reverse(cubes);
        var reordered=compile(labels,List.of());
        assertEquals(after.get("component_nodes"),reordered.get("component_nodes"));
    }
    @Test void partitionLimitAndActionableImportErrors() throws Exception {
        for(var selector:List.of("name:ambiguous","uuid:removed","tag:missing")) {
            var problem=assertThrows(IllegalArgumentException.class,
                ()->compile(map("part",List.of(selector)),List.of()));
            assertTrue(problem.getMessage().contains(selector),problem.getMessage());
        }
        assertThrows(IllegalArgumentException.class,()->compile(map("one",List.of("uuid:source-1"),
            "two",List.of("uuid:source-1")),List.of()));
        var groups=new ArrayList<List<String>>();
        var labels=map();
        groups.add(List.of("case")); groups.add(List.of("lamp")); groups.add(List.of("gear"));
        for(int i=0;i<8;i++) {
            var row=new LinkedHashMap<>(obj(cubes.getFirst()));
            row.put("uuid","added-"+i);
            cubes.add(row);
            labels.put("extra"+i,List.of("uuid:added-"+i));
            groups.add(List.of("@extra"+i));
        }
        assertEquals(11,groups.size());
        var nodes=rows(compile(labels,groups),"component_nodes");
        assertEquals(1024,integer(list(nodes.getLast()).get(4))&2047);
        groups.add(List.of("invalid"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->compile(labels,groups)).getMessage().contains("11"));
    }
    @Test void materialPaintIsLocalAndPreservesAlphaAndLightFloor() throws Exception {
        Files.writeString(root.resolve("crusher.geo.json"),Json.compact(document));
        var options=map("id","crusher","backend","ray","animations","all","native_variant","motion",
            "component_selection",true,"visual_components",map("lens",List.of("uuid:source-0")),
            "material_overrides",List.of(map("targets",List.of("uuid:source-0","name:bolt2"),
                "emission",13,"color","#ffbb22")));
        try(var in=new Inputs(root,budget)) {
            var scene=new ModelReader(in,in.local(root,"crusher.geo.json"),options).load();
            assertEquals(2,scene.textures.size());
            var old=scene.textures.getFirst().pixels();
            var paint=scene.textures.getLast().pixels();
            for(int y=0;y<old.getHeight();y++) for(int x=0;x<old.getWidth();x++) {
                assertEquals(old.getRGB(x,y)>>>24,paint.getRGB(x,y)>>>24);
                assertEquals(0xffbb22,paint.getRGB(x,y)&0xffffff);
            }
            assertEquals(13,scene.nativeLights.get(0).level());
            assertFalse(scene.boxes.get(1).glow());
            for(int i=0;i<3;i++) for(var face:scene.boxes.get(i).faces())
                if(face!=null) assertEquals(i==1?0:1,face.image());
            assertEquals(List.of("uuid:source-0"),sub(new RayTile(scene,options,budget).compile("crusher")
                .report(),"visual_components").get("@lens"));
        }
    }
    @Test void rejectsMissingOverlappingOrInvalidOverrides() throws Exception {
        Files.writeString(root.resolve("crusher.geo.json"),Json.compact(document));
        for(var row:List.of(map("targets",List.of("name:ambiguous"),"emission",15),
                map("targets",List.of("uuid:gone"),"color","#ffbb22"),
                map("targets",List.of("name:bolt2"),"emission",16),
                map("targets",List.of("name:bolt2","uuid:source-2"),"emission",0),
                map("targets",List.of("name:bolt2"),"color","#gggggg"))) {
            try(var in=new Inputs(root,budget)) {
                var options=map("id","crusher","backend","native","material_overrides",List.of(row));
                var reader=new ModelReader(in,in.local(root,"crusher.geo.json"),options);
                assertTrue(assertThrows(IllegalArgumentException.class,reader::load).getMessage().contains("material_overrides"));
            }
        }
    }
}

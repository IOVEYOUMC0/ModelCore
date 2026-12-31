package lab.modelcore.compiler;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

/** The importer can skip a broken source action. The separate diagnostic must still bind it. */
class SelectedImportTest {
    @TempDir Path dir;
    private final Budget budget=new Budget(Duration.ofSeconds(30),128L<<20);

    @BeforeEach void texture() throws Exception {
        var image=new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB);
        assertTrue(ImageIO.write(image,"png",dir.resolve("test.png").toFile()));
    }

    private Path source(boolean gecko,String stem,int count,boolean broken) throws Exception {
        var clips=map();
        for(int i=0;i<count;i++) {
            String name=i==0?"idle":i==1?"walk":i==2?"attack":"a"+i;
            String bone=broken && i==2?"missing_arm":"body";
            if(gecko) clips.put(name,map("animation_length",1,"loop",true,
                "bones",map(bone,map("position",List.of(0,i+1,0)))));
            else {
                var key=map("channel","position","time",0,"data_points",List.of(map("y",i+1)));
                clips.put(name,map("name",name,"loop","loop","length",1,
                    "animators",map(bone,map("type","bone","keyframes",List.of(key)))));
            }
        }
        if(gecko) {
            Files.writeString(dir.resolve(stem+".animation.json"),json(map("animations",clips)));
            var body=map("name","body","pivot",List.of(0,0,0),"cubes",List.of(
                map("origin",List.of(0,0,0),"size",List.of(2,2,2),"uv",List.of(0,0))));
            return Files.writeString(dir.resolve(stem+".geo.json"),json(map("minecraft:geometry",List.of(
                map("description",map("identifier","geometry.test"),"bones",List.of(body))))));
        }
        var part=map("uuid","part","from",List.of(0,0,0),"to",List.of(2,2,2),
            "faces",map("north",map("texture",0,"uv",List.of(0,0,1,1))));
        var body=map("uuid","body","name","body","children",List.of("part"));
        return Files.writeString(dir.resolve(stem+".bbmodel"),json(map(
            "meta",map("format_version","5.0"),"textures",List.of(map("path","test.png")),
            "elements",List.of(part),"outliner",List.of(body),"animations",List.copyOf(clips.values()))));
    }

    private Scene read(Path path,Map<String,Object> options) throws Exception {
        try(var inputs=new Inputs(dir,budget)) { return new ModelReader(inputs,inputs.local(dir,path.getFileName().toString()),options).load(); }
    }
    private Map<String,Object> diagnose(Path path,Map<String,Object> options) throws Exception {
        try(var inputs=new Inputs(dir,budget)) { return new ModelReader(inputs,inputs.local(dir,path.getFileName().toString()),options).diagnoseAnimations(); }
    }

    @Test void strictAndSelectedInspectDifferentTracksButDiagnosticsAlwaysFindTheFault() throws Exception {
        for(boolean gecko:List.of(false,true)) {
            Path file=source(gecko,gecko?"test":"embedded",120,true);
            assertThrows(IllegalArgumentException.class,()->read(file,map("animation","idle")));
            var cfg=map("id","fixture","animation_import","selected","animation",List.of("unknown","idle","attack"));
            var scene=read(file,cfg);
            assertEquals(List.of("idle"),scene.bindings.stream().map(b->b.get("clip")).toList());
            var report=scene.importReport(cfg,1);
            assertEquals(119,report.get("skipped_count"));
            assertEquals(1,report.get("parsed_count"));
            assertTrue(rows(report,"skipped").contains("attack"));
            var diag=diagnose(file,cfg);
            assertEquals(120,diag.get("parsed_count"));
            assertEquals(List.of("attack"),diag.get("failed"));
            var attack=rows(diag,"actions").stream().map(Data::obj)
                .filter(r->"attack".equals(r.get("clip"))).findFirst().orElseThrow();
            assertEquals("unreferenced",attack.get("skip_reason"));
            assertEquals(List.of("missing_arm"),attack.get("missing_bones"));
            assertEquals(false,attack.get("selectable"));
            assertEquals(false,attack.get("backend_compiled"));
            cfg.put("animations",List.of("walk"));
            var parsed=read(file,cfg);
            assertEquals(List.of("idle","walk"),List.copyOf(parsed.clips.keySet()));
            assertEquals(2,parsed.bindings.size());
            assertEquals(118,parsed.importReport(cfg,2).get("skipped_count"));
            cfg.put("animation",List.of("attack","idle"));
            var bad=assertThrows(IllegalArgumentException.class,()->read(file,cfg));
            assertTrue(bad.getMessage().contains("attack") && bad.getMessage().contains("missing_arm"),bad::getMessage);
            cfg.put("animation","idle");
            cfg.put("blend",List.of(map("animation","attack")));
            var dep=assertThrows(IllegalArgumentException.class,()->read(file,cfg));
            for(var key:List.of("fixture","idle -> blend[0] -> attack","missing_arm",gecko?"test.animation.json":"embedded.bbmodel"))
                assertTrue(dep.getMessage().contains(key),dep::getMessage);
            cfg.remove("blend");
            cfg.put("animations","all");
            assertThrows(IllegalArgumentException.class,()->read(file,cfg));
            var overflow=diagnose(file,cfg);
            assertFalse(rows(overflow,"selection_issues").isEmpty());
            assertEquals(List.of("attack"),overflow.get("failed"));
        }
    }

    @Test void selectedComposesTheSamePoseAndRejectsUnresolvedVisibilityAndAmbiguity() throws Exception {
        for(boolean gecko:List.of(false,true)) {
            var file=source(gecko,gecko?"test":"embedded",4,false);
            var options=map("animation","idle","layers",List.of("walk"),"animations",List.of(
                map("animation","attack","blend",List.of(map("animation","a3","weight",.25)))));
            var strict=read(file,options);
            options.put("animation_import","selected");
            var selected=read(file,options);
            var meta=selected.importReport(options,2);
            assertEquals(List.of("walk","a3"),meta.get("dependencies"));
            assertEquals(List.of("idle","attack"),meta.get("selected"));
            for(var name:List.of("idle","attack"))
                assertEquals(ModelPose.sample(strict,options,name,"body",.5).y(),
                    ModelPose.sample(selected,options,name,"body",.5).y(),1e-10);
            options.put("visibility",map("walk",map("unknown",map("0.5",false))));
            assertThrows(IllegalArgumentException.class,()->read(file,options));
        }
        var amb=map("animation","idle");
        assertThrows(IllegalArgumentException.class,()->new AnimationPlan(Set.of("foo.idle","bar.idle"),amb,true));
        assertThrows(java.io.FileNotFoundException.class,()->read(dir.resolve("test.geo.json"),
            map("animation_file","absent.json","animation_import","selected","animation","idle")));
    }

    @Test void nestedAttachmentsHaveIndependentNamespacesAndFailureChains() throws Exception {
        var main=source(false,"root",3,true);
        source(false,"child",3,true);
        source(false,"leaf",3,true);
        var leaf=map("file","leaf.bbmodel","name","tip","to","body","animation","walk");
        var child=map("file","child.bbmodel","name","glove","to","body","animation","idle","attach",List.of(leaf));
        var opts=map("id","fixture","animation_import","selected","animation","idle","attach",List.of(child));
        var scene=read(main,opts);
        assertEquals(1,scene.clips.size());
        assertEquals(1,scene.attachments.size());
        assertEquals(4,ModelPose.sample(scene,opts,"idle","glove/tip/body",.5).y(),1e-10);
        leaf.put("animation","attack");
        var failure=assertThrows(IllegalArgumentException.class,()->read(main,opts));
        for(String key:List.of("fixture","child.bbmodel","leaf.bbmodel","attack","missing_arm"))
            assertTrue(failure.getMessage().contains(key),failure::getMessage);
        leaf.put("file","root.bbmodel");
        var cycle=assertThrows(IllegalArgumentException.class,()->read(main,opts));
        assertTrue(cycle.getMessage().contains("cycle"),cycle::getMessage);
    }
}

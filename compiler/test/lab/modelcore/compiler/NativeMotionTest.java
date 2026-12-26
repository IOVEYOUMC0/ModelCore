package lab.modelcore.compiler;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static lab.modelcore.compiler.Data.*;

class NativeMotionTest {
    final Budget budget=new Budget(Duration.ofSeconds(45),128L<<20);
    final NativeMotion.Policy policy=NativeMotion.Policy.defaults();

    private Scene scene() {
        var scene=new Scene();
        for(int i=0;i<3;i++) {
            String name="b"+i;
            scene.bones.add(new Scene.Bone(name,name,-1,new double[3],new double[3]));
            scene.boxes.add(new Scene.Box(i,new double[3],new double[]{1,1,1},
                Affine.rotation(new double[3],new double[3]),new Scene.Face[6],false));
        }
        return scene;
    }
    private static Map<String,Object> path(double offset) {
        return map("position",map("0",List.of(offset,0,0),"1",List.of(offset+2,0,0)));
    }
    @Test void relativeMotionAcrossClipsAndLod() {
        var scene=scene();
        Animation.gecko(scene,map("animations",map(
            "idle",map("animation_length",1,"bones",map("b0",path(0),"b1",path(4))),
            "other",map("animation_length",1,"bones",map("b0",path(0),"b1",path(5))))),map());
        var plan=NativeMotion.plan(scene,map(),policy,budget);
        assertEquals(2,plan.groups().size());
        assertEquals(List.of(0,1),plan.groups().getFirst().cubes());
        assertEquals(20,plan.updatesPerSecond(10,2));
        assertEquals(10,plan.updatesPerSecond(48,2));
        assertEquals(0,plan.updatesPerSecond(49,2));
        var all=NativeMotion.plan(scene,map("animations","all"),new NativeMotion.Policy(2,7,48),budget);
        assertEquals(3,all.groups().size());
        assertFalse(all.withinLimit());
        assertEquals(3,all.policy().ticks(0));
        assertEquals(0,budget.reserved());
    }
    @Test void narrowVisibilityAndReflections() {
        var s=scene();
        Animation.gecko(s,map("animations",map("idle",map("animation_length",1,"bones",map()))),map());
        Animation.visibility(s,map("visibility",map("idle",map("b1",map("0",true,"0.100001",false,"0.100002",true)))));
        assertEquals(2,NativeMotion.plan(s,map(),policy,budget).groups().size());
        Animation.gecko(s,map("animations",map("mirror",map("animation_length",1,
            "bones",map("b1",map("scale",List.of(-1,1,1)))))),map());
        assertThrows(IllegalArgumentException.class,()->NativeMotion.plan(s,map("animation","mirror"),policy,budget));
        assertEquals(0,budget.reserved());
    }
    @Test void realModels() throws Exception {
        for(String file:List.of("examples/lantern.bbmodel","examples/manta.bbmodel","pack/courier.json")) {
            try(var inputs=new Inputs(Path.of("."),budget)) {
                var scene=new ModelReader(inputs,inputs.local(inputs.root,file),map()).load();
                if(file.equals("pack/courier.json")) {
                    var failure=assertThrows(IllegalArgumentException.class,()->NativeMotion.plan(scene,map(),policy,budget));
                    assertTrue(failure.getMessage().contains("emissive"));
                    continue;
                }
                var result=NativeMotion.plan(scene,map(),policy,budget);
                assertEquals(file.contains("lantern")?3:10,result.groups().size());
                assertEquals(scene.boxes.size(),result.groups().stream().mapToInt(g->g.cubes().size()).sum());
                System.out.printf(Locale.ROOT,"%s %d cubes, %d groups, %.0f updates/s, %d probes%n",
                    file,scene.boxes.size(),result.groups().size(),result.updatesPerSecond(10,1),result.samples());
            }
        }
    }
}

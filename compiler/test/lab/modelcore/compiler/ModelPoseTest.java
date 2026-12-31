package lab.modelcore.compiler;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.compiler.ModelPose.*;
import static org.junit.jupiter.api.Assertions.*;

class ModelPoseTest {
    private static Scene skeleton() {
        var scene=new Scene();
        scene.bones.add(new Scene.Bone("a","body",-1,new double[]{1,2,3},new double[]{0,0,90}));
        scene.bones.add(new Scene.Bone("b","hand",0,new double[]{3,2,3},new double[3]));
        scene.locators.add(new Scene.Locator("tool",1,new double[]{4,2,3},new double[]{0,0,90}));
        return scene;
    }

    private static Map<String,Object> frame(String channel,double time,Object value) {
        return map("channel",channel,"time",time,"data_points",List.of(value));
    }

    private static Map<String,Object> clip(String name,String mode,Object... frames) {
        return map("name",name,"length",1,"loop",mode,"animators",map("a",map("keyframes",List.of(frames))));
    }

    @Test void exactIdleWinsAndReservedNamesCannotSilentlyBecomeABindPose() {
        var scene=skeleton();
        Animation.blockbench(scene,List.of(clip("other.idle","loop"),clip("idle","loop"),
            clip("static","loop",frame("position",0,map("x",4)))),map(),false,Set.of());
        assertEquals("idle",sample(scene,map(),null,"body",0).clip());
        assertThrows(IllegalArgumentException.class,()->Animation.select(scene,map("animations","all")));
        assertEquals(0,Animation.select(scene,map("animation","static")).getFirst().length);
    }

    @Test void transformsPivotAndLocatorAxesIncludingSingularScaleAndInheritedVisibility() {
        var scene=skeleton();
        Animation.blockbench(scene,List.of(clip("walk","loop",
            frame("position",0,map("x",0)),frame("position",1,map("x",2)),
            frame("scale",0,List.of(2,-1,0)))),map(),false,Set.of());
        Animation.visibility(scene,map("visibility",map("walk",map("body",map("0",true,".5",false)))));
        var hand=sample(scene,map(),null,"hand",.5);
        assertEquals("walk",hand.clip());
        assertFalse(hand.locator());
        assertFalse(hand.visible());
        assertEquals(2,hand.x(),1e-12);
        assertEquals(6,hand.y(),1e-12);
        assertEquals(3,hand.z(),1e-12);
        var tool=sample(scene,map(),"walk","locator:tool",.5);
        assertTrue(tool.locator());
        assertFalse(tool.visible());
        assertArrayEquals(new double[]{1,0,0,2, 0,-2,0,8, 0,0,0,3},
            tool.matrix().stream().mapToDouble(Double::doubleValue).toArray(),1e-12);
        assertTrue(sample(scene,map(),"walk","tool",Math.nextDown(.5)).visible());
        assertThrows(UnsupportedOperationException.class,()->tool.matrix().set(0,2d));
    }

    @Test void respectsConfiguredLayersAndClipBoundariesWithoutLeakingIntoOtherSourceActions() {
        var scene=skeleton();
        var start=frame("position",0,map("x",0));
        var end=frame("position",1,map("x",4));
        Animation.blockbench(scene,List.of(clip("once","once",start,end),clip("walk","loop",start,end),
            clip("lift","hold",frame("position",0,map("x",10)))),map(),false,Set.of());
        var options=map("animation","walk","blend",List.of(map("animation","lift","weight",.5)),
            "animations",List.of(map("animation","lift","layers",List.of("walk"))));
        var loop=sample(scene,options,"","a",1.25);
        assertEquals("walk",loop.clip());
        assertEquals(.25,loop.seconds());
        assertEquals(7,loop.x(),1e-12);
        assertEquals(10,sample(scene,options,"walk","body",1).x(),1e-12);
        assertEquals(15,sample(scene,options,"lift","body",2).x(),1e-12);
        assertEquals(5,sample(scene,options,"once","body",2).x(),1e-12);
        var rest=sample(scene,options,"static","body",500);
        assertEquals(0,rest.seconds());
        assertEquals(1,rest.x(),1e-12);
        assertTrue(scene.warnings.isEmpty());
    }

    @Test void samplesMountedMotionWithoutAppendingSelectionWarningsToTheSource() {
        var scene=skeleton();
        Animation.blockbench(scene,List.of(clip("walk","loop")),map(),false,Set.of());
        var child=new Scene();
        child.bones.add(new Scene.Bone("a","grip",-1,new double[3],new double[3]));
        var gesture=clip("gesture","loop",frame("position",0,map("x",4)));
        gesture.put("length",.75); // deliberately does not divide the parent period
        Animation.blockbench(child,List.of(gesture),map(),false,Set.of());
        scene.attachments.add(new Scene.Attachment(1,.5,Animation.select(child,map()).getFirst()));
        var first=sample(scene,map(),"walk","tool",.5);
        assertEquals(1,first.x(),1e-12);
        assertEquals(7,first.y(),1e-12);
        assertEquals(first,sample(scene,map(),"walk","tool",.5));
        assertTrue(scene.warnings.isEmpty());
        Animation.select(scene,map());
        assertTrue(scene.warnings.stream().anyMatch(s->s.contains("Attachment cycle")));
    }

    @Test void sharedCurvesPreserveLayerTimingWeightsAndDistinctAttachmentTargets() {
        var scene=skeleton();
        scene.bones.add(new Scene.Bone("tool","tool2",0,new double[3],new double[3]));
        var start=frame("position",0,map("x",0));
        var end=frame("position",1,map("x",4));
        Animation.blockbench(scene,List.of(clip("walk","loop",start,end),clip("idle","loop")),map(),false,Set.of());
        var action=Animation.select(scene,map("animation","walk")).getFirst();
        scene.attachments.add(new Scene.Attachment(1,.5,action));
        scene.attachments.add(new Scene.Attachment(2,2,action));
        var blend=List.of(map("animation","walk","weight",.5),map("animation","walk","offset",.25,"weight",.25));
        var options=map("animation","walk","blend",blend,
            "animations",List.of(map("animation","idle","blend",blend)));
        var names=List.of("hand","tool2");
        var prepared=prepare(scene,options,names);
        var cursor=prepared.cursor();
        double[] matrices=new double[24];
        for(int k=0;k<2;k++) for(double t:new double[]{0,.25,.9,1}) {
            cursor.sample(k,t,matrices,new boolean[2]);
            for(int node=0;node<2;node++) {
                var full=sample(scene,options,prepared.clips().get(k),names.get(node),t);
                for(int i=0;i<12;i++) assertEquals(full.matrix().get(i),matrices[node*12+i],0);
            }
        }
    }

    @Test void disambiguatesNamesAndRejectsInvalidQueries() {
        var scene=skeleton();
        scene.bones.add(new Scene.Bone("c","hand",0,new double[3],new double[3]));
        scene.locators.add(new Scene.Locator("body",0,new double[3],new double[3]));
        scene.locators.add(new Scene.Locator("tool",0,new double[3],new double[3]));
        var labels=nodes(scene);
        assertEquals(List.of("bone:body","bone:b","bone:c","locator#0","locator:body","locator#2"),labels);
        for(String label:labels)
            assertEquals(label,sample(scene,map(),null,label,0).node());
        for(String bad:List.of("hand","bone:hand","body","tool","locator:tool","bone#3","locator#-1","unknown",""))
            assertThrows(IllegalArgumentException.class,()->sample(scene,map(),null,bad,0));
        assertThrows(IllegalArgumentException.class,()->sample(scene,map(),"unknown","b",0));
        for(double bad:new double[]{-1,Double.NaN,Double.POSITIVE_INFINITY})
            assertThrows(IllegalArgumentException.class,()->sample(scene,map(),null,"b",bad));
        var budget=new Budget(Duration.ofSeconds(1),16L<<20);
        try(var ignored=budget.enter()) {
            budget.cancel();
            assertThrows(CancellationException.class,()->sample(scene,map(),null,"b",0));
        }
    }

    @Test void projectionPreservesGlobalRotationBlendsMountedCurvesAndVisibility() throws Exception {
        var scene=skeleton();
        scene.bones.add(new Scene.Bone("unrelated","unused",0,new double[3],new double[3]));
        scene.bones.add(new Scene.Bone("mount","mount",1,new double[]{4,2,3},new double[]{10,20,30}));
        scene.bones.add(new Scene.Bone("tip","tip",3,new double[]{5,2,3},new double[3]));
        var walk=clip("walk","loop",frame("position",0,map("x","3*math.sin(q.anim_time*360)")),
            frame("scale",0,List.of(-1,2,1)));
        sub(walk,"animators").put("unrelated",map("keyframes",List.of(frame("rotation",0,map("y",23)))));
        Animation.blockbench(scene,List.of(walk,clip("turn","hold",frame("rotation",0,map("z",60)))),
            map(),false,Set.of());
        Animation.visibility(scene,map("visibility",map("walk",map("hand",map("0",true,".5",false)))));
        var child=skeleton();
        var curve=frame("rotation",0,List.of(30,60,10));
        var gesture=clip("gesture","loop",curve,frame("rotation",1,List.of(80,5,-30)));
        sub(sub(gesture,"animators"),"a").putAll(map("rotation_global",true,"quaternion_interpolation",true));
        Animation.blockbench(child,List.of(gesture),map(),false,Set.of());
        scene.attachments.add(new Scene.Attachment(4,.5,Animation.select(child,map()).getFirst()));
        var options=map("animation","walk","animations","all","blend",List.of(map("animation","turn","weight",.4)));
        var names=List.of("bone:tip","locator:tool","hand");
        var prepared=prepare(scene,options,names);
        assertEquals(4,prepared.activeBones());
        assertEquals(List.of("walk","turn"),prepared.clips());
        var cursor=prepared.cursor();
        double[] matrices=new double[36];
        boolean[] visible=new boolean[3];
        for(int clip=0;clip<2;clip++) for(double t:new double[]{0,.12,Math.nextDown(.5),.5,.98,1}) {
            cursor.sample(clip,t,matrices,visible);
            for(int k=0;k<names.size();k++) {
                var full=sample(scene,options,prepared.clips().get(clip),names.get(k),t);
                assertEquals(full.visible(),visible[k]);
                for(int i=0;i<12;i++) assertEquals(full.matrix().get(i),matrices[k*12+i],0);
            }
        }
        var saved=matrices.clone();
        scene.bones.getFirst().rotation()[2]=0;
        scene.bones.clear();
        scene.clips.clear();
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var futures=new ArrayList<java.util.concurrent.Future<double[]>>();
            for(int i=0;i<8;i++) futures.add(pool.submit(()->{
                var copy=new double[36];
                prepared.cursor().sample(1,1,copy,new boolean[3]);
                return copy;
            }));
            for(var f:futures) assertArrayEquals(saved,f.get());
        }
        assertThrows(IllegalArgumentException.class,()->cursor.sample(0,Double.NaN,matrices,visible));
        assertThrows(IllegalArgumentException.class,()->cursor.sample(2,0,matrices,visible));
        assertThrows(IllegalArgumentException.class,()->cursor.sample(0,0,new double[35],visible));
        assertThrows(IllegalArgumentException.class,()->prepare(skeleton(),map(),List.of("a","body")));
        assertThrows(IllegalArgumentException.class,()->prepare(skeleton(),map(),List.of()));
    }
}

package lab.modelcore.compiler;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static lab.modelcore.checks.TestWorkspace.V3;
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
    @Test void rigidLeavesKeepAllCornersAndEverySelectedClip() {
        var s=new Scene();
        var identity=Affine.rotation(new double[3],new double[3]);
        for(int i=0;i<1700;i++) {
            String name="b"+i;
            s.bones.add(new Scene.Bone(name,name,i==0?-1:i<3?i-1:2,
                new double[]{1,2,-1},new double[]{i%15,12,6}));
            if(i>=2) s.boxes.add(new Scene.Box(i,new double[]{2,1,i%7},new double[]{1,.2,2},
                identity,new Scene.Face[6],false));
        }
        Animation.gecko(s,map("animations",map(
            "turn",map("animation_length",.5,"bones",map("b0",map("scale",1,"rotation",
                map("0",List.of(0,-30,0),"0.5",List.of(0,30,0))))),
            "lift",map("animation_length",1,"bones",map("b3",path(0))))),map());
        var options=map("animation","turn","animations","all");
        var clips=Animation.select(s,options);
        var folded=NativeMotion.fold(s,clips,budget);
        assertArrayEquals(new int[]{0,1,2,3},folded.active());
        assertEquals(1698,folded.scene().boxes.size());
        var full=new Animation.Pose(s);
        var reduced=new Animation.Pose(folded.scene(),folded.active());
        for(var clip:clips) for(double t:new double[]{0,.317,clip.length}) {
            clip.pose(s,t,full);
            clip.pose(folded.scene(),t,reduced);
            for(int i=0;i<s.boxes.size();i++) {
                var a=s.boxes.get(i);
                var b=folded.scene().boxes.get(i);
                assertEquals(i+2,a.bone());
                assertSame(a.faces(),b.faces());
                var before=new Geometry(a,full.matrix,a.bone()*12);
                var after=new Geometry(b,reduced.matrix,b.bone()*12);
                for(int j=0;j<3;j++) for(int k=0;k<8;k++)
                    assertEquals(before.corner(j,k),after.corner(j,k),1e-11);
            }
        }
        var plan=NativeMotion.plan(s,options,policy,budget);
        assertEquals(2,plan.groups().size());
        assertEquals(s.boxes.size(),plan.groups().stream().mapToInt(g->g.cubes().size()).sum());
        assertEquals(1698,plan.groups().stream().flatMap(g->g.bones().stream()).distinct().count());
        assertEquals(0,budget.reserved());
        Animation.gecko(s,map("animations",map("stretch",map("animation_length",1,
            "bones",map("b0",map("scale",List.of(1,2,1)))))),map());
        var scaled=map("animation","stretch");
        assertNull(NativeMotion.fold(s,Animation.select(s,scaled),budget).active());
        assertThrows(IllegalArgumentException.class,()->NativeMotion.plan(s,scaled,policy,budget));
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
    @Test void placeholdersAndExplicitRuntimeQueries() {
        var source=map("variable_placeholders","degrees=180; a=1.25; script=math.sin(1)",
            "animation_variable_placeholders","degrees=180");
        var params=sub(ModelReader.withPlaceholders(source,map("molang",map("a",5))),"molang");
        assertEquals(180,Molang.compile("degrees",params).at(0));
        assertEquals(5,Molang.compile("a",params).at(0));
        assertThrows(IllegalArgumentException.class,()->Molang.compile("script",params));
        assertThrows(IllegalArgumentException.class,()->Molang.compile("query.yaw_speed",params));
        assertEquals(.25,Molang.compile("q.yaw_speed",map("query.yaw_speed",.25)).at(0));
        source.put("animation_variable_placeholders","degrees=90");
        assertThrows(IllegalArgumentException.class,()->ModelReader.withPlaceholders(source,map()));
    }

    @Test void emptyAnimatorOfExplicitlyHiddenGroup() {
        var s=scene();
        var hidden=map("name","b1","type","bone","rotation_global",false);
        var clip=map("name","idle","length",1,"animators",map("hidden",hidden));
        Animation.blockbench(s,List.of(clip),map(),false,Set.of("hidden"));
        assertTrue(s.warnings.stream().anyMatch(x->x.contains("Empty animator") && x.contains("b1")));
        hidden.put("keyframes",List.of(map("channel","rotation","time",0,"data_points",List.of(map("x",90)))));
        var error=assertThrows(IllegalArgumentException.class,
            ()->Animation.blockbench(scene(),List.of(clip),map(),false,Set.of("hidden")));
        assertTrue(error.getMessage().contains("hidden or non-exported"));
        var unknown=map("name","idle","length",1,"animators",map("missing",map("type","bone")));
        assertThrows(IllegalArgumentException.class,()->Animation.blockbench(scene(),List.of(unknown),map(),false,Set.of()));
    }

    @Test void fingerprintAndGeometricTolerance() {
        var s=scene();
        var channels=map();
        for(int i=0;i<512;i++) {
            String name="b"+i;
            if(i>=3) {
                s.bones.add(new Scene.Bone(name,name,-1,new double[3],new double[3]));
                s.boxes.add(new Scene.Box(i,new double[3],new double[]{1,1,1},
                    Affine.rotation(new double[3],new double[3]),new Scene.Face[6],false));
            }
            // Interleaved classes, with two almost identical trajectories crossing a hash boundary.
            double end=i%64+(i>=64?.00001:0);
            channels.put(name,map("position",map("0",List.of(0,0,0),"1",List.of(end,0,0))));
        }
        Animation.gecko(s,map("animations",map("idle",map("animation_length",1,"bones",channels))),map());
        assertEquals(128,NativeMotion.plan(s,map(),policy,budget).groups().size());
        var plan=NativeMotion.plan(s,map("native_group_error",.001),policy,budget);
        assertEquals(64,plan.groups().size());
        assertEquals(512,plan.groups().stream().mapToInt(g->g.cubes().size()).sum());
        assertThrows(IllegalArgumentException.class,()->NativeMotion.plan(s,map("native_group_error",.051),policy,budget));
        double[] a=Affine.rotation(new double[3],new double[3]);
        double[] b=Affine.rotation(new double[3],new double[]{0,0,.01});
        assertTrue(NativeMotion.matches(a,0,b,0,new double[]{-1,-1,-1,1,1,1},.001));
        assertFalse(NativeMotion.matches(a,0,b,0,new double[]{-1,-1,-1,100,1,1},.001));
        assertEquals(0,budget.reserved());
    }

    @Test void rotationSweepEnclosesInteriorArc() {
        var s=scene();
        s.boxes.set(0,new Scene.Box(0,new double[]{0,32,0},new double[]{.5,.5,.5},
            Affine.rotation(new double[3],new double[3]),new Scene.Face[6],false));
        var keys=map("0",List.of(0,0,-15),".05",List.of(0,0,45));
        Animation.gecko(s,map("animations",map("swing",map("animation_length",.1,
            "bones",map("b0",map("rotation",keys))))),map());
        var report=map();
        NativeRig.bake(s,map(),budget,report);
        var limits=rows(report,"motion_bounds");
        var min=vec(limits.getFirst(),3);
        var max=vec(limits.getLast(),3);
        var rig=NativeRig.read(report);
        float[] value=new float[10];
        for(int i=0;i<=1000;i++) {
            rig.pose(0,0,i/1000.,value);
            double angle=2*Math.atan2(value[5],value[6]);
            for(int j=0;j<4;j++) {
                double x=((j&1)-.5)/16,y=(32+(j>>1)-.5)/16;
                // Account for the bind pose and Gecko rotation convention.
                double a=angle+Math.copySign(Math.toRadians(15),-rotationSign(rig));
                double px=x*Math.cos(a)-y*Math.sin(a)+value[0],py=x*Math.sin(a)+y*Math.cos(a)+value[1];
                assertTrue(px>=min[0] && px<=max[0] && py>=min[1] && py<=max[1]);
            }
        }
        assertTrue(max[1]>=32.5/16);
    }

    private static double rotationSign(NativeRig rig) {
        float[] q=new float[10];
        rig.pose(0,0,.5,q);
        return q[5];
    }

    @Test void proceduralAliasingAndClipChanges() {
        var s=scene();
        var wave=map("position",List.of("math.sin(query.anim_time*14400)",0,0));
        Animation.gecko(s,map("animations",map(
            "idle",map("animation_length",1,"bones",map("b0",wave,"b1",wave)),
            "other",map("animation_length",1,"bones",map("b0",wave)))),map());
        var report=map();
        NativeRig.bake(s,map("animations","all"),budget,report);
        var rig=NativeRig.read(report);
        assertEquals(3,rig.groups());
        assertTrue(rig.changes(0,0));
        assertTrue(rig.changes(0,1));
        assertFalse(rig.changes(1,1));
        float[] value=new float[10];
        rig.pose(0,0,1.0/160,value);
        assertEquals(1.0/16,Math.abs(value[0]),1e-5);
        assertTrue(get(report,"native_track_error",1)<=.05);
        assertEquals(0,budget.reserved());
    }

    @Test void recheckEarlierClipAfterRepresentativeChanges() {
        for(double tolerance:new double[]{0,.01}) {
            var s=scene();
            double d=(tolerance==0?1e-7:tolerance)*.75;
            var first=map("animation_length",1,"bones",map(
                "b1",map("position",map("0",List.of(0,0,0),"1",List.of(d,0,0))),
                "b2",map("position",map("0",List.of(0,0,0),"1",List.of(-d,0,0)))));
            // Both fit b0 in the first clip, but b1 and b2 do not fit each other.
            var second=map("animation_length",1,"bones",map("b1",path(2),"b2",path(2)));
            Animation.gecko(s,map("animations",map("idle",first,"other",second)),map());
            var options=map("animations","all","native_group_error",tolerance);
            assertEquals(3,NativeMotion.plan(s,options,policy,budget).groups().size());
        }
        assertEquals(0,budget.reserved());
    }

    @Test void incompatibleScaleAndVisibilityFailExplicitly() {
        var s=scene();
        Animation.gecko(s,map("animations",map("idle",map("animation_length",1,"bones",map()))),map());
        Animation.visibility(s,map("visibility",map("idle",map("b1",map("0",true,"0.3",false)))));
        assertThrows(IllegalArgumentException.class,()->NativeRig.bake(s,map(),budget,map()));
        var shear=Affine.rotation(new double[3],new double[3]);
        shear[1]=.1;
        assertThrows(IllegalArgumentException.class,()->NativeMotion.checkAxes(shear,0));
        assertEquals(0,budget.reserved());
    }

    @Test void scaledRigAndStationaryClip() {
        var s=scene();
        var keys=map("0",List.of(1,1,1),"1",List.of(1.5,2,3));
        Animation.gecko(s,map("animations",map("idle",map("animation_length",1,"loop","hold_on_last_frame",
            "bones",map("b0",map("scale",keys))),"still",map("animation_length",1,"bones",map()))),map());
        var report=map();
        NativeRig.bake(s,map("animations","all"),budget,report);
        var rig=NativeRig.read(report);
        var out=new float[10];
        rig.pose(0,0,.5,out);
        assertArrayEquals(new float[]{1.25f,1.5f,2},Arrays.copyOfRange(out,7,10),1e-6f);
        assertTrue(rig.changes(0,0));
        assertFalse(rig.changes(1,0));
        assertEquals(0,rig.speed(1,3));
        assertThrows(IllegalArgumentException.class,()->rig.pose(0,0,.5,new float[7]));
        assertEquals(0,budget.reserved());
    }

    @Test void realModels() throws Exception {
        for(String file:List.of("examples/lantern.bbmodel","examples/manta.bbmodel","pack/courier.json")) {
            try(var inputs=new Inputs(V3,budget)) {
                var scene=new ModelReader(inputs,inputs.local(inputs.root,file),map()).load();
                var result=NativeMotion.plan(scene,map(),policy,budget);
                assertEquals(file.contains("manta")?10:3,result.groups().size());
                if(file.equals("pack/courier.json")) {
                    var model=NativeModel.compile("courier",scene,map("native_motion",true),budget);
                    var elements=rows(model.model(),"elements");
                    for(int i=0;i<elements.size();i++)
                        assertEquals(scene.boxes.get(i).glow()?15:0,obj(elements.get(i)).getOrDefault("light_emission",0));
                }
                assertEquals(scene.boxes.size(),result.groups().stream().mapToInt(g->g.cubes().size()).sum());
                System.out.printf(Locale.ROOT,"%s %d cubes, %d groups, %.0f updates/s, %d probes%n",
                    file,scene.boxes.size(),result.groups().size(),result.updatesPerSecond(10,1),result.samples());
            }
        }
    }
}

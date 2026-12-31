package lab.modelcore.compiler;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

/** Regression coverage for the optional Native runtime-control report. */
class NativeControlsTest {
    private static String track(float tx) {
        var bytes=ByteBuffer.allocate(2*(8+8*4));
        for(int key=0;key<2;key++) {
            bytes.putDouble(key);
            bytes.putFloat(key==1?tx:0).putFloat(0).putFloat(0);
            bytes.putFloat(0).putFloat(0).putFloat(0).putFloat(1).putFloat(1);
        }
        return Base64.getEncoder().encodeToString(bytes.array());
    }

    private static Map<String,Object> report(String track) {
        return map("version",1,
            "origin",List.of(0,0,0),"unit",1,
            "parents",List.of(-1,0),
            "nodes",List.of(map("source",0,"key","bone:root","id","root","name","root",
                "parent",-1,"pivot",List.of(0,0,0),"rotation",List.of(0,0,0),"writable",true)),
            "cubes",List.of(1),"owners",List.of(0),"tracks",List.of(track));
    }

    @Test void readsControlTrackAndInheritsOwnerThroughFoldedBone() {
        var controls=NativeControls.read(report(track(2)),List.of(List.of(0)),1,1<<20);
        assertEquals(1,controls.bones());
        assertEquals(0,controls.sourceOwner(0));
        assertEquals(0,controls.sourceOwner(1),"a folded child keeps its controlled ancestor");
        assertEquals(0,controls.partOwner(0));
        var values=new double[8];
        controls.sample(0,.5,values);
        assertEquals(1,values[0],1e-6);
        assertEquals(1,values[6],1e-6);
        assertTrue(controls.compatible(NativeControls.read(report(track(4)),List.of(List.of(0)),1,1<<20)));
    }

    @Test void rejectsNonFiniteControlChannels() {
        var bytes=ByteBuffer.allocate(2*(8+8*4));
        for(int key=0;key<2;key++) {
            bytes.putDouble(key);
            bytes.putFloat(key==1?Float.NaN:0).putFloat(0).putFloat(0);
            bytes.putFloat(0).putFloat(0).putFloat(0).putFloat(1).putFloat(1);
        }
        var bad=Base64.getEncoder().encodeToString(bytes.array());
        assertThrows(IllegalArgumentException.class,
            ()->NativeControls.read(report(bad),List.of(List.of(0)),1,1<<20));
    }

    @Test void acceptsLegacyReportsWithoutControlsElsewhere() {
        // This test documents the compatibility boundary. NativeRig only invokes
        // NativeControls.read when the optional controls object is present.
        var legacy=Map.<String,Object>of("version",2,"parts",List.of(List.of(0)),
            "tracks",List.of(track(0)));
        assertFalse(legacy.containsKey("controls"));
        for(int version:List.of(2,3)) {
            var bytes=ByteBuffer.allocate(2*(8+(version==2?28:40)));
            for(int key=0;key<2;key++) {
                bytes.putDouble(key);
                for(int i=0;i<6;i++) bytes.putFloat(0);
                bytes.putFloat(1);
                if(version==3) bytes.putFloat(1).putFloat(2).putFloat(1);
            }
            var metadata=map("version",version,"parts",List.of(List.of(0)),
                "tracks",List.of(Base64.getEncoder().encodeToString(bytes.array())));
            var rig=NativeRig.read(map("input_cubes",1,"animations",List.of("idle"),"native_motion",metadata));
            assertNull(rig.controls());
            var values=new float[10];
            rig.pose(0,0,.5,values);
            assertEquals(version==2?1f:2f,values[8]);
        }
    }

    @Test void rejectsStaleNodeKeysHierarchyAndIncorrectSourceOwnership() {
        var groups=List.of(List.of(0));
        for(String field:List.of("version","key","parent","source","parents","owners","cubes","tracks")) {
            var data=report(track(1));
            var node=obj(rows(data,"nodes").getFirst());
            switch(field) {
                case "version" -> data.put(field,2);
                case "key" -> node.put(field,"bone:other");
                case "parent","source" -> node.put(field,1);
                case "parents" -> data.put(field,List.of(1,0));
                case "owners" -> data.put(field,List.of(-1));
                case "cubes" -> data.put(field,List.of(2));
                case "tracks" -> data.put(field,List.of(track(1),track(2)));
            }
            assertThrows(IllegalArgumentException.class,()->NativeControls.read(data,groups,1,1<<20),field);
        }
        assertThrows(IllegalArgumentException.class,()->NativeControls.read(report(track(1)),groups,1,32));
    }

    @Test void unrelatedIdenticalPartsStayGroupedEvenWhenALocatorIsExported() {
        var s=new Scene();
        for(int i=0;i<70;i++) {
            String bone="root"+i;
            s.bones.add(new Scene.Bone(bone,bone,-1,new double[3],new double[3]));
            s.boxes.add(new Scene.Box(i,new double[]{i,0,0},new double[]{.5,.5,.5},
                Affine.rotation(new double[3],new double[3]),new Scene.Face[6],false));
        }
        s.locators.add(new Scene.Locator("tip",60,new double[3],new double[3]));
        Animation.gecko(s,map("animations",map("idle",map("animation_length",1,"bones",map()))),map());
        var options=map("runtime_locators",List.of("tip"));
        var budget=new Budget(Duration.ofSeconds(30),128L<<20);
        var policy=NativeMotion.Policy.defaults();
        assertEquals(1,NativeMotion.plan(s,options,policy,budget).groups().size());
        options.put("runtime_bones",List.of("root0","root5"));
        var plan=NativeMotion.plan(s,options,policy,budget);
        assertEquals(3,plan.groups().size());
        assertEquals(List.of(0),plan.groups().get(0).cubes());
        assertEquals(68,plan.groups().get(1).cubes().size());
        assertEquals(List.of(5),plan.groups().get(2).cubes());
        assertEquals(0,budget.reserved());
    }

    @Test void refusesNonUniformAnimatedParentEvenWhenNoPartNeedsItsTransform() {
        var s=new Scene();
        s.bones.add(new Scene.Bone("body","body",-1,new double[3],new double[3]));
        s.bones.add(new Scene.Bone("hand","hand",0,new double[3],new double[3]));
        s.locators.add(new Scene.Locator("tip",1,new double[]{16,0,0},new double[3]));
        s.boxes.add(new Scene.Box(0,new double[3],new double[]{1,1,1},
            Affine.rotation(new double[3],new double[3]),new Scene.Face[6],false));
        Animation.gecko(s,map("animations",map("idle",map("animation_length",1,"bones",
            map("hand",map("scale",map("0",List.of(1,1,1),"1",List.of(1,2,1))))))),map());
        var budget=new Budget(Duration.ofSeconds(30),128L<<20);
        var failure=assertThrows(IllegalArgumentException.class,()->NativeRig.bake(s,
            map("runtime_locators",List.of("tip")),budget,map()));
        assertTrue(failure.getMessage().contains("uniform scale"),failure::getMessage);
        assertEquals(0,budget.reserved());
    }
}

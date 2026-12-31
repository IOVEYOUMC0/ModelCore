package lab.modelcore;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import lab.modelcore.api.BoneOverride;
import lab.modelcore.api.BonePose;
import lab.modelcore.compiler.NativeControls;
import lab.modelcore.compiler.ModelReader;
import lab.modelcore.compiler.ModelPose;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.Inputs;
import lab.modelcore.pack.PackBuilder;
import org.bukkit.Location;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

/** Mathematical and isolation checks for instance-local Native bone edits. */
class NativeBonePoseTest {
    private static final String ARM="/root/body/arm/hand";
    private static Map<String,Object> options() {
        return map("backend","native","native_motion",true,"animation","walk","native_frames",10,
            "world",map("origin",List.of(4,2,0)),
            "runtime_bones",List.of("head","arm"),"runtime_locators",List.of(ARM+"/tip"));
    }

    /** Use the real Bedrock reader and a verified Native deployment. Source X is mirrored. */
    static ArtifactStore.Build build(Path dir) throws Exception {
        return build(dir,options());
    }
    private static ArtifactStore.Build build(Path dir,Map<String,Object> settings) throws Exception {
        Path models=Files.createDirectory(dir.resolve("models"));
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(16,16,java.awt.image.BufferedImage.TYPE_INT_RGB),
            "png",models.resolve("pet.png").toFile());
        Files.writeString(models.resolve("pet.geo.json"),"""
            {"minecraft:geometry":[{"bones":[
              {"name":"root","locators":{"tip":[0,0,0]}},
              {"name":"body","parent":"root","pivot":[0,2,0],"cubes":[{"origin":[-2,1,0],"size":[2,2,2]}]},
              {"name":"trim","parent":"body","cubes":[{"origin":[-1,1,-1],"size":[1,1,1]}]},
              {"name":"head","parent":"body","pivot":[-1,5,0],"rotation":[0,0,90],
               "cubes":[{"origin":[-2,5,0],"size":[2,2,2]}]},
              {"name":"arm","parent":"body","pivot":[-4,2,0],"cubes":[{"origin":[-6,1,0],"size":[2,2,2]}]},
              {"name":"hand","parent":"arm","pivot":[-12,2,0],"locators":{"tip":[-20,2,0]}}
            ]}]}
            """);
        Files.writeString(models.resolve("pet.animation.json"),"""
            {"animations":{"walk":{"animation_length":2,"loop":true,"bones":{
              "root":{"position":{"0":[0,0,0],"1":[0,4,0],"2":[0,0,0]}}}}}}
            """);
        Files.writeString(models.resolve("pet.ui.json"),json(settings));
        var out=dir.resolve("deployment");
        PackBuilder.build(dir,out,new PackBuilder.Options(1,900,Duration.ofMinutes(1),256L<<20,dir.resolve("cache")),null);
        return ArtifactStore.validate(out);
    }

    @Test void compiledPivotAndLocatorUseAuthorAxesAndOneWorldTransform(@TempDir Path dir) throws Exception {
        var build=build(dir);
        var rig=build.rigs().get("pet");
        assertEquals(3,rig.groups());
        assertEquals(List.of(0,1),rig.cubes(0));
        var controls=rig.controls();
        var pose=new NativeBonePose(controls);
        assertEquals(5,controls.bones(),"trim folds, hand without geometry survives");
        assertEquals("locator#1",controls.nodes().getLast().key(),"duplicate locator uses its original source index");
        var at=new Location(null,10,20,30,90,0);
        var offset=new Vector3f(0,3,0);
        var parent=new Quaternionf();
        pose.sample(controls,0,.25);
        var head=pose.pose("head",at,offset,parent,2);
        assertEquals(1,head.model().get(3),1e-6);
        assertEquals(7,head.model().get(7),1e-6);
        assertEquals(3,head.local().get(7),1e-6);
        assertEquals(1,head.local().get(4),1e-6,"bind rotation about Z");
        assertThrows(UnsupportedOperationException.class,()->head.model().set(3,4d));
        assertThrows(IllegalArgumentException.class,()->pose.update(Map.of("hand",BoneOverride.rotate(0,0,0,1))));
        assertThrows(IllegalArgumentException.class,()->pose.update(Map.of("tip",BoneOverride.rotate(0,0,0,1))));
        assertTrue(pose.update(Map.of("arm",BoneOverride.rotate(0,1,0,1),
            "head",BoneOverride.replaceRotation(0,0,0,-1))));
        pose.sample(controls,0,.25);
        var hand=pose.pose(ARM,at,offset,parent,2);
        assertEquals(8,hand.local().get(3),1e-6);
        assertEquals(-8,hand.model().get(11),1e-6);
        var tip=pose.pose(ARM+"/tip",at,offset,parent,2);
        assertEquals(8,tip.local().get(3),1e-6);
        assertEquals(4,tip.model().get(3),1e-6);
        assertEquals(4,tip.model().get(7),1e-6);
        assertEquals(-16,tip.model().get(11),1e-6,"+X one block rotated 90 degrees about Y becomes -Z");
        assertEquals(-1,tip.model().get(8),1e-6);
        assertEquals(12,tip.x(),1e-6,"yaw 90 maps -Z to +X with scale two");
        assertEquals(23.25,tip.y(),1e-6);
        assertEquals(30,tip.z(),1e-6);
        assertEquals(1,pose.pose("head",at,offset,parent,2).model().get(0),1e-6);
        assertTrue(pose.clear("head"));
        pose.sample(controls,0,.25);
        assertEquals(head,pose.pose("head",at,offset,parent,2));
        assertEquals(tip,pose.pose("tip",at,offset,parent,2));

        var values=new float[10];
        rig.pose(0,2,.25,values);
        pose.apply(2,values);
        assertEquals(0,values[0],1e-6,"origin coincides with arm pivot");
        assertEquals(.125,values[1],1e-6);
        assertEquals(0,values[2],1e-6);
        assertEquals(1,Math.abs((values[4]+values[6])/Math.sqrt(2)),1e-6,"quaternion sign is immaterial");
        assertArrayEquals(new float[]{1,1,1},Arrays.copyOfRange(values,7,10),1e-6f);

        try(var inputs=new Inputs(dir,new Budget(Duration.ofSeconds(30),128L<<20))) {
            var scene=new ModelReader(inputs,dir.resolve("models/pet.geo.json"),options()).load();
            var names=List.of("locator:"+ARM+"/tip","trim");
            var program=ModelPose.prepare(scene,options(),names);
            var frame=new RuntimeBones("pet","key",names,program).frame();
            var buffer=RuntimeBones.match(frame,"pet","key");
            buffer.world(0,.25,at,offset,parent,2,2,2,null,pose);
            var xyz=new double[3];
            frame.point(0,0,0,0,xyz,0);
            assertArrayEquals(new double[]{12,23.25,30},xyz,1e-6);
            buffer.world(0,.25,at,offset,parent,2,2,2,null);
            frame.point(0,0,0,0,xyz,0);
            assertArrayEquals(new double[]{10,23.25,32},xyz,1e-6,"cached source frame is unchanged");
        }
    }
    @Test void springDefaultsAreValidatedServerSide(@TempDir Path root) throws Exception {
        var settings=options();
        settings.put("runtime_springs",map("arm",map("frequency",4,"drive",List.of(1,2,3))));
        var spring=build(Files.createDirectory(root.resolve("ok")),settings).rigs().get("pet").controls().springs().getFirst();
        assertEquals(4,spring.frequency());
        assertEquals(List.of(1d,2d,3d),spring.drive());
        settings.put("runtime_springs",map("arm",map("min",List.of(10,0,0))));
        assertThrows(IllegalArgumentException.class,()->build(Files.createDirectory(root.resolve("bad")),settings));
    }

    @Test void cursorSamplesExplicitRootWithoutEntitiesAndReusesDestination(@TempDir Path dir) throws Exception {
        var rig=build(dir).rigs().get("pet");
        var cursor=NativeBonePose.offline(rig.controls());
        var point=cursor.point(ARM+"/tip");
        assertFalse(point.valid());
        assertThrows(IllegalStateException.class,point::pose);
        assertThrows(IllegalArgumentException.class,()->cursor.point("missing"));
        double[] root={0,0,-2,10, 0,2,0,23, 2,0,0,30};
        var dst=new double[15];
        for(int n=0;n<100;n++) {
            cursor.sample(0,.25,root);
            point.matrix(lab.modelcore.api.BonePoint.Space.WORLD,dst,3);
            assertEquals(10,dst[6],1e-8);
            assertEquals(23.25,dst[10],1e-8);
            assertEquals(32,dst[14],1e-8);
        }
        root[3]=800;
        assertEquals(10,point.pose().x(),1e-8);
        assertEquals(8,point.pose().local().get(3),1e-8);
        assertEquals(20,point.pose().model().get(3),1e-8);
        assertTrue(point.visible());
        assertEquals(lab.modelcore.api.BonePoint.Geometry.EMPTY,point.geometry());
        assertEquals(lab.modelcore.api.BonePoint.Geometry.MERGED,cursor.point("body").geometry());
        assertEquals(lab.modelcore.api.BonePoint.Geometry.INDEPENDENT,cursor.point("arm").geometry());
        assertThrows(IllegalArgumentException.class,()->cursor.sample(0,Double.NaN,root));
    }

    private static NativeControls controls() throws Exception { return controls(1); }
    private static NativeControls controls(float scale) throws Exception {
        var bytes=ByteBuffer.allocate(2*(8+8*4));
        for(int key=0;key<2;key++) {
            bytes.putDouble(key);
            bytes.putFloat(0).putFloat(0).putFloat(0);
            bytes.putFloat(0).putFloat(0).putFloat(0).putFloat(1).putFloat(scale);
        }
        String track=Base64.getEncoder().encodeToString(bytes.array());
        Map<String,Object> data=Map.of("version",1,"origin",List.of(0,0,0),"unit",1,
            "parents",List.of(-1),
            "nodes",List.of(Map.of("source",0,"key","bone:root","id","root","name","root",
                "parent",-1,"pivot",List.of(0,0,0),"rotation",List.of(0,0,0),"writable",true)),
            "cubes",List.of(0),"owners",List.of(0),"tracks",List.of(track));
        Method read=NativeControls.class.getDeclaredMethod("read",Map.class,List.class,int.class,int.class);
        read.setAccessible(true);
        return (NativeControls)read.invoke(null,data,List.of(List.of(0)),1,1<<20);
    }

    private static BonePose pose(NativeBonePose pose,NativeControls controls) {
        pose.sample(controls,0,0);
        return pose.pose("bone:root",new Location(null,0,0,0),new Vector3f(),new Quaternionf(),1);
    }

    @Test void overrideIsInstanceLocalAndClearRestoresPhasePose() throws Exception {
        var controls=controls();
        var first=new NativeBonePose(controls);
        var second=new NativeBonePose(controls);
        assertEquals(0,pose(first,controls).model().get(3),1e-9);
        first.update(Map.of("bone:root",new BoneOverride(BoneOverride.Mode.ADD,
            new BoneOverride.Translation(2,0,0),null,null)));
        assertEquals(2,pose(first,controls).model().get(3),1e-9);
        assertEquals(0,pose(second,controls).model().get(3),1e-9);
        first.clear("bone:root");
        assertEquals(0,pose(first,controls).model().get(3),1e-9);
    }

    @Test void scaleReplacementIsARatioAndRevalidatedBeforeChangingPages() throws Exception {
        var a=controls(2);
        var b=controls(4);
        var tooSmall=controls(1f/64);
        var instance=new NativeBonePose(a);
        instance.update(Map.of("root",new BoneOverride(BoneOverride.Mode.ADD,
            new BoneOverride.Translation(0,0,0),new BoneOverride.Rotation(0,0,0,-1),1d)));
        assertEquals(2,pose(instance,a).model().getFirst(),1e-9);
        assertNull(instance.correction(0),"an identity delta must leave the original frame bit-exact");
        instance.update(Map.of("root",new BoneOverride(BoneOverride.Mode.REPLACE,null,null,8d)));
        assertEquals(8,pose(instance,a).model().getFirst(),1e-9);
        assertEquals(4,instance.correction(0)[0],1e-9);
        assertThrows(IllegalArgumentException.class,()->instance.bind(tooSmall),"8 / (1/64) exceeds 256");
        assertEquals(4,instance.correction(0)[0],1e-9,"the previous page is still usable");
        assertEquals(8,pose(instance,b).model().getFirst(),1e-9);
        assertEquals(2,instance.correction(0)[0],1e-9);
        instance.clearAll();
        assertEquals(4,pose(instance,b).model().getFirst(),1e-9);
        assertNull(instance.correction(0));
    }

    @Test void invalidBatchDoesNotPartiallyCommit() throws Exception {
        var pose=new NativeBonePose(controls());
        var before=pose.overrides();
        assertThrows(IllegalArgumentException.class,()->pose.update(Map.of(
            "bone:root",new BoneOverride(BoneOverride.Mode.ADD,null,
                new BoneOverride.Rotation(0,0,0,1),null),
            "missing",new BoneOverride(BoneOverride.Mode.ADD,null,
                new BoneOverride.Rotation(0,0,0,1),null))));
        assertEquals(before,pose.overrides());
    }

    @Test void rejectsDirectLocatorAndInvalidQuaternion() throws Exception {
        assertThrows(IllegalArgumentException.class,()->new BoneOverride.Rotation(0,0,0,0));
        assertThrows(IllegalArgumentException.class,()->new BoneOverride.Rotation(Double.NaN,0,0,1));
        var pose=new NativeBonePose(controls());
        assertThrows(IllegalArgumentException.class,()->pose.update(Map.of("locator:missing",
            new BoneOverride(BoneOverride.Mode.ADD,null,
                new BoneOverride.Rotation(0,0,0,1),null))));
    }
}

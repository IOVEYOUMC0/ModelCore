package lab.modelcore.compiler;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class BoneBindingTest {
    @TempDir Path dir;
    final Budget budget=new Budget(Duration.ofSeconds(30),128L<<20);

    private static Map<String,Object> frame(String channel,double time,Object... points) {
        return map("channel",channel,"time",time,"data_points",List.of(points));
    }
    private static Map<String,Object> clip(String id,Map<String,Object> animator) {
        return map("name","idle","length",1,"animators",map(id,animator));
    }
    private static Map<String,Object> model(Object... groups) {
        var part=map("uuid","part","from",List.of(1,0,0),"to",List.of(2,1,1),
            "faces",map("north",map("texture",0,"uv",List.of(0,0,1,1))));
        return map("meta",map("format_version","5.0"),"textures",List.of(map("path","pixel.png")),
            "elements",List.of(part),"outliner",List.of(groups));
    }
    private Scene load(Map<String,Object> doc,Map<String,Object> options) throws Exception {
        var image=new BufferedImage(1,1,BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0,0,0xffabcdef);
        ImageIO.write(image,"png",dir.resolve("pixel.png").toFile());
        var path=Files.writeString(dir.resolve("root.bbmodel"),json(doc));
        try(var in=new Inputs(dir,budget)) {
            return new ModelReader(in,path,options).load();
        }
    }

    private Scene bedrock(List<?> bones) throws Exception {
        var doc=map("minecraft:geometry",List.of(map("bones",bones)));
        var path=Files.writeString(dir.resolve("model.geo.json"),json(doc));
        try(var in=new Inputs(dir,budget)) {
            return new ModelReader(in,path,map()).load();
        }
    }

    @Test void outOfOrderParentsKeepStableSiblingOrderAndRejectBrokenChains() throws Exception {
        ImageIO.write(new BufferedImage(4,4,BufferedImage.TYPE_INT_ARGB),"png",dir.resolve("model.png").toFile());
        var cube=map("origin",List.of(0,0,0),"size",List.of(1,1,1),"uv",List.of(0,0));
        var child=map("name","child","parent","parent","cubes",List.of(cube));
        var hidden=map("name","hidden","parent","other","cubes",List.of(cube));
        var bones=List.of(map("name","tip","parent","child"),child,hidden,
            map("name","parent"),map("name","other","neverRender",true),
            map("name","first","parent","parent"),map("name","last","parent","child"));
        var scene=bedrock(bones);
        assertEquals(List.of("parent","other","first","child","hidden","last","tip"),
            scene.bones.stream().map(Scene.Bone::name).toList());
        assertEquals(1,scene.boxes.size());
        assertEquals(3,scene.boxes.getFirst().bone());
        assertEquals(3,scene.bones.getLast().parent());
        assertThrows(IllegalArgumentException.class,()->bedrock(List.of(child)));
        assertThrows(IllegalArgumentException.class,()->bedrock(List.of(child,map("name","parent","parent","child"))));
        assertThrows(IllegalArgumentException.class,()->bedrock(List.of(child,map("name","parent"),child)));
    }

    @Test void exactUuidWinsAndOnlyAnUnambiguousNameCanRecoverAMissingId() throws Exception {
        var left=map("uuid","a","name","wing","children",List.of());
        var right=map("uuid","b","name","wing","children",List.of("part"));
        var doc=model(left,right);
        var track=map("name","wing","type","bone","keyframes",List.of(frame("position",0,map("x",4))));
        doc.put("animations",List.of(clip("b",track)));
        var scene=load(doc,map());
        var action=Animation.select(scene,map()).getFirst();
        var pose=new Animation.Pose(scene);
        action.pose(scene,.5,pose);
        assertEquals(0,pose.matrix[3]);
        assertEquals(4,pose.matrix[15]);
        assertFalse(action.moves(0));
        assertTrue(action.moves(1));
        doc.put("animations",List.of(clip("missing",track)));
        assertThrows(IllegalArgumentException.class,()->load(doc,map()));
        left.put("name","arm");
        assertTrue(load(doc,map()).warnings.stream().anyMatch(s->s.contains("bound by unique name wing")));
        track.put("name","a"); // Another bone's ID is not a unique name.
        assertThrows(IllegalArgumentException.class,()->load(doc,map()));
    }

    @Test void hiddenDescendantAndNonBoneCannotAnimateAVisibleNamesake() throws Exception {
        var doc=model(map("uuid","branch","visibility",false,"children",List.of(
                map("uuid","hidden","name","wing","children",List.of()))),
            map("uuid","visible","name","wing","children",List.of("part")));
        var track=map("name","wing","type","bone","keyframes",List.of(frame("position",0,map("x",4))));
        doc.put("animations",List.of(clip("hidden",track)));
        assertTrue(assertThrows(IllegalArgumentException.class,()->load(doc,map())).getMessage().contains("hidden"));
        doc.put("animations",List.of(clip("part",track)));
        assertTrue(assertThrows(IllegalArgumentException.class,()->load(doc,map())).getMessage().contains("non-bone"));
        doc.put("animations",List.of(clip("hidden",map("type","bone","name","wing","keyframes",List.of()))));
        assertTrue(load(doc,map()).warnings.stream().anyMatch(s->s.contains("Empty animator")));
    }

    @Test void unsortedKeysKeepPrePostLimitsAndVisibilityCanBeAddedAfterBinding() throws Exception {
        var doc=model(map("uuid","joint","children",List.of("part")));
        var jump=frame("position",.5,map("x",2),map("x",6));
        var track=map("keyframes",List.of(jump,frame("position",1,map("x",8)),frame("position",0,map("x",0))));
        doc.put("animations",List.of(clip("joint",track)));
        var scene=load(doc,map());
        Animation.visibility(scene,map("visibility",map("idle",map("joint",map("1",true,"0",true,".5",false)))));
        var action=Animation.select(scene,map()).getFirst();
        var pose=new Animation.Pose(scene);
        for(double t:new double[]{1,.5,Math.nextDown(.5),0,.7,.15}) {
            action.pose(scene,t,pose);
            assertEquals(4*t+(t>=.5?4:0),pose.matrix[3],1e-10);
            assertEquals(t<.5 || t==1,pose.shown[0]);
        }
        assertArrayEquals(new double[]{0,.5,1},action.knots());
        track.put("keyframes",List.of(jump,frame("position",0,map("x",0)),jump));
        assertTrue(assertThrows(IllegalArgumentException.class,()->load(doc,map())).getMessage().contains("Duplicate key"));
    }

    @Test void nestedGlobalTracksUseNearestMountAxesAndInheritParentPivot() throws Exception {
        var root=model(map("uuid","body","rotation",List.of(0,0,90),"children",List.of("part",
            map("uuid","spot","type","locator","name","socket","position",List.of(3,0,0),"rotation",List.of(0,0,20)))));
        var child=model(map("uuid","arm","rotation",List.of(0,0,30),"children",List.of("part")));
        var grandchild=model(map("uuid","shaft","rotation",List.of(0,0,15),"children",List.of(
            map("uuid","tip","origin",List.of(1,0,0),"children",List.of("part")))));
        grandchild.put("animations",List.of(clip("tip",map("rotation_global",true,"keyframes",
            List.of(frame("rotation",0,map("z",0)),frame("rotation",1,map("z",40)))))));
        Files.writeString(dir.resolve("arm.bbmodel"),json(child));
        Files.writeString(dir.resolve("tool.bbmodel"),json(grandchild));
        var tool=map("to","arm","name","tool","file","tool.bbmodel","rotation",List.of(0,0,10));
        var arm=map("to","socket","name","holder","file","arm.bbmodel","rotation",List.of(0,0,10),"attach",List.of(tool));
        var options=map("attach",List.of(arm));
        var scene=load(root,options);
        var pose=new Animation.Pose(scene);
        var action=Animation.select(scene,options).getFirst();
        int tip=scene.bone("holder/tool/tip");
        assertTrue(action.moves(tip));
        assertFalse(action.moves(scene.bone("holder/tool/shaft")));
        // The tool mount turns by 90+20+10+30+10=160 degrees. Only the pivot inherits the extra 15.
        for(double t:new double[]{0,.5,1}) {
            action.pose(scene,t,pose);
            int at=12*tip;
            assertEquals(Math.cos(Math.toRadians(160+40*t)),pose.matrix[at],1e-10);
            assertEquals(Math.sin(Math.toRadians(160+40*t)),pose.matrix[at+4],1e-10);
            double[] pivot=scene.bones.get(tip).pivot();
            assertEquals(Math.cos(Math.toRadians(175)),Affine.dot(pose.matrix,at,pivot),1e-10);
            assertEquals(3+Math.sin(Math.toRadians(175)),Affine.dot(pose.matrix,at+4,pivot),1e-10);
        }
        new RayTile(scene,options,budget).compile("attached");
        options.put("native_motion",true);
        var rig=NativeRig.read(NativeModel.compile("attached",scene,options,budget).report());
        assertTrue(rig.groups()>1);
        assertEquals(0,budget.reserved());
    }

    @Test void globalTrackUsesMountRotationOnceAndPreservesUniformParentScale() throws Exception {
        var root=model(map("uuid","body","rotation",List.of(0,0,90),"children",List.of("part")));
        root.put("animations",List.of(clip("body",map("keyframes",List.of(frame("scale",0,2))))));
        var child=model(map("uuid","shaft","rotation",List.of(90,0,0),"children",List.of(
            map("uuid","tip","children",List.of("part")))));
        child.put("animations",List.of(clip("tip",map("rotation_global",true,
            "keyframes",List.of(frame("rotation",0,map("y",90)))))));
        Files.writeString(dir.resolve("tool.bbmodel"),json(child));
        var options=map("attach",List.of(map("to","body","file","tool.bbmodel","name","tool","rotation",List.of(0,90,0))));
        var scene=load(root,options);
        var pose=new Animation.Pose(scene);
        Animation.select(scene,options).getFirst().pose(scene,.5,pose);
        int at=scene.bone("tool/tip")*12;
        // 2 * Rz(90) * Ry(90) * Ry(90), independent of the shaft's Rx(90).
        assertArrayEquals(new double[]{0,-2,0,0,-2,0,0,0,0,0,-2,0},Arrays.copyOfRange(pose.matrix,at,at+12),1e-10);
    }
}

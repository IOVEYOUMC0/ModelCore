package lab.modelcore.compiler;

import java.awt.image.BufferedImage;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class NativePlaneTest {
    // Vanilla face vertex order. Bits 4, 2, 1 select the high X, Y, Z coordinate.
    private static final int[][] CORNERS={
        {7,5,4,6}, {2,0,1,3}, {2,3,7,6}, {1,0,4,5}, {3,1,5,7}, {6,4,0,2}
    };

    private static double[] uv(Map<String,Object> face,int side,int bits) {
        int vertex=0;
        while(vertex<4 && CORNERS[side][vertex]!=bits) vertex++;
        assertTrue(vertex<4);
        int corner=(vertex+integer(face.getOrDefault("rotation",0))/90)&3;
        var bounds=vec(face.get("uv"),4);
        return new double[]{bounds[corner<2?0:2],bounds[corner==1 || corner==2?3:1]};
    }

    private static Scene scene() {
        var scene=new Scene();
        scene.bones.add(new Scene.Bone("root","root",-1,new double[3],new double[3]));
        scene.textures.add(new Scene.Texture(new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB),1,1,1,0));
        var rotation=Affine.rotation(new double[]{-2,4,1},new double[]{13,-21,17});
        for(int side=0;side<6;side++) for(int turn=0;turn<4;turn++) {
            var faces=new Scene.Face[6];
            faces[side]=new Scene.Face(0,(side&1)==0?new double[]{1,3,12,9}:new double[]{12,9,1,3},turn);
            scene.boxes.add(new Scene.Box(0,new double[]{side,turn,0},new double[]{1.2,2,3},rotation,faces,false));
        }
        for(int other:new int[]{1,2}) {
            var faces=new Scene.Face[6];
            faces[0]=faces[other]=new Scene.Face(0,new double[]{2,5,9,11},1);
            scene.boxes.add(new Scene.Box(0,new double[3],new double[]{2,2,2},rotation,faces,false));
        }
        return scene;
    }

    @Test void optInKeepsTheTexturedPlaneAndItsCornerUvs() {
        var scene=scene();
        var budget=new Budget(Duration.ofSeconds(30),128L<<20);
        var original=NativeModel.compile("pet",scene,map(),budget);
        assertTrue(scene.warnings.stream().anyMatch(s->s.contains("24 single-face elements")));
        assertEquals(original.model(),NativeModel.compile("pet",scene,map("native_double_sided_planes",false),budget).model());
        var sheets=NativeModel.compile("pet",scene,map("native_double_sided_planes",true),budget);
        assertEquals(original.item(),sheets.item());
        var before=rows(original.model(),"elements");
        var after=rows(sheets.model(),"elements");
        assertEquals(scene.boxes.size(),before.size());
        assertEquals(before.size(),after.size());
        for(int index=0;index<24;index++) {
            int side=index/4,axis=side/2;
            String front=Scene.SIDES.get(side),back=Scene.SIDES.get(side^1);
            String context=front+" at "+(index%4)*90+" degrees";
            var source=obj(before.get(index));
            var sheet=obj(after.get(index));
            assertTrue(sub(source,"rotation").containsKey("origin"));
            assertEquals(source.get("rotation"),sheet.get("rotation"),context);
            var lo=xyz(source,"from");
            var hi=xyz(source,"to");
            assertTrue(lo[axis]<hi[axis],context);
            lo[axis]=hi[axis]=(side&1)==0?hi[axis]:lo[axis];
            assertArrayEquals(lo,xyz(sheet,"from"),context);
            assertArrayEquals(hi,xyz(sheet,"to"),context);
            var faces=sub(sheet,"faces");
            assertEquals(Set.of(front),sub(source,"faces").keySet(),context);
            assertEquals(Set.of(front,back),faces.keySet(),context);
            var face=sub(faces,front);
            var reverse=sub(faces,back);
            assertEquals(sub(sub(source,"faces"),front),face,context);
            assertEquals((index%4)*90,integer(face.getOrDefault("rotation",0)),context);
            assertEquals(face.get("texture"),reverse.get("texture"),context);
            for(int bits:CORNERS[side])
                assertArrayEquals(uv(face,side,bits),uv(reverse,side^1,bits^(4>>axis)),context);
        }
        // Neither opposing nor adjacent pairs may be flattened.
        assertEquals(before.subList(24,before.size()),after.subList(24,after.size()));
        assertEquals(original.model(),NativeModel.compile("pet",scene,map(),budget).model());
        assertEquals(0,budget.reserved());
    }

    @Test void rejectsNonBooleanOption() {
        var budget=new Budget(Duration.ofSeconds(30),128L<<20);
        var failure=assertThrows(IllegalArgumentException.class,()->
            NativeModel.compile("pet",scene(),map("native_double_sided_planes","true"),budget));
        assertTrue(failure.getMessage().contains("native_double_sided_planes"));
        assertEquals(0,budget.reserved());
    }
}

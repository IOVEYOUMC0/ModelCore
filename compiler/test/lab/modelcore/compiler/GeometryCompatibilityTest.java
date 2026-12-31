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

class GeometryCompatibilityTest {
    @TempDir Path dir;
    private final Budget budget=new Budget(Duration.ofSeconds(20),128L<<20);
    private final Map<String,Object> compatible=map("geometry_mode","compatible");
    private final Map<String,Object> cube=map("uuid","flag","name","tip","from",List.of(0,0,0),"to",List.of(6,4,2));

    @BeforeEach void fixture() throws Exception {
        var image=new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB);
        ImageIO.write(image,"png",dir.resolve("pet.png").toFile());
        cube.put("faces",map("south",map("texture",0,"uv",List.of(1,2,4,6))));
    }
    private Scene read(Map<String,Object> options) throws Exception {
        return read(options,"default");
    }
    private Scene read(Map<String,Object> options,String secondMode) throws Exception {
        var doc=map("meta",map("format_version","5.0"),
            "textures",List.of(map("path","pet.png"),map("path","pet.png","render_mode",secondMode)),
            "elements",List.of(cube),"outliner",List.of(map("uuid","tail","children",List.of("flag"))));
        Path file=Files.writeString(dir.resolve("pet.bbmodel"),json(doc));
        try(var in=new Inputs(dir,budget)) { return new ModelReader(in,file,options).load(); }
    }
    @Test void nativeEmissionRejectsOutOfRangeValuesAndHonoursWholeModelOptIn() throws Exception {
        var options=map("backend","native","lighting","emissive");
        for(Object bad:List.of(-1,16,.1,true,"7")) {
            cube.put("light_emission",bad);
            var failure=assertThrows(IllegalArgumentException.class,()->read(options));
            assertTrue(failure.getMessage().contains("light_emission"));
        }
        cube.put("light_emission",6);
        var scene=read(options);
        assertEquals(15,obj(rows(NativeModel.compile("pet",scene,options,budget).model(),"elements")
            .getFirst()).get("light_emission"));
        options.remove("lighting");
        assertEquals(6,obj(rows(NativeModel.compile("pet",scene,options,budget).model(),"elements")
            .getFirst()).get("light_emission"));
        var direct=NativeModel.compile("pet",read(map()),options,budget);
        assertEquals(6,obj(rows(direct.model(),"elements").getFirst()).get("light_emission"));
        assertEquals(0,budget.reserved());
    }

    @Test void splitDoesNotDuplicateFacesOrCollapseSingleBrightSideOfASolid() throws Exception {
        var options=map("backend","native","native_double_sided_planes",true);
        cube.put("light_emission",3);
        var faces=sub(cube,"faces");
        faces.put("east",map("texture",1,"uv",List.of(3,6,4,2),"rotation",90));
        var scene=read(options,"emissive");
        var model=NativeModel.compile("pet",scene,options,budget);
        var elements=rows(model.model(),"elements");
        assertEquals(2,elements.size());
        assertEquals(3,obj(elements.getFirst()).get("light_emission"));
        assertEquals(15,obj(elements.getLast()).get("light_emission"));
        assertEquals(Set.of("south"),sub(obj(elements.getFirst()),"faces").keySet());
        assertEquals(Set.of("east"),sub(obj(elements.getLast()),"faces").keySet());
        assertEquals(90,sub(sub(obj(elements.getLast()),"faces"),"east").get("rotation"));
        for(String key:List.of("from","to"))
            assertEquals(obj(elements.getFirst()).get(key),obj(elements.getLast()).get(key));
        assertTrue(scene.warnings.isEmpty(),scene.warnings::toString);
        var paired=map("backend","ray","native_variant","static");
        assertThrows(IllegalArgumentException.class,()->read(paired,"emissive"));
        cube.put("light_emission",15);
        var whole=NativeModel.compile("pet",read(paired,"emissive"),options,budget);
        assertEquals(15,obj(rows(whole.model(),"elements").getFirst()).get("light_emission"));
        cube.remove("light_emission");
        assertThrows(IllegalArgumentException.class,()->read(map("backend","ray"),"emissive"));
        // The east edge has zero area on a Z sheet. It cannot replace the real reverse side.
        cube.put("to",List.of(6,4,0));
        var plane=NativeModel.compile("pet",read(options,"emissive"),options,budget);
        var sides=rows(plane.model(),"elements");
        assertEquals(1,sides.size());
        assertEquals(Set.of("north","south"),sub(obj(sides.getFirst()),"faces").keySet());
        assertFalse(obj(sides.getFirst()).containsKey("light_emission"));
    }

    @Test void onlyRoundoffCanBecomeAPlaneInStrictMode() throws Exception {
        cube.put("inflate",-1.0000005);
        var scene=read(map());
        assertEquals(1,scene.roundedAxes);
        assertEquals(1,scene.thinCubes);
        assertEquals(0,scene.reflectedAxes);
        var b=scene.boxes.getFirst();
        assertEquals(0,b.half()[2]);
        var tile=new RayTile(scene,map(),budget).compile("test");
        assertEquals(5,tile.report().get("tile_version"));
        assertTrue(scene.warnings.stream().anyMatch(s->s.contains("slabs")));
        assertEquals(0,b.half()[2]);
        var product=NativeModel.compile("test",scene,map("native_double_sided_planes",true),budget);
        var element=obj(rows(product.model(),"elements").getFirst());
        assertEquals(8,xyz(element,"from")[2]);
        assertEquals(8,xyz(element,"to")[2]);
        assertEquals(Set.of("north","south"),sub(element,"faces").keySet());
        cube.put("inflate",-1.0000015);
        var error=assertThrows(IllegalArgumentException.class,()->read(map()));
        for(String detail:List.of("pet.bbmodel","tail","tip","flag","axis=z","from=","to=","inflate=","stretch=","compatible"))
            assertTrue(error.getMessage().contains(detail),error.toString());
        cube.put("inflate",-1.2);
        b=read(compatible).boxes.getFirst();
        assertEquals(.2,b.half()[2],1e-12);
        assertNull(b.faces()[4]);
        assertArrayEquals(new double[]{4,2,1,6},b.faces()[5].uv());
        assertThrows(IllegalArgumentException.class,()->read(map("geometry_mode","ignore")));
    }
    // Vanilla vertices, high X/Y/Z represented by bits 2/1/0 respectively.
    private static final int[][] CORNERS={{7,5,4,6},{2,0,1,3},{2,3,7,6},{1,0,4,5},{3,1,5,7},{6,4,0,2}};
    private static double[] texture(Scene.Face face,int side,int bits) {
        int v=0;
        while(CORNERS[side][v]!=bits) v++;
        int n=(v+face.turn())%4;
        return new double[]{face.uv()[n<2?0:2],face.uv()[n==1||n==2?3:1]};
    }
    @Test void everyReflectionPreservesMaterialAndEveryRotatedUvCorner() throws Exception {
        for(int turn=0;turn<4;turn++) {
            var faces=map();
            for(int side=0;side<6;side++)
                faces.put(Scene.SIDES.get(side),map("texture",side%2,"uv",List.of(side,12,side+3,1),"rotation",90*turn));
            cube.put("faces",faces);
            cube.remove("stretch");
            var original=read(map()).boxes.getFirst();
            for(int mask=1;mask<8;mask++) {
                cube.put("stretch",List.of((mask&4)==0?1:-1,(mask&2)==0?1:-1,(mask&1)==0?1:-1));
                var scene=read(compatible);
                assertEquals(Integer.bitCount(mask),scene.reflectedAxes);
                var reflected=scene.boxes.getFirst();
                assertArrayEquals(original.centre(),reflected.centre());
                assertArrayEquals(original.half(),reflected.half());
                for(int i=0;i<6;i++) {
                    int j=(mask&(4>>(i/2)))==0?i:i^1;
                    assertEquals(original.faces()[i].image(),reflected.faces()[j].image());
                    for(int corner:CORNERS[i])
                        assertArrayEquals(texture(original.faces()[i],i,corner),texture(reflected.faces()[j],j,corner^mask));
                }
            }
        }
    }
    @Test void signedEndpointsAndStretchCanCancelButCollapsedLinesCannotBeRendered() throws Exception {
        cube.put("from",List.of(8,0,0));
        cube.put("inflate",.25);
        var reflected=read(compatible).boxes.getFirst();
        assertEquals(.75,reflected.half()[0]);
        assertEquals(7,reflected.centre()[0]);
        assertArrayEquals(new double[]{4,2,1,6},reflected.faces()[4].uv());
        cube.put("stretch",List.of(-1,1,1));
        var restored=read(map()).boxes.getFirst();
        assertArrayEquals(new double[]{1,2,4,6},restored.faces()[4].uv());
        cube.put("stretch",List.of(-1,0,0));
        assertThrows(IllegalArgumentException.class,()->read(compatible));
    }
    @Test void countAttachmentRepairsOnceAndMeasureThinnessAfterScaling() throws Exception {
        cube.put("inflate",-1.0000005);
        read(map());
        Files.copy(dir.resolve("pet.bbmodel"),dir.resolve("rounded.bbmodel"));
        cube.put("inflate",-1.01);
        read(compatible);
        Files.copy(dir.resolve("pet.bbmodel"),dir.resolve("reflected.bbmodel"));
        cube.remove("inflate");
        var scene=read(map("geometry_mode","compatible","attach",List.of(
            map("file","rounded.bbmodel","to","tail","scale",2),
            map("file","reflected.bbmodel","to","tail","scale",.1))));
        assertEquals(3,scene.sourceBones);
        assertEquals(3,scene.boxes.size());
        assertEquals(1,scene.roundedAxes);
        assertEquals(1,scene.reflectedAxes);
        assertEquals(2,scene.thinCubes);
        assertEquals(.001,scene.boxes.getLast().half()[2],1e-12);
    }
    @Test void textureOnDegenerateEdgeDoesNotSuppressTheRequestedReverseSide() throws Exception {
        cube.put("to",List.of(6,4,0));
        sub(cube,"faces").put("east",map("texture",1,"uv",List.of(0,3,1,4)));
        var scene=read(map());
        var product=NativeModel.compile("test",scene,map("native_double_sided_planes",true),budget);
        var faces=sub(obj(rows(product.model(),"elements").getFirst()),"faces");
        assertEquals(Set.of("north","south","east"),faces.keySet());
        assertEquals(sub(faces,"south").get("texture"),sub(faces,"north").get("texture"));
    }
    @Test void bedrockBasisIsAppliedOnceEvenWithUvMirrorAndNegativeInflate() throws Exception {
        var box=map("origin",List.of(1,0,0),"size",List.of(2,4,6),"inflate",-1.25,"uv",List.of(0,0));
        var model=map("bones",List.of(map("name","tail","mirror",true,"cubes",List.of(box))));
        var file=Files.writeString(dir.resolve("pet.geo.json"),json(map("minecraft:geometry",List.of(model))));
        try(var in=new Inputs(dir,budget)) {
            var b=new ModelReader(in,file,compatible).load().boxes.getFirst();
            assertArrayEquals(new double[]{-2,2,3},b.centre());
            assertArrayEquals(new double[]{.25,.75,1.75},b.half());
            assertArrayEquals(new double[]{0,6,6,10},b.faces()[0].uv());
            assertArrayEquals(new double[]{8,6,14,10},b.faces()[1].uv());
        }
    }
    @Test void extractingRotationsAtEitherPoleStillRejectsShear() throws Exception {
        for(double sign:new double[]{1,-1}) {
            var m=Affine.rotation(new double[3],new double[]{25,90*sign,0});
            m[8]=Math.nextAfter(m[8],0);
            m[9]=Math.ulp(1.0)/8;
            m[10]=Math.ulp(1.0)/4;
            assertArrayEquals(m,Affine.rotation(new double[3],Affine.euler(m)),1e-12);
        }
        var scene=read(map());
        scene.boxes.getFirst().transform()[1]=.01;
        assertThrows(IllegalArgumentException.class,()->NativeModel.compile("test",scene,map(),budget));
        assertEquals(0,budget.reserved());
    }
}

package lab.modelcore.compiler;

import java.awt.image.BufferedImage;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeCullLodTest {
    private static Scene.Face[] faces() {
        var result=new Scene.Face[6];
        for(int i=0;i<6;i++) result[i]=new Scene.Face(0,new double[]{0,0,16,16},0);
        return result;
    }
    private static Scene scene() {
        var scene=new Scene();
        scene.bones.add(new Scene.Bone("root","root",-1,new double[3],new double[3]));
        scene.bones.add(new Scene.Bone("detail","detail",0,new double[3],new double[3]));
        scene.textures.add(new Scene.Texture(new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB),1,1,1,0));
        scene.boxes.add(new Scene.Box(0,new double[]{-1,0,0},new double[]{1,1,1},new double[]{1,0,0,0,0,1,0,0,0,0,1,0},faces(),false));
        scene.boxes.add(new Scene.Box(0,new double[]{1,0,0},new double[]{1,1,1},new double[]{1,0,0,0,0,1,0,0,0,0,1,0},faces(),false));
        scene.boxes.add(new Scene.Box(1,new double[]{0,4,0},new double[]{.5,.5,.5},new double[]{1,0,0,0,0,1,0,0,0,0,1,0},faces(),false));
        return scene;
    }
    private static int faces(Product product) {
        int count=0;
        for(Object raw:list(product.model().get("elements"))) count+=sub(obj(raw),"faces").size();
        return count;
    }
    private static Product compile(Scene scene,Map<String,Object> options) {
        var budget=new Budget(Duration.ofSeconds(30),128L<<20);
        try {
            return NativeModel.compile("pair",scene,options,budget);
        } finally {
            assertEquals(0,budget.reserved());
        }
    }
    private static Scene pair() {
        var s=scene();
        s.boxes.removeLast();
        return s;
    }
    private static Map<String,Object> level(Product product,int index) {
        return obj(rows(sub(product.report(),"geometry_lod"),"levels").get(index));
    }
    private static List<Object> elements(Product product,int index) {
        var mask=Base64.getDecoder().decode((String)level(product,index).get("mask"));
        var source=rows(product.model(),product.model().containsKey("_unculled")?"_unculled":"elements");
        return NativeGeometry.filter(source,mask);
    }
    private static Map<String,Object> lod(Object... levels) {
        return map("enabled",true,"levels",List.of(levels));
    }
    @Test void sourceSelectionsKeepSplitCubesTogetherAndRespectProtectedBones() {
        var s=scene();
        var pair=map("uuid","pair","name","detail");
        s.elements.put(s.boxes.get(0),pair);
        s.elements.put(s.boxes.get(1),pair);
        s.elements.put(s.boxes.get(2),map("uuid","single","name","detail"));
        var row=map("distance",20,"exclude_elements",List.of("uuid:pair"));
        var cfg=lod(row);
        var options=map("geometry_lod",cfg);
        assertTrue(NativeGeometry.needsSources(options));
        var product=compile(s,options);
        assertEquals(3,elements(product,0).size());
        assertEquals(1,elements(product,1).size());
        assertEquals(3,s.boxes.size());
        cfg.put("protect",List.of("root"));
        assertThrows(IllegalArgumentException.class,()->compile(s,options));
        cfg.remove("protect");
        for(var targets:List.of(List.of("uuid:missing"),List.of("name:detail"),List.of("uuid:single","uuid:single"))) {
            row.put("exclude_elements",targets);
            assertThrows(IllegalArgumentException.class,()->compile(s,options));
        }
    }
    @Test void allAxesHideOnlyOpposingFacesAndKeepUvAndScene() {
        var sides=List.of("east","west","up","down","south","north");
        for(int axis=0;axis<3;axis++) {
            var s=pair();
            for(int i=0;i<2;i++) {
                var cube=s.boxes.get(i);
                cube.centre()[0]=0;
                cube.centre()[axis]=i==0?-1:1;
                for(int face=0;face<6;face++) cube.faces()[face]=new Scene.Face(0,new double[]{face,i,12,16},face%4);
            }
            var plain=compile(s,map());
            var reduced=compile(s,map("cull",true));
            assertEquals(10,faces(reduced));
            for(int i=0;i<2;i++) {
                var expected=new LinkedHashMap<>(sub(obj(rows(plain.model(),"elements").get(i)),"faces"));
                assertNotNull(expected.remove(sides.get(axis*2+i)));
                assertEquals(expected,sub(obj(rows(reduced.model(),"elements").get(i)),"faces"));
            }
            assertEquals(plain.model(),compile(s,map()).model());
        }
    }
    @Test void completeInteriorCubeKeepsSourceIndexUntilItemExport() {
        var s=scene();
        s.boxes.getFirst().centre()[0]=0;
        Arrays.fill(s.boxes.getFirst().half(),.5);
        s.boxes.get(1).centre()[0]=0;
        var product=compile(s,map("cull",true,"geometry_lod",lod(map("distance",16,"exclude",List.of("detail")))));
        var near=rows(product.model(),"elements");
        assertEquals(3,near.size());
        assertTrue(sub(obj(near.getFirst()),"faces").isEmpty());
        assertEquals(near.subList(1,3),NativeGeometry.visible(near));
        assertEquals(6,integer(sub(product.report(),"cull").get("removed_faces")));
        assertEquals(3,integer(level(product,0).get("cubes")));
        assertEquals(2,integer(level(product,0).get("exported_cubes")));
        assertEquals(2,integer(level(product,1).get("cubes")));
        assertEquals(1,integer(level(product,1).get("exported_cubes")));
        assertEquals(List.of(near.get(1)),NativeGeometry.visible(elements(product,1)));
        assertEquals(6,integer(level(product,1).get("faces")));
        assertEquals(18,faces(compile(s,map())));
    }
    @Test void partialOverlapGapDifferentBoneAndUnsafeElementsRemainIntact() {
        for(String reason:List.of("gap","overlap","cross","bone","rotated","thin","sheet","missing","reflected")) {
            var s=pair();
            var b=s.boxes.get(1);
            switch(reason) {
                case "gap" -> b.centre()[0]+=.00001;
                case "overlap" -> b.centre()[0]-=.00001;
                case "cross" -> b.centre()[1]=.1;
                case "bone" -> s.boxes.set(1,new Scene.Box(1,b.centre(),b.half(),b.transform(),b.faces(),false));
                case "rotated" -> s.boxes.set(1,new Scene.Box(0,b.centre(),b.half(),
                    Affine.rotation(b.centre(),new double[]{45,0,0}),b.faces(),false));
                case "thin" -> { b.centre()[0]=.001; b.half()[0]=.001; }
                case "sheet" -> {
                    b.centre()[0]=b.half()[0]=0;
                    Arrays.fill(b.faces(),1,6,null);
                }
                case "missing" -> b.faces()[5]=null;
                case "reflected" -> s.reflectedAxes++;
            }
            var original=compile(s,map("native_double_sided_planes",true));
            var kept=compile(s,map("native_double_sided_planes",true,"cull",true));
            assertEquals(original.model(),kept.model(),reason);
            assertEquals(0,integer(sub(kept.report(),"cull").get("removed_faces")),reason);
            if(reason.equals("reflected")) assertEquals("reflected_geometry",sub(kept.report(),"cull").get("reason"));
        }
        var s=pair();
        s.boxes.get(1).half()[1]=.5;
        var out=rows(compile(s,map("cull",true)).model(),"elements");
        assertEquals(6,sub(obj(out.getFirst()),"faces").size());
        var smaller=sub(obj(out.getLast()),"faces");
        assertEquals(5,smaller.size());
        assertFalse(smaller.containsKey("west"));
    }
    @Test void nonOpaqueOrAnimatedMaterialOnOneFaceBlocksBothDirections() {
        for(int alpha:List.of(0,127,254,255)) {
            var s=pair();
            var image=new BufferedImage(16,16,BufferedImage.TYPE_INT_ARGB);
            for(int x=0;x<16;x++) for(int y=0;y<16;y++) image.setRGB(x,y,0xffffffff);
            image.setRGB(15,15,alpha<<24);
            s.textures.add(new Scene.Texture(image,1,1,1,0));
            s.boxes.getFirst().faces()[5]=new Scene.Face(1,new double[]{0,0,16,16},0);
            assertEquals(alpha==255?10:12,faces(compile(s,map("cull",true))));
            s.textures.set(1,new Scene.Texture(image,1,1,1,0,image,map("width",16,"height",16)));
            assertEquals(12,faces(compile(s,map("cull",true))));
        }
        var s=pair();
        var b=s.boxes.getLast();
        s.boxes.set(1,new Scene.Box(0,b.centre(),b.half(),b.transform(),b.faces(),true));
        var lit=compile(s,map("cull",true));
        assertEquals(12,faces(lit));
        var elements=rows(lit.model(),"elements");
        assertFalse(obj(elements.getFirst()).containsKey("light_emission"));
        assertEquals(15,obj(elements.getLast()).get("light_emission"));
        assertEquals(true,sub(lit.report(),"capabilities").get("emissive_faces"));
    }
    @Test void cullsOnlyTheSharedOpaqueInteriorFace() {
        var scene=scene();
        var budget=new Budget(Duration.ofSeconds(30),128L<<20);
        var plain=NativeModel.compile("pair",scene,map(),budget);
        var culled=NativeModel.compile("pair",scene,map("cull",true),budget);
        assertEquals(18,faces(plain));
        assertEquals(16,faces(culled));
        assertEquals(2,integer(sub(culled.report(),"cull").get("removed_faces")));
        assertEquals(16,integer(sub(culled.report(),"cull").get("retained_faces")));
    }
    @Test void geometryLodExcludesNamedDetailAndProtectWins() {
        var scene=scene();
        var budget=new Budget(Duration.ofSeconds(30),128L<<20);
        var lod=map("enabled",true,"level",1,"protect",List.of("root"),
            "levels",List.of(map("distance",12,"exclude",List.of("detail"))));
        var product=NativeModel.compile("pair",scene,map("geometry_lod",lod),budget);
        var report=sub(product.report(),"geometry_lod");
        assertEquals(1,integer(report.get("removed_cubes")));
        assertEquals(2,integer(report.get("remaining_cubes")));
        assertEquals(12,faces(product));
        // Static Native LOD keeps the source cube list for the pack writer even
        // when a non-zero compile-time level is selected.  The report still
        // describes level 0 against the complete input geometry.
        assertEquals(3,integer(product.report().get("input_cubes")));
        assertEquals(3,list(product.model().get("_unculled")).size());
        var protectedLevel=map("enabled",true,"level",1,"protect",List.of("detail"),
            "levels",List.of(map("distance",12,"exclude",List.of("detail"))));
        var kept=NativeModel.compile("pair",scene,map("geometry_lod",protectedLevel),budget);
        assertEquals(0,integer(sub(kept.report(),"geometry_lod").get("removed_cubes")));
    }
    @Test void fartherLevelsRestoreAFormerlyOccludedFaceWithoutRecentering() {
        var s=scene();
        var body=s.boxes.getFirst();
        body.centre()[0]=-2;
        body.half()[0]=2;
        var options=map("cull",true,"geometry_lod",lod(
            map("distance",12,"auto",List.of("root"),"max_size",1),
            map("distance",24,"auto",List.of("root"),"max_size",2),
            map("distance",48,"exclude",List.of("detail"))));
        var p=compile(s,options);
        var full=compile(s,map());
        assertEquals(full.item(),p.item());
        assertEquals(full.report().get("world_bounds"),p.report().get("world_bounds"));
        assertEquals(rows(full.model(),"elements"),rows(p.model(),"_unculled"));
        assertEquals(rows(p.model(),"elements"),elements(p,0));
        for(int i=0;i<4;i++) {
            assertEquals(List.of(3,2,1,1).get(i),elements(p,i).size());
            assertEquals(List.of(16,10,6,6).get(i),integer(level(p,i).get("faces")));
            assertEquals(i<2?2:0,integer(level(p,i).get("culled_faces")));
            var first=obj(elements(p,i).getFirst());
            assertEquals(i>=2,sub(first,"faces").containsKey("east"));
            if(i>=2) assertEquals(rows(full.model(),"elements").getFirst(),first);
        }
        assertEquals(level(p,2).get("mask"),level(p,3).get("mask"));
    }
    @Test void runtimeControlsAndLocatorAncestryOverrideExplicitAndAutomaticRemoval() {
        for(String key:List.of("runtime_bones","runtime_locators")) {
            var s=scene();
            s.locators.add(new Scene.Locator("tip",1,new double[3],new double[3]));
            Animation.gecko(s,map("animations",map("idle",map("animation_length",1,"bones",map()))),map());
            var cfg=lod(map("distance",12,"exclude",List.of("root")),
                map("distance",24,"auto",List.of("root"),"max_size",1));
            var options=map("backend","native","native_motion",true,"animation","idle","cull",true,
                key,List.of(key.equals("runtime_bones")?"detail":"tip"),"geometry_lod",cfg);
            var p=compile(s,options);
            var rig=NativeRig.read(p.report());
            assertNotNull(rig.controls());
            assertEquals(2,rig.controls().bones());
            assertEquals(key.equals("runtime_bones")?2:1,rig.groups());
            for(int i=1;i<=2;i++) assertEquals(elements(p,0),elements(p,i));
            assertTrue(s.warnings.stream().anyMatch(w->w.contains("geometry_lod 1") && w.contains("root")));
            assertTrue(s.warnings.stream().anyMatch(w->w.contains("geometry_lod 2") && w.contains("detail")));
            assertFalse(s.warnings.stream().anyMatch(w->w.contains("geometry_lod 2") && w.contains("root")));
            cfg.put("level",1);
            assertTrue(assertThrows(IllegalArgumentException.class,()->compile(s,options)).getMessage().contains("indices"));
        }
    }
    @Test void animatedRigidPairCullsWithinButNeverAcrossAControlBoundary() {
        var s=scene();
        s.boxes.getLast().centre()[0]=2.5;
        s.boxes.getLast().centre()[1]=0;
        Animation.gecko(s,map("animations",map("idle",map("animation_length",1,"bones",
            map("root",map("rotation",map("0",List.of(0,0,0),".5",List.of(0,90,0),"1",List.of(0,0,0))))))),map());
        var options=map("backend","native","native_motion",true,"animation","idle","runtime_bones",List.of("detail"));
        var plain=compile(s,options);
        options.put("cull",true);
        var result=compile(s,options);
        assertEquals(16,faces(result));
        var rig=NativeRig.read(result.report());
        assertEquals(2,rig.groups());
        assertEquals(List.of(0,1),rig.cubes(0));
        assertEquals(List.of(2),rig.cubes(1));
        assertEquals(6,sub(obj(rows(result.model(),"elements").get(2)),"faces").size());
        assertEquals(sub(plain.report(),"native_motion"),sub(result.report(),"native_motion"));
    }
    @Test void rejectsInvalidSelectorsAllRemovedAndInvalidFilterMasks() {
        for(var invalid:List.of(List.of("unknown"),List.of(""),List.of("root","/root"),List.of("root","detail"))) {
            var options=map("geometry_lod",lod(map("distance",12,"exclude",invalid)));
            assertThrows(IllegalArgumentException.class,()->compile(scene(),options),invalid.toString());
        }
        var auto=map("geometry_lod",lod(map("distance",12,"auto",List.of("root"),"max_size",2)));
        assertThrows(IllegalArgumentException.class,()->compile(scene(),auto));
        var full=rows(compile(pair(),map()).model(),"elements");
        for(byte[] bad:List.of(new byte[]{0},new byte[]{0,-2},new byte[]{64,0}))
            assertThrows(IllegalArgumentException.class,()->NativeGeometry.filter(full,bad));
        var filtered=NativeGeometry.filter(full,new byte[]{1,0});
        assertThrows(IllegalArgumentException.class,()->NativeGeometry.filter(filtered,new byte[]{1,0}));
    }
    @Test void packSchemaEnforcesBoundsDistanceAndHysteresisWithoutChangingTheStaticCompiler() {
        var good=map("enabled",true,"hysteresis",2,"level",0,"levels",List.of(map("distance",3),
            map("distance",7.01),map("distance",20),map("distance",256)));
        NativeGeometry.validate(map("backend","native","geometry_lod",good));
        NativeGeometry.validate(map("backend","ray","native_variant",map(),"geometry_lod",good));
        assertThrows(IllegalArgumentException.class,()->NativeGeometry.validate(map("backend","ray","geometry_lod",good)));
        for(var invalid:List.of(lod(),lod(map("distance",0)),lod(map("distance",-1)),lod(map("distance",257)),
            lod(map("distance",Double.NaN)),lod(map("distance",Double.POSITIVE_INFINITY)),
            lod(map("distance",7),map("distance",7)),lod(map("distance",7),map("distance",6)),
            lod(map("distance",1),map("distance",2),map("distance",3),map("distance",4),map("distance",5)),
            lod(map("distance",12,"max_size",1)),lod(map("distance",12,"auto",List.of("root"))),
            lod(map("distance",12,"auto",List.of("root"),"max_size",0)),
            lod(map("distance",12,"auto",List.of("root"),"max_size",Double.NaN)),
            map("enabled",true,"hysteresis",-1,"levels",List.of(map("distance",12))),
            map("enabled",true,"hysteresis",2,"levels",List.of(map("distance",2))),
            map("enabled",true,"hysteresis",2,"levels",List.of(map("distance",12),map("distance",16))),
            map("enabled",true,"level",1,"levels",List.of(map("distance",12))),
            map("enabled",false,"level",1))) {
            assertThrows(IllegalArgumentException.class,()->NativeGeometry.validate(
                map("backend","native","geometry_lod",invalid)),invalid.toString());
        }
    }
}

package lab.modelcore.pack;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.zip.ZipFile;
import lab.modelcore.compiler.*;
import lab.modelcore.composer.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.checks.TestWorkspace.V3;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeFramesTest {
    @TempDir Path root;
    private final String file="examples/manta.bbmodel";
    private final Map<String,Object> model=map("id","fish","name","Fish","file",file,
        "backend","native","native_motion",true,"animation","idle","native_frames",10);
    private Path config() throws IOException {
        Files.createDirectory(root.resolve("examples"));
        Files.copy(V3.resolve(file),root.resolve(file));
        var config=Files.createDirectory(root.resolve("pack")).resolve("gallery.json");
        Files.writeString(config,json(List.of(model)));
        return config;
    }
    private static byte[] read(ZipFile zip,String path) throws IOException {
        try(var input=zip.getInputStream(zip.getEntry(path))) { return input.readAllBytes(); }
    }
    private static Map<String,Object> report(Path out) throws IOException {
        return obj(list(Json.parse(Files.readString(out.resolve(PackBuilder.REPORT)))).getLast());
    }

    @Test void midpointFramesShareRigItemsAndSurviveCacheAndStandaloneExport() throws Exception {
        model.put("animations",List.of("static"));
        var config=config();
        var options=new PackBuilder.Options(1,900,Duration.ofMinutes(1),128L<<20,root.resolve("cache"),
            PackBuilder.Profile.NATIVE_ONLY);
        Path cold=root.resolve("cold"),hot=root.resolve("hot"),pure=root.resolve("pure.zip");
        assertEquals(0,PackBuilder.build(root,cold,options,null).cacheHits());
        assertEquals(1,PackBuilder.build(root,hot,options,null).cacheHits());
        for(String name:PackBuilder.ARTIFACTS) assertEquals(-1,Files.mismatch(cold.resolve(name),hot.resolve(name)));
        var row=report(cold);
        var rig=NativeRig.read(row);
        var frames=NativeFrames.read(row,rig);
        assertEquals(10,frames.fps());
        assertEquals(20,frames.frameCount(0));
        assertEquals(0,frames.frameCount(1));
        assertTrue(rows(row,"warnings").stream().anyMatch(w->w.toString().contains("static")));
        assertThrows(IllegalArgumentException.class,()->frames.frame(1,.5));
        assertEquals(0,frames.frame(0,1));
        assertEquals(19,frames.frame(0,.999));
        assertEquals(3,frames.frame(0,.15));
        assertEquals(3,frames.frameAtTick(0,40_000_000_007L));
        assertEquals(0,frames.frameAtTick(0,40));
        assertThrows(IllegalArgumentException.class,()->frames.frame(0,Double.NaN));
        PackBuilder.buildNativeOnly(root,pure,options,null);
        String asset=NativeFrames.asset("fish",0);
        try(var zip=new ZipFile(cold.resolve(PackBuilder.PACK).toFile());var exported=new ZipFile(pure.toFile())) {
            assertTrue(zip.stream().noneMatch(e->e.getName().contains("shaders/")));
            assertNull(zip.getEntry(NativeFrames.asset("fish",1)));
            var bytes=read(zip,asset);
            assertArrayEquals(bytes,read(exported,asset));
            var def=sub(obj(Json.parse(new String(bytes,UTF_8))),"model");
            assertEquals("minecraft:range_dispatch",def.get("type"));
            assertEquals("minecraft:custom_model_data",def.get("property"));
            assertEquals(0,def.get("index"));
            var entries=rows(def,"entries");
            assertEquals(20,entries.size());
            var children=new ArrayList<Map<String,Object>>();
            for(int g=0;g<rig.groups();g++) children.add(sub(obj(Json.parse(new String(
                read(zip,"assets/modelcore/items/"+NativeRig.path("fish",g)+".json"),UTF_8))),"model"));
            float[] pose=new float[10];
            for(int i=0;i<entries.size();i++) {
                var entry=obj(entries.get(i));
                assertEquals(i,entry.get("threshold"));
                var models=rows(sub(entry,"model"),"models");
                assertEquals(rig.groups(),models.size());
                for(int g=0;g<rig.groups();g++) {
                    var subModel=obj(models.get(g));
                    assertEquals(List.of(children.get(g)),rows(subModel,"models"));
                    rig.pose(0,g,(i+.5)/20,pose);
                    checkPose(sub(subModel,"transformation"),pose);
                }
            }
            System.out.printf("Native frames %d x %d, item %d bytes, compressed %d bytes%n",
                frames.frameCount(0),rig.groups(),bytes.length,zip.getEntry(asset).getCompressedSize());
        }
        model.put("native_frames",20);
        Files.writeString(config,json(List.of(model)));
        var fast=root.resolve("fast");
        assertEquals(0,PackBuilder.build(root,fast,options,null).cacheHits());
        assertEquals(40,NativeFrames.read(report(fast),rig).frameCount(0));
        assertEquals(row.get("native_motion"),report(fast).get("native_motion"));
        var bad=sub(row,"native_frames");
        bad.put("counts",List.of(19,0));
        assertThrows(IllegalArgumentException.class,()->NativeFrames.read(row,rig));
        var animation=obj(rows(row,"animations").getFirst());
        animation.put("playback_seconds",50);
        assertTrue(assertThrows(IllegalArgumentException.class,()->NativeFrames.read(row,rig))
            .getMessage().contains("4096 item layers"));
        // Updating the outer receipt alone cannot legitimize a damaged frame in either archive.
        var replacement=new TreeMap<String,byte[]>();
        var archive=hot.resolve(PackBuilder.MODULE);
        try(var zip=new ZipFile(archive.toFile())) {
            for(var entry:zip.stream().toList()) replacement.put(entry.getName(),read(zip,entry.getName()));
        }
        replacement.put(asset,"{}".getBytes(UTF_8));
        Files.delete(archive);
        PackBuilder.writeZip(archive,replacement);
        Files.writeString(hot.resolve(PackBuilder.RECEIPT),Json.write(PackBuilder.receipt(hot,PackTarget.MC_26_3)));
        assertTrue(assertThrows(IOException.class,()->PackBuilder.verify(hot)).getMessage().contains("damaged Native frames"));
    }

    // Transform four non-coplanar points in item space and compare to the ordinary display pose.
    private static void checkPose(Map<String,Object> tr,float[] pose) {
        double[] t=vec(tr.get("translation"),3),s=vec(tr.get("scale"),3),q=vec(tr.get("left_rotation"),4);
        double[] original={pose[3],pose[4],pose[5],pose[6]};
        for(int axis=-1;axis<3;axis++) {
            double[] p={0,0,0};
            if(axis>=0) p[axis]=1;
            var actual=rotate(q,p[0]*s[0],p[1]*s[1],p[2]*s[2]);
            var expected=rotate(original,(.5-p[0])*pose[7],(p[1]-.5)*pose[8],(.5-p[2])*pose[9]);
            for(int k=0;k<3;k++)
                assertEquals(expected[k]+pose[k],(actual[k]+t[k]-.5)*(k==1?1:-1),2e-7);
        }
    }
    private static double[] rotate(double[] q,double a,double b,double c) {
        double x=q[0],y=q[1],z=q[2],w=q[3];
        return new double[]{(1-2*(y*y+z*z))*a+2*(x*y-z*w)*b+2*(x*z+y*w)*c,
            2*(x*y+z*w)*a+(1-2*(x*x+z*z))*b+2*(y*z-x*w)*c,
            2*(x*z-y*w)*a+2*(y*z+x*w)*b+(1-2*(x*x+y*y))*c};
    }
    @Test void nonUniformScaleAndRotationAboutItemOrigin() {
        float[] pose={.25f,-.5f,1,.5f,-.5f,.5f,.5f,1.5f,.25f,3};
        checkPose(NativeFrames.transform(pose),pose);
    }
    @Test void equivalentQuaternionsCannotHideACompletelyAliasedGroup() {
        // The motion peaks between the two midpoints. The midpoint poses differ only in sign.
        var track=java.nio.ByteBuffer.allocate(5*(8+7*4));
        for(int i=0;i<=4;i++) {
            track.putDouble(i*.25).putFloat(i==2?1:i==3?-0f:0f).putFloat(0).putFloat(0);
            track.putFloat(0).putFloat(0).putFloat(0).putFloat(i==3?-1:1);
        }
        var report=map("input_cubes",1,"capabilities",map(),
            "animations",List.of(map("mode","loop","playback_seconds",.2)),
            "native_motion",map("version",NativeRig.VERSION,"parts",List.of(List.of(0)),
                "tracks",List.of(Base64.getEncoder().encodeToString(track.array()))));
        var product=new Product(null,map("model",map("type","minecraft:model")),map(),report);
        var budget=new Budget(Duration.ofSeconds(10),128L<<20);
        var held=new ArrayList<Budget.Reservation>();
        try {
            assertTrue(assertThrows(IllegalArgumentException.class,
                ()->NativeFrames.bake("sample",product,10,budget,held)).getMessage().contains("aliases motion"));
        } finally { held.forEach(Budget.Reservation::close); }
        assertEquals(0,budget.reserved());
    }
    @Test void variantsKeepRayIndependentAndRejectUnsupportedRequests() throws Exception {
        model.remove("backend"); model.remove("native_motion");
        var config=config();
        assertThrows(IllegalArgumentException.class,()->PackBuilder.catalog(root));
        model.put("native_variant","motion");
        var options=new PackBuilder.Options(2,900,Duration.ofMinutes(1),256L<<20,root.resolve("cache"));
        for(Object value:List.of(5,10.1,"10",true,30)) {
            model.put("native_frames",value);
            Files.writeString(config,json(List.of(model)));
            assertThrows(IllegalArgumentException.class,()->PackBuilder.catalog(root));
        }
        model.put("native_frames",10);
        Files.writeString(config,json(List.of(model)));
        var out=root.resolve("dual");
        PackBuilder.build(root,out,options,null);
        var rows=list(Json.parse(Files.readString(out.resolve(PackBuilder.REPORT))));
        assertFalse(obj(rows.getFirst()).containsKey("native_frames"));
        assertTrue(obj(rows.getLast()).containsKey("native_frames"));
        try(var zip=new ZipFile(out.resolve(PackBuilder.PACK).toFile())) {
            assertNotNull(zip.getEntry(NativeFrames.asset("fish.native",0)));
            assertNull(zip.getEntry(NativeFrames.asset("fish",0)));
        }
        model.remove("native_frames");
        Files.writeString(config,json(List.of(model)));
        assertEquals(1,PackBuilder.build(root,root.resolve("disabled"),options,null).cacheHits());
        model.put("native_frames",10);
        model.put("loop_mode","once");
        Files.writeString(config,json(List.of(model)));
        assertTrue(assertThrows(IllegalArgumentException.class,()->PackBuilder.buildNativeOnly(root,
            root.resolve("unsupported.zip"),options,null)).getMessage().contains("closed loop"));
        assertFalse(Files.exists(root.resolve("unsupported.zip")));
    }
    @Test void twoSidedPlanesBelongOnlyToTheNativeOutput() throws Exception {
        var config=config();
        String option="native_double_sided_planes";
        model.put(option,true);
        Files.writeString(config,json(List.of(model)));
        assertEquals(true,PackBuilder.catalog(root).getFirst().options().get(option));
        model.remove("native_motion");
        model.remove("native_frames");
        model.put("backend","ray");
        Files.writeString(config,json(List.of(model)));
        assertThrows(IllegalArgumentException.class,()->PackBuilder.catalog(root));
        model.put("native_variant","motion");
        Files.writeString(config,json(List.of(model)));
        var variants=PackBuilder.catalog(root);
        assertFalse(variants.getFirst().options().containsKey(option));
        assertEquals(true,variants.getLast().options().get(option));
        model.put(option,"true");
        Files.writeString(config,json(List.of(model)));
        assertThrows(IllegalArgumentException.class,()->PackBuilder.catalog(root));
    }
    @Test void nativeItemsStillDeduplicateSharedSprites() throws Exception {
        var config=config();
        model.remove("native_frames");
        var copy=new LinkedHashMap<>(model);
        copy.put("id","copy");
        Files.writeString(config,json(List.of(model,copy)));
        var out=root.resolve("dedup");
        PackBuilder.build(root,out,PackBuilder.Options.defaults(),null);
        try(var zip=new ZipFile(out.resolve(PackBuilder.PACK).toFile())) {
            assertNull(zip.getEntry("assets/modelcore/textures/item/copy.png"));
            assertNotNull(zip.getEntry("assets/modelcore/textures/item/fish.png"));
            for(String path:List.of("copy",NativeRig.path("copy",0))) {
                var item=obj(Json.parse(new String(read(zip,"assets/modelcore/models/item/"+path+".json"),UTF_8)));
                assertEquals("modelcore:item/fish",sub(item,"textures").get("d"));
            }
        }
    }
}

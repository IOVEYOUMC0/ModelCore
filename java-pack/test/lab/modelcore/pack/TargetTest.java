package lab.modelcore.pack;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import lab.modelcore.composer.Json;
import lab.modelcore.composer.Module;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class TargetTest {
    @TempDir Path root;
    static final String BASE="assets/modelcore/";

    private void gallery() throws IOException {
        Files.createDirectory(root.resolve("pack"));
        Files.createDirectory(root.resolve("examples"));
        for(String model:List.of("lantern","manta")) {
            Path f=Path.of("examples",model+".bbmodel");
            Files.copy(f,root.resolve(f));
        }
        Files.writeString(root.resolve("pack/gallery.json"),"""
            [{"id":"lantern","file":"examples/lantern.bbmodel","name":"Static","backend":"native","animation":"static"},
             {"id":"manta","file":"examples/manta.bbmodel","name":"Motion","backend":"native",
              "native_motion":true,"animation":"idle"}]
            """);
    }

    private PackBuilder.Options options(PackTarget target) {
        return new PackBuilder.Options(2,900,Duration.ofMinutes(1),256L<<20,root.resolve("cache"),
                PackBuilder.Profile.NATIVE_ONLY,target);
    }
    private static Map<String,Object> read(ZipFile zip,String path) throws IOException {
        var e=zip.getEntry(path);
        assertNotNull(e,path);
        try(var in=zip.getInputStream(e)) { return obj(Json.parse(new String(in.readAllBytes(),UTF_8))); }
    }

    @Test void targetIsPartOfEveryCacheAndValidationBoundary() throws Exception {
        gallery();
        var formats=Map.ofEntries(
            Map.entry("1.21.5",55),Map.entry("1.21.6",63),Map.entry("1.21.7",64),Map.entry("1.21.8",64),
            Map.entry("1.21.9",69),Map.entry("1.21.10",69),Map.entry("1.21.11",75),Map.entry("26.1",84),
            Map.entry("26.1.1",84),Map.entry("26.1.2",84),Map.entry("26.2",88),Map.entry("26.3",97),
            Map.entry("26.4",104),Map.entry("26.4.1",104));
        assertEquals(formats.size(),PackTarget.values().length);
        for(var entry:formats.entrySet()) {
            var target=PackTarget.parse(entry.getKey());
            var format=List.of(entry.getValue(),entry.getKey().equals("26.3")?1:0);
            assertEquals(format,target.format());
            assertEquals(entry.getKey().startsWith("1."),target.fixed());
            Path cold=root.resolve(entry.getKey()),hot=root.resolve(entry.getKey()+"-hit");
            assertEquals(0,PackBuilder.build(root,cold,options(target),null).cacheHits());
            assertEquals(2,PackBuilder.build(root,hot,options(target),null).cacheHits());
            assertEquals(-1,Files.mismatch(cold.resolve("build.json"),hot.resolve("build.json")));
            for(String name:PackBuilder.ARTIFACTS) assertEquals(-1,Files.mismatch(cold.resolve(name),hot.resolve(name)),name);
            PackBuilder.verify(cold);
            var verified=PackBuilder.verifyAndIndex(hot,target);
            var module=Module.open(hot.resolve(PackBuilder.MODULE));
            assertTrue(module.nativeOnly());
            assertEquals(target.client(),module.client());
            var wrong=target==PackTarget.MC_26_3?PackTarget.MC_26_2:PackTarget.MC_26_3;
            assertThrows(IOException.class,()->PackBuilder.verify(cold,wrong));
            try(var zip=new ZipFile(cold.resolve(PackBuilder.PACK).toFile())) {
                var metadata=sub(read(zip,"pack.mcmeta"),"pack");
                if(entry.getValue()<=64) {
                    assertEquals(entry.getValue(),metadata.get("pack_format"));
                    assertFalse(metadata.containsKey("min_format") || metadata.containsKey("max_format"));
                } else {
                    assertEquals(format,metadata.get("min_format"));
                    assertEquals(format,metadata.get("max_format"));
                    assertFalse(metadata.containsKey("pack_format"));
                }
                assertTrue(target.matchesMetadata(metadata));
                metadata.put("supported_formats",List.of(55,104));
                assertFalse(target.matchesMetadata(metadata));
                assertEquals(target.client(),read(zip,BASE+"modelcore.json").get("client"));
                assertTrue(zip.stream().noneMatch(e->e.getName().contains("/shaders/")));
                var layers=zip.stream().map(e->e.getName())
                    .filter(name->name.startsWith(BASE+"models/item/native_motion/manta/") && name.contains("/layer"))
                    .sorted().toList();
                assertEquals(target.singleAxis(),!layers.isEmpty());
                assertEquals(layers,verified.motionLayers().getOrDefault("manta",List.of()).stream().sorted().toList());
            }
        }
        // A consistent set of hashes cannot legitimize an incompatible format declaration.
        Path bad=root.resolve("26.2"),file=bad.resolve(PackBuilder.PACK);
        var bytes=new TreeMap<String,byte[]>();
        try(var archive=new ZipFile(file.toFile())) {
            for(var e:Collections.list(archive.entries())) try(var in=archive.getInputStream(e)) {
                bytes.put(e.getName(),in.readAllBytes());
            }
        }
        bytes.put("pack.mcmeta",PackTarget.MC_26_3.nativeMetadata());
        Files.delete(file);
        PackBuilder.writeZip(file,bytes);
        Files.writeString(bad.resolve("build.json"),json(PackBuilder.receipt(bad,PackTarget.MC_26_2)));
        assertTrue(assertThrows(IOException.class,()->PackBuilder.verify(bad)).getMessage().contains("resource format"));
        assertThrows(IOException.class,()->PackBuilder.verify(root.resolve("26.4"),PackTarget.MC_26_4_1));
        assertThrows(IOException.class,()->PackBuilder.verify(root.resolve("1.21.7"),PackTarget.MC_1_21_8));
    }

    @Test void missingCompositeLayerCannotBeResigned() throws Exception {
        gallery();
        var target=PackTarget.MC_1_21_5;
        Path output=root.resolve("native");
        PackBuilder.build(root,output,options(target),null);
        String name=PackBuilder.verifyAndIndex(output,target).motionLayers().get("manta").getFirst();
        Path file=output.resolve(PackBuilder.MODULE);
        var bytes=new TreeMap<String,byte[]>();
        try(var archive=new ZipFile(file.toFile())) {
            for(var e:Collections.list(archive.entries())) try(var in=archive.getInputStream(e)) {
                if(!name.equals(e.getName())) bytes.put(e.getName(),in.readAllBytes());
            }
        }
        Files.delete(file);
        PackBuilder.writeZip(file,bytes);
        Files.writeString(output.resolve("build.json"),json(PackBuilder.receipt(output,target)));
        assertTrue(assertThrows(IOException.class,()->PackBuilder.verify(output)).getMessage().contains(name));
    }

    @Test void rotationAndSpriteRulesFollowEachClient() throws Exception {
        var dir=Files.createDirectory(root.resolve("models"));
        var blocks=new ArrayList<Object>();
        for(int i=0;i<2;i++) blocks.add(map("uuid","c"+i,"from",List.of(i*4,0,0),"to",List.of(i*4+2,2,2),
                "rotation",List.of(0,0,i*12),"faces",map("north",map("texture",0,"uv",List.of(0,0,16,16)))));
        Files.writeString(dir.resolve("test.bbmodel"),json(map("meta",map("format_version","5.0"),
                "resolution",map("width",16,"height",16),"textures",List.of(map("path","test.png")),
                "elements",blocks,"outliner",List.of("c0","c1"))));
        Files.writeString(dir.resolve("test.ui.json"),json(map("backend","native","animation","static")));
        Files.writeString(dir.resolve("test.png.mcmeta"),json(map("animation",map("frametime",3))));
        Path png=dir.resolve("test.png");
        ImageIO.write(new BufferedImage(32,16,BufferedImage.TYPE_INT_RGB),"png",png.toFile());
        for(var target:List.of(PackTarget.MC_1_21_5,PackTarget.MC_1_21_6,PackTarget.MC_1_21_10,PackTarget.MC_1_21_11)) {
            Path output=root.resolve(target.client());
            PackBuilder.build(root,output,options(target),null);
            try(var zip=new ZipFile(output.resolve(PackBuilder.PACK).toFile())) {
                var item=sub(read(zip,BASE+"items/test.json"),"model");
                assertEquals(target==PackTarget.MC_1_21_5?"minecraft:composite":"minecraft:model",item.get("type"));
                if(target!=PackTarget.MC_1_21_5) {
                    var r=sub(obj(rows(read(zip,BASE+"models/item/test.json"),"elements").getLast()),"rotation");
                    assertEquals(12,get(r,target==PackTarget.MC_1_21_11?"z":"angle",0),1e-10);
                }
                assertEquals(3,sub(read(zip,BASE+"textures/item/test.png.mcmeta"),"animation").get("frametime"));
            }
        }
        ImageIO.write(new BufferedImage(16,8,BufferedImage.TYPE_INT_RGB),"png",png.toFile());
        for(var target:List.of(PackTarget.MC_1_21_5,PackTarget.MC_1_21_10)) {
            var path=root.resolve("bad-"+target.client()+".zip");
            var failure=assertThrows(IllegalArgumentException.class,()->PackBuilder.buildNativeOnly(root,path,options(target),null));
            assertTrue(failure.getMessage().contains("divisible by 16"));
            assertFalse(Files.exists(path));
        }
        PackBuilder.buildNativeOnly(root,root.resolve("separate.zip"),options(PackTarget.MC_1_21_11),null);
    }

    @Test void rejectsUnsupportedCombinationsBeforePublishing() throws Exception {
        assertThrows(IllegalArgumentException.class,()->PackTarget.parse("26.4.0"));
        assertThrows(IllegalArgumentException.class,()->PackTarget.parse("1.21.4"));
        assertThrows(IllegalArgumentException.class,()->PackBuilder.build(root,root.resolve("invalid"),
            new PackBuilder.Options(1,900,Duration.ofMinutes(1),256L<<20,null,
                PackBuilder.Profile.MIXED,PackTarget.MC_26_2),null));
        assertThrows(IllegalArgumentException.class,()->PackBuilder.build(root,root.resolve("invalid"),
                new PackBuilder.Options(1,900,Duration.ofMinutes(1),256L<<20,null,
                    PackBuilder.Profile.MIXED,PackTarget.MC_1_21_8),null));
        assertFalse(Files.exists(root.resolve("invalid")));
        assertThrows(IllegalArgumentException.class,()->LegacyNative.validate(map("native_frames",10)));
        assertThrows(IllegalArgumentException.class,()->LegacyNative.validate(
                map("world",map("display",map("fixed",map("scale",2))))));
    }

    @Test void legacyWorldCornersMatchForEveryStaticAndRigidItem() throws Exception {
        gallery();
        Path base=root.resolve("base.zip");
        PackBuilder.buildNativeOnly(root,base,options(PackTarget.MC_26_3),null);
        try(var modern=new ZipFile(base.toFile())) {
            for(var target:PackTarget.values()) {
                Path legacy=root.resolve(target.client()+".zip");
                PackBuilder.buildNativeOnly(root,legacy,options(target),null);
                try(var zip=new ZipFile(legacy.toFile())) {
                    assertTrue(target.matchesMetadata(sub(read(zip,"pack.mcmeta"),"pack")));
                    if(target.sharedAtlas()) {
                        assertEquals("minecraft:composite",sub(read(zip,BASE+"items/manta.json"),"model").get("type"));
                        for(var e:Collections.list(zip.entries())) if(e.getName().endsWith(".png")) {
                            try(var input=zip.getInputStream(e)) {
                                var image=ImageIO.read(input);
                                assertEquals(0,image.getHeight()%16);
                                assertEquals(0,image.getWidth()%16);
                            }
                        }
                    }
                    int count=0;
                    double max=0;
                    for(var e:Collections.list(modern.entries())) if(e.getName().startsWith(BASE+"items/")) {
                        String path=e.getName();
                        var reference=corners(modern,path,false);
                        var actual=corners(zip,path,target.fixed());
                        assertEquals(reference.size(),actual.size(),path);
                        for(double[] corner:reference) {
                            int found=-1;
                            for(int j=0;j<actual.size();j++) {
                                double err=0;
                                for(int i=0;i<3;i++) err=Math.max(err,Math.abs(actual.get(j)[i]-corner[i]));
                                if(err<1e-7) {
                                    found=j;
                                    max=Math.max(max,err);
                                    break;
                                }
                            }
                            assertTrue(found>=0,path);
                            actual.remove(found);
                            count++;
                        }
                    }
                    assertTrue(count>0);
                    System.out.println(target.client()+" Native world corners "+count+", max error in blocks "+max);
                }
            }
        }
    }

    private static List<double[]> corners(ZipFile zip,String path,boolean fixed) throws Exception {
        var item=sub(read(zip,path),"model");
        var corners=new ArrayList<double[]>();
        for(Object part:item.containsKey("models")?rows(item,"models"):List.of(item)) {
            var spec=obj(part);
            assertEquals(!fixed,spec.containsKey("transformation"));
            String name=spec.get("model").toString().split(":")[1];
            var model=read(zip,BASE+"models/"+name+".json");
            var d=fixed?sub(sub(model,"display"),"fixed"):sub(spec,"transformation");
            double[] scale=xyz(d,"scale"),t=xyz(d,"translation");
            for(var raw:rows(model,"elements")) {
                var e=obj(raw);
                double[] lo=xyz(e,"from"),hi=xyz(e,"to");
                var rotation=sub(e,"rotation");
                double[] origin=xyz(rotation,"origin");
                double[] a={get(rotation,"x",0),get(rotation,"y",0),get(rotation,"z",0)};
                if(rotation.containsKey("axis")) a["xyz".indexOf(str(rotation,"axis",""))]=num(rotation.get("angle"));
                for(int c=0;c<8;c++) {
                    double[] p=new double[3];
                    for(int i=0;i<3;i++) p[i]=((c&(1<<i))==0?lo[i]:hi[i])-origin[i];
                    for(int i=0;i<3;i++) rotate(p,i,a[i]);
                    for(int i=0;i<3;i++) p[i]=((p[i]+origin[i])/16-(fixed?.5:0))*scale[i];
                    if(fixed) {
                        var angles=xyz(d,"rotation");
                        for(int i=2;i>=0;i--) rotate(p,i,angles[i]);
                        for(int i=0;i<3;i++) p[i]+=t[i]/16;
                    } else {
                        rotate(p,1,180);
                        for(int i=0;i<3;i++) p[i]+=t[i]-.5;
                    }
                    corners.add(p);
                }
            }
        }
        return corners;
    }

    private static void rotate(double[] p,int axis,double degrees) {
        int j=(axis+1)%3,k=(axis+2)%3;
        double x=p[j],y=p[k],a=Math.toRadians(degrees);
        p[j]=Math.cos(a)*x-Math.sin(a)*y;
        p[k]=Math.sin(a)*x+Math.cos(a)*y;
    }
}

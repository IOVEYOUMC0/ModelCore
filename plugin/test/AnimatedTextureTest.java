package lab.modelcore;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import lab.modelcore.composer.Json;
import lab.modelcore.pack.PackBuilder;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class AnimatedTextureTest {
    @TempDir Path root;
    static final String ASSETS="assets/modelcore/";

    private Path fixture(boolean mixed) throws IOException {
        Path src=Files.createDirectory(root.resolve("models"));
        var image=new BufferedImage(8,4,BufferedImage.TYPE_INT_ARGB);
        for(int y=0;y<4;y++) for(int x=0;x<8;x++) image.setRGB(x,y,x<4?0xffff0000:0xff0000ff);
        for(String id:List.of("red","copy","slow")) {
            ImageIO.write(image,"png",src.resolve(id+".png").toFile());
            Files.writeString(src.resolve(id+".png.mcmeta"),schedule(id.equals("slow")?3:2));
        }
        ImageIO.write(image.getSubimage(0,0,4,4),"png",src.resolve("base.png").toFile());
        var boxes=new ArrayList<Object>();
        var children=new ArrayList<String>();
        var materials=new ArrayList<Object>();
        for(String id:mixed?List.of("red","copy","slow","base"):List.of("red")) {
            int slot=materials.size();
            String idBox="cube"+slot;
            var face=map("texture",slot,"uv",List.of(0,0,4,4));
            boxes.add(map("uuid",idBox,"from",List.of(3*slot,0,-2),"to",List.of(3*slot+2,4,2),
                "faces",map("east",face,"north",face)));
            children.add(idBox);
            materials.add(map("path",id+".png"));
        }
        var anim=map("animation_length",1,"loop",true,"bones",map("pivot",map("position",
            map("0",List.of(0,0,0),"0.5",List.of(0,3,0),"1",List.of(0,0,0)))));
        Files.writeString(src.resolve("test.animation.json"),json(map("animations",map("move",anim))));
        Files.writeString(src.resolve("test.bbmodel"),json(map("meta",map("format_version","5.0"),
            "resolution",map("width",4,"height",4),"textures",materials,"elements",boxes,
            "outliner",List.of(map("uuid","pivot","children",children)))));
        return src;
    }
    private static String schedule(int ticks) {
        return json(map("animation",map("interpolate",true,"frames",List.of(1,map("index",0,"time",ticks)))));
    }
    private static Map<String,Object> read(ZipFile zip,String path) throws IOException {
        var entry=zip.getEntry(ASSETS+path);
        assertNotNull(entry,path);
        try(var in=zip.getInputStream(entry)) { return obj(Json.parse(new String(in.readAllBytes(),UTF_8))); }
    }
    private static void checkMixed(ZipFile zip) throws IOException {
        var model=read(zip,"models/item/test.native.json");
        var slots=sub(model,"textures");
        assertEquals(slots,sub(read(zip,"models/item/native_motion/test.native/0.json"),"textures"));
        assertEquals(slots.get("a0"),slots.get("a1"));
        assertNotEquals(slots.get("a0"),slots.get("a2"));
        assertEquals(2,zip.stream().filter(e->e.getName().endsWith(".png.mcmeta")).count());
        var faces=sub(obj(rows(model,"elements").getFirst()),"faces");
        assertEquals("#d",sub(sub(obj(rows(model,"elements").getLast()),"faces"),"north").get("texture"));
        assertEquals("#a0",sub(faces,"east").get("texture"));
        assertArrayEquals(new double[]{0,0,16,16},vec(sub(faces,"east").get("uv"),4));
        for(String slot:List.of("a0","a2")) {
            String sprite="textures/"+slots.get(slot).toString().substring("modelcore:".length())+".png";
            var animation=sub(read(zip,sprite+".mcmeta"),"animation");
            assertEquals(slot.equals("a0")?2:3,integer(obj(rows(animation,"frames").get(1)).get("time")));
            assertEquals(true,animation.get("interpolate"));
            try(var in=zip.getInputStream(zip.getEntry(ASSETS+sprite))) {
                var img=ImageIO.read(in);
                assertEquals(4,img.getWidth());
                assertEquals(8,img.getHeight());
                assertEquals(0xffff0000,img.getRGB(0,0));
                assertEquals(0xff0000ff,img.getRGB(0,4));
            }
        }
    }
    @Test void animatedEmissiveTexturesShareStripTimingAcrossNativeVariantAndDirectZip() throws Exception {
        var src=fixture(true);
        var file=src.resolve("test.bbmodel");
        var doc=obj(Json.parse(Files.readString(file)));
        obj(rows(doc,"textures").getFirst()).put("render_mode","emissive");
        obj(rows(doc,"elements").get(2)).put("light_emission",5);
        Files.writeString(file,json(doc));
        Files.writeString(src.resolve("test.ui.json"),json(map("native_variant","motion","animation","move",
            "bake_texture_interpolation",true)));
        var options=new PackBuilder.Options(2,900,Duration.ofSeconds(60),256L<<20,root.resolve("cache"));
        Path out=root.resolve("paired"),zip=root.resolve("direct.zip");
        PackBuilder.build(root,out,options,null);
        PackBuilder.buildNativeOnly(root,zip,options,null);
        var caps=ArtifactStore.validate(out).details().get("test.native").capabilities();
        assertTrue(caps.containsAll(List.of("animated_textures","emissive_faces")));
        for(Path path:List.of(zip,out.resolve(PackBuilder.PACK),out.resolve(PackBuilder.MODULE)))
            try(var archive=new ZipFile(path.toFile())) {
                checkMixed(archive);
                var model=read(archive,"models/item/native_motion/test.native/0.json");
                assertEquals(List.of(15,0,5,0),rows(model,"elements").stream()
                    .map(e->integer(obj(e).getOrDefault("light_emission",0))).toList());
            }
    }

    @Test void animatedGroupsSurviveBothExportsCacheAndReload() throws Exception {
        var src=fixture(true);
        Files.writeString(src.resolve("test.ui.json"),json(map("native_variant","motion","animation","move",
            "bake_texture_interpolation",true)));
        var options=new PackBuilder.Options(2,900,Duration.ofSeconds(60),256L<<20,root.resolve("cache"));
        Path cold=root.resolve("cold"),hot=root.resolve("hot"),zip=root.resolve("only.zip");
        assertEquals(0,PackBuilder.build(root,cold,options,null).cacheHits());
        assertEquals(2,PackBuilder.build(root,hot,options,null).cacheHits());
        for(String name:PackBuilder.ARTIFACTS) assertEquals(-1,Files.mismatch(cold.resolve(name),hot.resolve(name)));
        var original=ArtifactStore.validate(cold);
        assertTrue(original.details().get("test.native").capabilities().contains("animated_textures"));
        assertEquals(original.rigVersions(),ArtifactStore.validate(hot).rigVersions());
        PackBuilder.buildNativeOnly(root,zip,options,null);
        for(Path path:List.of(zip,cold.resolve(PackBuilder.PACK),hot.resolve(PackBuilder.MODULE)))
            try(var archive=new ZipFile(path.toFile())) { checkMixed(archive); }
        Files.writeString(src.resolve("slow.png.mcmeta"),schedule(4));
        var changed=root.resolve("changed");
        assertEquals(0,PackBuilder.build(root,changed,options,null).cacheHits());
        assertNotEquals(original.rigVersions(),ArtifactStore.validate(changed).rigVersions());
    }
    @Test void largeRigIndexesSpritesWithoutApplyingManifestLimitToGeometry() throws Exception {
        var src=fixture(false);
        var file=src.resolve("test.bbmodel");
        var doc=obj(Json.parse(Files.readString(file)));
        var elements=rows(doc,"elements");
        var children=rows(obj(rows(doc,"outliner").getFirst()),"children");
        for(int i=1;i<400;i++) {
            var cube=new LinkedHashMap<>(obj(elements.getFirst()));
            cube.put("uuid","cube"+i);
            cube.put("from",List.of(i%20,i/20,-2));
            cube.put("to",List.of(i%20+1,i/20+1,2));
            elements.add(cube);
            children.add(cube.get("uuid"));
        }
        Files.writeString(file,json(doc));
        Files.writeString(src.resolve("test.ui.json"),json(map("backend","native","animation","move","native_motion",true)));
        var output=root.resolve("large");
        PackBuilder.build(root,output,PackBuilder.Options.defaults(),null);
        try(var zip=new ZipFile(output.resolve(PackBuilder.PACK).toFile())) {
            assertTrue(zip.getEntry(ASSETS+"models/item/test.json").getSize()>65536);
        }
        var build=ArtifactStore.validate(output);
        assertEquals(400,build.rigs().get("test").cubes(0).size());
        assertEquals(PackPublisher.hash(output.resolve(PackBuilder.PACK)),build.pack());
    }
    @Test void animatedPrimaryNeedsNoPlaceholderOrShader() throws Exception {
        var src=fixture(false);
        Files.writeString(src.resolve("test.ui.json"),json(map("backend","native","animation","move","native_motion",true)));
        var options=new PackBuilder.Options(1,900,Duration.ofSeconds(60),256L<<20,root.resolve("cache"),
            PackBuilder.Profile.NATIVE_ONLY);
        var output=root.resolve("cold");
        PackBuilder.build(root,output,options,null);
        assertEquals(1,PackBuilder.build(root,root.resolve("hot"),options,null).cacheHits());
        assertEquals(ArtifactStore.validate(output).rigVersions(),ArtifactStore.validate(root.resolve("hot")).rigVersions());
        try(var zip=new ZipFile(output.resolve(PackBuilder.PACK).toFile())) {
            assertEquals(1,zip.stream().filter(e->e.getName().endsWith(".png")).count());
            assertNotNull(zip.getEntry(ASSETS+"textures/item/test.png.mcmeta"));
            assertTrue(zip.stream().noneMatch(e->e.getName().contains("shaders/")));
        }
    }
}

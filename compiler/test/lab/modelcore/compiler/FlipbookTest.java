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

class FlipbookTest {
    @TempDir Path dir;
    Budget budget=new Budget(Duration.ofSeconds(15),64L<<20);

    private void sheet(int cols,int rows,int w,int h,int... colors) throws Exception {
        var image=new BufferedImage(cols*w,rows*h,BufferedImage.TYPE_INT_ARGB);
        for(int y=0;y<image.getHeight();y++) for(int x=0;x<image.getWidth();x++)
            image.setRGB(x,y,colors[(x/w+y/h*cols)%colors.length]);
        ImageIO.write(image,"png",dir.resolve("skin.png").toFile());
        var face=map("uv",List.of(0,0,w,h),"texture",0);
        var box=map("uuid","cube","type","cube","from",List.of(0,0,0),"to",List.of(2,2,2),"faces",map("east",face));
        var doc=map("meta",map("format_version","5.0"),"resolution",map("width",w,"height",h),
            "textures",List.of(map("path","skin.png")),"elements",List.of(box),"outliner",List.of("cube"));
        Files.writeString(dir.resolve("test.bbmodel"),json(doc));
    }
    private Scene read(Map<String,Object> meta,Map<String,Object> options) throws Exception {
        Files.writeString(dir.resolve("skin.png.mcmeta"),json(map("animation",meta)));
        try(var inputs=new Inputs(dir,budget)) {
            var scene=new ModelReader(inputs,dir.resolve("test.bbmodel"),options).load();
            assertTrue(inputs.dependencies.containsKey("skin.png.mcmeta"));
            return scene;
        } finally {
            assertEquals(0,budget.reserved());
        }
    }
    @Test void defaultHorizontalAndSingleDimension() throws Exception {
        sheet(2,1,4,4,0xff123456,0xff556677);
        assertEquals(2,read(map(),map()).textures.getFirst().frames());
        sheet(2,1,2,3,0xff123456,0xff556677);
        var tex=read(map("width",2),map()).textures.getFirst();
        assertEquals(2,tex.pixels().getWidth());
        assertEquals(6,tex.pixels().getHeight());
        assertEquals(0xff556677,tex.pixels().getRGB(0,3));
        sheet(1,2,3,2,0xff123456,0xff556677);
        assertEquals(2,read(map("height",2),map()).textures.getFirst().frames());
        // Width alone uses the full sheet height, even when it is a tall rectangle.
        assertEquals(1,read(map("width",3),map()).textures.getFirst().frames());
    }
    @Test void rectangularGridOrderAndRayData() throws Exception {
        var colors=new int[]{0xff102030,0xff405060,0xff708090,0xffa0b0c0};
        sheet(2,2,3,2,colors);
        var meta=map("width",3,"height",2,"frametime",2,"frames",List.of(3,map("index",2,"time",4),0,1));
        var scene=read(meta,map());
        assertArrayEquals(new double[]{0,0,3,2},scene.boxes.getFirst().faces()[0].uv());
        assertTrue(scene.warnings.isEmpty(),scene.warnings.toString());
        var tile=new RayTile(scene,map(),budget).compile("grid").image();
        int top=ProtocolTest.texel(tile,3,0)&65535;
        assertEquals(5,ProtocolTest.texel(tile,26,0)&255);
        assertEquals(10000,ProtocolTest.texel(tile,48,0));
        int across=ProtocolTest.texel(tile,26,0)>>8&255;
        assertEquals(5,across);
        int f=0;
        for(int i:List.of(3,2,2,0,1)) {
            assertEquals(colors[i],tile.getRGB(1+3*(f%across),top+2*(f/across)));
            f++;
        }
    }
    @Test void packedV5ColumnsFitAnOversizedStripWithoutLosingAnyTexels() throws Exception {
        sheet(1,3,150,141,0xff112233,0x823458ab,0x00734a12);
        var options=map("bake_texture_interpolation",true);
        var scene=read(map("width",150,"height",141,"interpolate",true,"frametime",10),options);
        var strip=scene.textures.getFirst().pixels();
        assertEquals(4230,strip.getHeight());
        var tile=new RayTile(scene,options,budget).compile("large").image();
        int top=ProtocolTest.texel(tile,3,0)&65535;
        int plan=ProtocolTest.texel(tile,26,0),size=ProtocolTest.texel(tile,44,0);
        assertEquals(30,plan&255);
        int across=plan>>8&255;
        assertEquals(6,across);
        assertEquals(150|(141<<8),size);
        assertEquals(20000,ProtocolTest.texel(tile,48,0));
        assertTrue(tile.getHeight()<=1024);
        for(int f=0;f<30;f++)
            assertArrayEquals(strip.getRGB(0,f*141,150,141,null,0,150),
                tile.getRGB(f%across*150,top+f/across*141,150,141,null,0,150));
        assertThrows(IllegalArgumentException.class,()->new RayTile(scene,map("max_size",512),budget).compile("small"));
    }
    @Test void explicitInterpolationIncludesAlphaAndWrap() throws Exception {
        sheet(1,2,2,2,0x00000000,0xffffffff);
        var meta=map("interpolate",true,"frametime",3,"frames",List.of(0,map("index",1,"time",2)));
        assertThrows(IllegalArgumentException.class,()->read(meta,map()));
        var scene=read(meta,map("bake_texture_interpolation",true));
        var tex=scene.textures.getFirst();
        assertEquals(5,tex.frames());
        assertEquals(20,tex.fps());
        int f=0;
        for(int color:new int[]{0x00000000,0x55555555,0xaaaaaaaa,0xffffffff,0x80808080})
            assertEquals(color,tex.pixels().getRGB(0,2*f++));
        var tile=new RayTile(scene,map(),budget).compile("baked").image();
        assertEquals(5,ProtocolTest.texel(tile,26,0)&255);
        assertEquals(20000,ProtocolTest.texel(tile,48,0));
        assertEquals(2,(ProtocolTest.texel(tile,2,0)>>8)&2);
        // Vanilla truncates the 1/6 blend weight to .166 before fragment interpolation.
        var hold=read(map("interpolate",true,"frametime",6),
            map("bake_texture_interpolation",true,"texture_clock",map("mode","hold"))).textures.getFirst();
        assertEquals(0x2a2a2a2a,hold.pixels().getRGB(0,2));
        assertEquals(0xffffffff,hold.pixels().getRGB(0,22));
    }
    @Test void nativeAvoidsTickExpansion() throws Exception {
        sheet(1,2,64,64,0xffaceace,0xffefefef);
        var meta=map("frames",List.of(0,map("index",1,"time",254)));
        var tex=read(meta,map("backend","native")).textures.getFirst();
        assertEquals(128,tex.pixels().getHeight());
        assertEquals(255,read(meta,map()).textures.getFirst().frames());
        meta.put("interpolate",true);
        meta.put("frames",List.of(0,map("index",1,"time",6000)));
        assertEquals(128,read(meta,map("backend","native")).textures.getFirst().pixels().getHeight());
        assertThrows(IllegalArgumentException.class,()->read(meta,map("bake_texture_interpolation",true)));
    }
    @Test void rejectMalformedSidecarsEvenOnStaticImages() throws Exception {
        sheet(1,1,2,2,0xff010203);
        for(var meta:List.of(map("frametime",0),map("height",0),map("width",3),map("frames",List.of()),
                map("frames",List.of(1)),map("frames",List.of("0")),map("frames",List.of(map("index",0,"time",0))),
                map("frames",List.of(map("time",1))),map("interpolate","false"),map("frames",List.of(-1)),
                map("frames",List.of(map("index",0,"duration",4))),map("mode","oneshot"),
                map("frametime",new java.math.BigDecimal("1.00000000000000001")))) {
            var error=assertThrows(IllegalArgumentException.class,()->read(meta,map()),meta.toString());
            assertTrue(error.getMessage().contains("skin.png.mcmeta"));
        }
    }
    @Test void dualAndAttachmentKeepVanillaScheduleWithoutMutatingRay() throws Exception {
        sheet(2,1,3,3,0xff001122,0xffaa9933);
        Files.copy(dir.resolve("test.bbmodel"),dir.resolve("child.bbmodel"));
        var meta=map("interpolate",true,"frametime",2,"frames",List.of(1,map("index",0,"time",3)));
        var opts=map("native_variant","static","bake_texture_interpolation",true,
            "attach",List.of(map("to","root","file","child.bbmodel")));
        var scene=read(meta,opts);
        assertEquals(2,scene.textures.size());
        var expected=new LinkedHashMap<>(meta);
        expected.put("width",3);
        expected.put("height",3);
        for(var tex:scene.textures) {
            assertEquals(expected,tex.animation());
            assertEquals(3,tex.nativePixels().getWidth());
            assertEquals(6,tex.nativePixels().getHeight());
            assertEquals(0xff001122,tex.nativePixels().getRGB(0,0));
            assertEquals(0xffaa9933,tex.nativePixels().getRGB(0,3));
            assertEquals(15,tex.pixels().getHeight());
            assertEquals(0xffaa9933,tex.pixels().getRGB(0,0));
        }
        var nativeOpts=map("backend","native","animation","static");
        var ray=new RayTile(scene,opts,budget).compile("ray");
        assertEquals(5,ProtocolTest.texel(ray.image(),26,0)&255);
        var vanilla=NativeModel.compile("vanilla",scene,nativeOpts,budget);
        assertEquals(6,vanilla.image().getHeight());
        assertEquals(0xff001122,vanilla.image().getRGB(0,0));
        assertThrows(IllegalArgumentException.class,()->new RayTile(scene,nativeOpts,budget));
    }
    @Test void selectedSingleFrameAndManyNativeFrames() throws Exception {
        sheet(2,2,3,2,0xff111111,0xff222222,0xff333333,0xff444444);
        for(String backend:List.of("ray","native","mesh")) {
            var tex=read(map("width",3,"height",2,"frames",List.of(2)),map("backend",backend)).textures.getFirst();
            assertEquals(1,tex.frames());
            assertTrue(tex.animation().isEmpty());
            assertSame(tex.pixels(),tex.nativePixels());
            assertEquals(0xff333333,tex.pixels().getRGB(1,1));
        }
        sheet(1,256,2,2,0xff123456,0xff876543);
        assertThrows(IllegalArgumentException.class,()->read(map(),map()));
        var tex=read(map(),map("backend","native")).textures.getFirst();
        assertEquals(256,tex.frames());
        assertSame(tex.pixels(),tex.nativePixels());
        assertEquals(0xff876543,tex.nativePixels().getRGB(1,511));
    }
    @Test void budgetAndCancellationDuringRepacking() throws Exception {
        sheet(1,2,128,128,0xff123456,0xff654321);
        budget=new Budget(Duration.ofSeconds(15),16L<<20);
        var meta=map("frames",List.of(0,map("index",1,"time",254)));
        var error=assertThrows(IllegalArgumentException.class,()->read(meta,map()));
        assertTrue(error.getMessage().contains("budget"));
        assertEquals(2,read(meta,map("backend","native")).textures.getFirst().frames());
        var source=new BufferedImage(8,4,BufferedImage.TYPE_INT_ARGB) {
            @Override public int[] getRGB(int x,int y,int w,int h,int[] dst,int off,int stride) {
                if(y==1) budget.cancel();
                return super.getRGB(x,y,w,h,dst,off,stride);
            }
        };
        var schedule=Flipbook.read(map(),map(),8,4,1,"",map());
        try(var inputs=new Inputs(dir,budget)) {
            assertThrows(java.util.concurrent.CancellationException.class,()->schedule.texture(inputs,source,1,1));
        }
        assertEquals(0,budget.reserved());
    }
    @Test void meshAndWardrobeRejectMotion() throws Exception {
        sheet(2,1,4,4,0xff123456,0xff654321);
        var options=map("backend","mesh");
        var scene=read(map(),options);
        assertThrows(IllegalArgumentException.class,()->new RayTile(scene,options,budget).compile("mesh"));
        assertThrows(IllegalArgumentException.class,()->Wardrobe.compile(dir,"test.bbmodel",map("version",1,"attach","head"),budget));
    }
    @Test void repeatedFrameDurationsCompressOnlyAtAnExactV5Rate() throws Exception {
        sheet(1,2,8,8,0xff123456,0xff654321);
        var frames=new ArrayList<Integer>();
        frames.addAll(Collections.nCopies(100,0));
        frames.addAll(Collections.nCopies(100,1));
        var scene=read(map("frames",frames),map("native_variant","static"));
        var tex=scene.textures.getFirst();
        assertEquals(2,tex.frames());
        assertEquals(.2,tex.fps());
        assertEquals(frames,tex.animation().get("frames"));
        assertSame(tex.nativePixels(),tex.pixels());
        var tile=new RayTile(scene,map(),budget).compile("repeated").image();
        assertEquals(200,ProtocolTest.texel(tile,48,0));
        assertEquals(2,ProtocolTest.texel(tile,26,0)&255);
        var thirds=read(map("frames",List.of(0,0,0,1,1,1)),map()).textures.getFirst();
        // Rounding 20/3 to 6.667 fps would introduce drift.
        assertEquals(6,thirds.frames());
        assertEquals(20,thirds.fps());
    }
    private boolean nativeTranslucent(Map<String,Object> meta) throws Exception {
        var options=map("backend","native","animation","static");
        var product=NativeModel.compile("alpha",read(meta,options),options,budget);
        return flag(sub(product.report(),"capabilities"),"translucent_texture",false);
    }
    @Test void vanillaInterpolatesBetweenScheduledAlphaMasksOnly() throws Exception {
        int opaque=0xff123456,clear=0x00123456;
        sheet(1,3,2,2,opaque,opaque,clear);
        assertTrue(nativeTranslucent(map("frametime",2,"interpolate",true)));
        assertFalse(nativeTranslucent(map("frametime",1,"interpolate",true)));
        assertFalse(nativeTranslucent(map("frametime",2,"interpolate",false)));
        assertFalse(nativeTranslucent(map("frametime",2,"interpolate",true,"frames",List.of(1,0))));
        // The only long transition goes from 0 to 1, whose alpha masks are identical.
        assertFalse(nativeTranslucent(map("interpolate",true,"frames",List.of(map("index",0,"time",2),1,2))));
        // Interpolation from the last row back to the first is part of the loop.
        assertTrue(nativeTranslucent(map("interpolate",true,"frames",List.of(0,1,map("index",2,"time",6000)))));
        sheet(1,2,2,2,opaque,opaque);
        var image=ImageIO.read(dir.resolve("skin.png").toFile());
        image.setRGB(0,0,clear);
        image.setRGB(0,2,clear);
        ImageIO.write(image,"png",dir.resolve("skin.png").toFile());
        assertFalse(nativeTranslucent(map("interpolate",true,"frametime",4)));
        image.setRGB(0,2,opaque);
        image.setRGB(1,3,clear);
        ImageIO.write(image,"png",dir.resolve("skin.png").toFile());
        assertTrue(nativeTranslucent(map("interpolate",true,"frametime",4)));
    }
    @Test void validateTheActualSidecarSection() {
        NativeModel.validateAnimation(map("animation",map()),4,8);
        assertThrows(IllegalArgumentException.class,()->NativeModel.validateAnimation(map(),4,8));
        assertThrows(IllegalArgumentException.class,()->NativeModel.validateAnimation(map("frames",List.of(1,0)),4,8));
        assertThrows(IllegalArgumentException.class,()->NativeModel.validateAnimation(map("animation",map("frames",List.of(0,2))),4,8));
    }
}

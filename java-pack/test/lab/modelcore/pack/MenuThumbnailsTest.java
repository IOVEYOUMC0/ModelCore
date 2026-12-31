package lab.modelcore.pack;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import lab.modelcore.composer.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.pack.PackBuilder.*;
import static org.junit.jupiter.api.Assertions.*;

class MenuThumbnailsTest {
    @Test void staticNativePortraitRespectsMarginsAndWorksFromCache(@TempDir Path project) throws Exception {
        var folder=Files.createDirectories(project.resolve("blueprints"));
        Files.writeString(folder.resolve("worker.geo.json"),"""
            {"format_version":"1.12.0","minecraft:geometry":[{
              "description":{"identifier":"geometry.worker","texture_width":32,"texture_height":32},
              "bones":[{"name":"body","pivot":[0,0,0],
                "cubes":[{"origin":[-1,0,-1],"size":[2,9,2],"uv":[0,0]}]}]}]}
            """);
        var skin=new BufferedImage(32,32,BufferedImage.TYPE_INT_ARGB);
        for(int y=0;y<32;y++) for(int x=0;x<32;x++) skin.setRGB(x,y,0xff357acc);
        assertTrue(ImageIO.write(skin,"png",folder.resolve("worker.png").toFile()));
        var options=new Options(1,900,Duration.ofMinutes(1),128L<<20,project.resolve("cache"),Profile.NATIVE_ONLY);
        var source=folder.resolve("worker.ui.json");
        Files.writeString(source,"{\"menu_thumbnail\":true}");
        var out=project.resolve("out");
        build(project,out,options,null);
        var warm=project.resolve("warm");
        assertEquals(1,build(project,warm,options,null).cacheHits());
        assertEquals(-1,Files.mismatch(out.resolve(PACK),warm.resolve(PACK)));
        var row=obj(list(Json.parse(Files.readString(out.resolve(REPORT)))).getFirst());
        var preview=sub(row,"menu_preview");
        assertEquals(true,preview.get("thumbnail"));
        assertTrue(rows(preview,"limitations").contains("no_action_playback"));
        for(String artifact:new String[]{PACK,MODULE}) try(var zip=new ZipFile(out.resolve(artifact).toFile())) {
            var texture=zip.getEntry(PREFIX+"textures/menu/worker.png");
            var font=zip.getEntry(PREFIX+"font/menu/worker.json");
            assertEquals(integer(preview.get("bytes")),texture.getSize()+font.getSize());
            var image=ImageIO.read(zip.getInputStream(texture));
            int bottom=-1,top=72,right=0;
            for(int y=0;y<72;y++) for(int x=0;x<72;x++) if(image.getRGB(x,y)!=0) {
                assertEquals(0xff357acc,image.getRGB(x,y));
                top=Math.min(top,y); bottom=Math.max(bottom,y);right=Math.max(right,x+1);
            }
            assertTrue(top>=7 && bottom>=64 && bottom<=65);
            var providers=rows(obj(Json.parse(new String(zip.getInputStream(font).readAllBytes(),UTF_8))),"providers");
            var steps=sub(obj(providers.getLast()),"advances");
            for(int i=0;i<3;i++) {
                var glyph=obj(providers.get(i));
                int height=i==0?90:36;
                assertEquals(height,glyph.get("height"));
                assertEquals(-Math.round(right*height/72f)-1,steps.get(Character.toString(0xe110+i)));
            }
        }
        Files.writeString(source,"{\"menu_thumbnail\":true,\"menu_thumbnail_yaw\":90}");
        var turned=project.resolve("turned");
        build(project,turned,options,null);
        var report=obj(list(Json.parse(Files.readString(turned.resolve(REPORT)))).getFirst());
        assertEquals(90.0,get(sub(report,"menu_preview"),"yaw",-1.0));
        try(var original=new ZipFile(out.resolve(PACK).toFile()); var rotated=new ZipFile(turned.resolve(PACK).toFile())) {
            String path=PREFIX+"textures/menu/worker.png";
            assertFalse(java.util.Arrays.equals(original.getInputStream(original.getEntry(path)).readAllBytes(),
                rotated.getInputStream(rotated.getEntry(path)).readAllBytes()));
        }
    }
}

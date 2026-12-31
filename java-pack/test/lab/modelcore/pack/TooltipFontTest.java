package lab.modelcore.pack;

import java.io.ByteArrayInputStream;
import java.util.HashSet;
import javax.imageio.ImageIO;
import lab.modelcore.composer.Json;
import org.junit.jupiter.api.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class TooltipFontTest {
    @Test void bitmapMasksMatchTooltipLayout() throws Exception {
        var assets=TooltipFont.files();
        var definition=obj(Json.parse(new String(assets.get("assets/modelcore/font/tooltip.json"),UTF_8)));
        var seen=new HashSet<Integer>();
        for(var raw:rows(definition,"providers")) {
            var provider=obj(raw);
            if("space".equals(provider.get("type"))) {
                var steps=obj(provider.get("advances"));
                assertEquals(22,steps.size());
                for(int i=0;i<11;i++) for(int sign:new int[]{-1,1}) {
                    int code=(sign>0?0xe500:0xe510)+i;
                    assertTrue(seen.add(code));
                    assertEquals(sign*(1<<i)/2048.,((Number)steps.get(Character.toString(code))).doubleValue());
                }
                continue;
            }
            assertEquals("bitmap",provider.get("type"));
            assertEquals(7,provider.get("ascent")); // GlyphBitmap.getTop() = 7 - ascent
            var file=provider.get("file").toString().replace("modelcore:","assets/modelcore/textures/");
            var image=ImageIO.read(new ByteArrayInputStream(assets.get(file)));
            var grid=rows(provider,"chars");
            int columns=grid.getFirst().toString().length();
            int width=image.getWidth()/columns,height=integer(provider.get("height"));
            assertEquals(width*columns,image.getWidth());
            assertEquals(height*grid.size(),image.getHeight()); // 1:1 pixel scale
            assertTrue(width<=256 && height<=256);
            for(int row=0;row<grid.size();row++) {
                var line=grid.get(row).toString();
                assertEquals(columns,line.length());
                for(int col=0;col<columns;col++) {
                    int code=line.charAt(col);
                    assertTrue(seen.add(code));
                    int index=code-switch(row) { case 0 -> 0xe300; case 1 -> 0xe400; default -> 0xe600; };
                    assertTrue(index>=0 && index<128);
                    int h=8+10*(index/8);
                    assertTrue(h<=height);
                    // BitmapProvider uses the rightmost opaque pixel plus one for advance.
                    assertEquals(1<<(index%8),width);
                    for(int y=0;y<height;y++) {
                        boolean edge=y==0 || y==h-1;
                        boolean visible=y<h && (row==0 || (row==1)==edge);
                        for(int x=0;x<width;x++)
                            assertEquals(visible?0xffffffff:0,image.getRGB(col*width+x,row*height+y));
                    }
                }
            }
        }
        assertEquals(3*128+22,seen.size());
    }
}

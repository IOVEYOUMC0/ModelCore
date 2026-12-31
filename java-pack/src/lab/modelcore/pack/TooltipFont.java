package lab.modelcore.pack;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lab.modelcore.compiler.Budget;
import static lab.modelcore.compiler.Data.*;

/** Tintable tooltip fills and horizontal edges. Only the masks vary, never the model or tint. */
final class TooltipFont {
    private TooltipFont() {}
    private static volatile Map<String,byte[]> cached;

    static Map<String,byte[]> files() throws IOException {
        var ready=cached;
        if(ready!=null) return ready;
        // Generate into private storage so cancellation cannot publish a partial font.
        var files=new TreeMap<String,byte[]>();
        var providers=new ArrayList<Object>();
        for(int band=0;band<2;band++) for(int power=0;power<8;power++) {
            Budget.poll();
            int width=1<<power, height=78+80*band;
            // Each glyph has exactly its requested pixel width. A single oversized
            // cell for all widths would waste most of the 256px font atlas.
            int columns=8;
            var image=new BufferedImage(width*columns,height*3,BufferedImage.TYPE_INT_ARGB);
            var fill=new StringBuilder();
            var edges=new StringBuilder();
            var inside=new StringBuilder();
            var white=new int[width];
            Arrays.fill(white,0xffffffff);
            for(int column=0;column<columns;column++) {
                int index=band*8+column;
                int pixels=8+index*10;
                int code=index*8+power;
                fill.append((char)(0xe300+code));
                edges.append((char)(0xe400+code));
                inside.append((char)(0xe600+code));
                for(int y=0;y<pixels;y++) {
                    image.setRGB(column*width,y,width,1,white,0,width);
                    int mask=(y==0 || y==pixels-1)?1:2;
                    image.setRGB(column*width,mask*height+y,width,1,white,0,width);
                }
            }
            String path="gui/tooltip_"+(band*8+power)+".png";
            files.put(PackBuilder.PREFIX+"textures/"+path,PackBuilder.png(image));
            // BitmapProvider adds one pixel of advance; GlyphBitmap.top = 7 - ascent.
            providers.add(map("type","bitmap","file","modelcore:"+path,"height",height,
                "ascent",7,"chars",List.of(fill.toString(),edges.toString(),inside.toString())));
        }
        // Opposite advances cancel for line layout. The sprite between them carries
        // a subpixel position code which the GUI vertex shader maps back to whole pixels.
        var steps=new TreeMap<String,Double>();
        for(int i=0;i<11;i++) {
            steps.put(Character.toString(0xe500+i),(1<<i)/2048.);
            steps.put(Character.toString(0xe510+i),-(1<<i)/2048.);
        }
        providers.add(map("type","space","advances",steps));
        files.put(PackBuilder.PREFIX+"font/tooltip.json",
            compactJson(map("providers",providers)).getBytes(StandardCharsets.UTF_8));
        var result=Map.copyOf(files);
        cached=result;
        return result;
    }
}

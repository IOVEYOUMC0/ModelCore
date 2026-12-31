package lab.modelcore.pack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.MenuPortrait;
import lab.modelcore.compiler.Scene;
import static lab.modelcore.compiler.Data.*;

/** Optional post-cache artifacts. Never inject font data into the Native frame cache. */
final class MenuThumbnails {
    private MenuThumbnails() {}

    static void add(Scene scene,PackBuilder.Model model,Map<String,Object> report,Map<String,byte[]> assets,
                    Budget worker) throws IOException {
        boolean animated="ray".equals(report.get("backend")) && flag(sub(report,"capabilities"),"gui",false);
        boolean requested=flag(model.options(),"menu_thumbnail",false);
        if(!requested && !animated) return;
        var limitations=new ArrayList<>(List.of("item_icons_only","no_node_overrides"));
        var menu=map("dynamic",animated,"thumbnail",false,"limitations",limitations);
        if(!animated) limitations.add("no_action_playback");
        report.put("menu_preview",menu);
        if(!requested) {
            limitations.add("thumbnail_disabled");
            return;
        }
        try(var reserved=worker.reserve((1L<<20)+256L*scene.bones.size())) {
            double yaw=get(model.options(),"menu_thumbnail_yaw",18.0);
            var image=MenuPortrait.render(scene,yaw);
            if(model.options().containsKey("menu_thumbnail_yaw")) menu.put("yaw",yaw);
            if(image==null) {
                limitations.add("empty_bind_pose");
                return;
            }
            int width=0;
            for(int y=0;y<image.getHeight();y++) for(int x=width;x<image.getWidth();x++)
                if((image.getRGB(x,y)>>>24)>0) width=x+1;
            String name="menu/"+model.tag();
            byte[] png=PackBuilder.png(image);
            var providers=new ArrayList<Object>();
            // BitmapProvider advances by round(lastNonTransparentX * scale) + 1.
            // Use a compensating space, keeping every sprite anchored to the title origin.
            var steps=new TreeMap<String,Integer>();
            for(int i=0;i<8;i++) {
                steps.put(Character.toString(0xe200+i),1<<i);
                steps.put(Character.toString(0xe210+i),-(1<<i));
            }
            for(int index=0;index<3;index++) {
                int height=index==0?90:36;
                int top=switch(index) { case 0 -> 0; case 1 -> 11; default -> 47; };
                providers.add(map("type","bitmap","file","modelcore:"+name+".png","height",height,
                    "ascent",7-top,"chars",List.of(Character.toString(0xe100+index))));
                steps.put(Character.toString(0xe110+index),-1-Math.round((float)height*width/image.getHeight()));
            }
            providers.add(map("type","space","advances",steps));
            byte[] font=compactJson(map("providers",providers)).getBytes(StandardCharsets.UTF_8);
            assets.put(PackBuilder.PREFIX+"textures/"+name+".png",png);
            assets.put(PackBuilder.PREFIX+"font/"+name+".json",font);
            menu.put("thumbnail",true);
            menu.put("bytes",png.length+font.length);
            menu.put("pose","bind");
            limitations.add("thumbnail_static_first_texture_frame");
        }
    }
}

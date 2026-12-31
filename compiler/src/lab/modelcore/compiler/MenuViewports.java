package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.compiler.Tape.rgb;

/** V5 optional Ray viewport table. The ordered IDs in the report index the same eight-word records. */
final class MenuViewports {
    private MenuViewports() {}
    private static final Set<String> KEYS=Set.of("id","x","y","width","height","padding","outline_width",
        "offset_x","offset_y","auto_fit","tint","dim","locator","ping_pong","color","background","opacity","clip",
        "follow_fixed_scale","effect","surface_alpha","section","allow_flash","cycles_per_minute");
    // 0 is the original rendering path. These codes occupy spare viewport words only.
    private static final List<String> EFFECTS=List.of("none","pulse","flow","hide","emissive",
        "fault","fade","translucent","outside");

    static List<String> write(Map<String,Object> options,Tape tape,int[] head) {
        if(!options.containsKey("menu_viewports")) return List.of();
        require("ray".equals(str(options,"backend","ray")),"menu_viewports requires backend=ray");
        var profiles=rows(options,"menu_viewports");
        require(!profiles.isEmpty() && profiles.size()<=16,"menu_viewports requires 1..16 entries");
        var names=new LinkedHashSet<String>();
        int at=tape.alloc(1+8*profiles.size());
        require(at>0,"Viewport table must follow geometry");
        head[53]=at;
        tape.data[at++]=profiles.size();
        for(int i=0;i<profiles.size();i++) {
            try {
                var row=obj(profiles.get(i));
                for(String key:row.keySet()) require(KEYS.contains(key),"Unknown viewport option "+key);
                require(row.get("id") instanceof String id && id.matches("[a-z0-9_.-]{1,48}") && names.add(id),
                    "Invalid or duplicate viewport id "+row.get("id"));
                encode(row,tape.data,at);
                if((tape.data[at+7]&254)!=0) require(flag(options,"component_selection",false),
                    "Effects and sections require component_selection");
                at+=8;
            } catch(IllegalArgumentException bad) {
                throw new IllegalArgumentException("menu_viewports["+i+"]: "+bad.getMessage(),bad);
            }
        }
        return List.copyOf(names);
    }

    private static int number(String key,Object value,int min,int max) {
        require(value instanceof Number n && n.doubleValue()==n.intValue() && n.intValue()>=min && n.intValue()<=max,
            key+" must be an integer in "+min+".."+max);
        return ((Number)value).intValue();
    }

    /** Visible bounds, read back from the exact record sent to the client. */
    static boolean effects(Tape tape,int[] head) {
        int base=head[53];
        for(int i=0;i<tape.data[base];i++) if((tape.data[base+8+8*i]&254)!=0) return true;
        return false;
    }
    static List<List<Integer>> regions(Tape tape,int[] head) {
        var result=new ArrayList<List<Integer>>();
        int base=head[53];
        for(int i=0;i<tape.data[base];i++) {
            int at=base+1+8*i;
            int pos=tape.data[at], size=tape.data[at+1], lo=tape.data[at+5], hi=tape.data[at+6];
            int x=(pos&255)-128,y=((pos>>8)&255)-128;
            result.add(List.of(x+(lo&255),y+((lo>>8)&255),x+(size&255)-(hi&255),
                y+((size>>8)&255)-((hi>>8)&255)));
        }
        return List.copyOf(result);
    }
    private static int signed(Map<String,Object> row,String key) {
        return 128+number(key,row.getOrDefault(key,0),-128,127);
    }
    private static int color(String key,Object value) {
        require(value instanceof String s && s.matches("#[0-9A-Fa-f]{6}"),key+" must be #RRGGBB");
        int c=Integer.parseInt(((String)value).substring(1),16);
        return rgb(c>>16,(c>>8)&255,c&255);
    }
    private static void encode(Map<String,Object> row,int[] out,int at) {
        int w=number("width",row.getOrDefault("width",90),8,255);
        int h=number("height",row.getOrDefault("height",90),8,255);
        var clip=list(row.getOrDefault("clip",List.of(0,0,0,0)));
        require(clip.size()==4,"clip must be [left,top,right,bottom]");
        int left=number("clip left",clip.get(0),0,w-1),top=number("clip top",clip.get(1),0,h-1);
        int right=number("clip right",clip.get(2),0,w-1-left),bottom=number("clip bottom",clip.get(3),0,h-1-top);
        int limit=(Math.min(w-left-right,h-top-bottom)-1)/2;
        int padding=number("padding",row.getOrDefault("padding",Math.min(4,limit)),0,limit);
        int thickness=number("outline_width",row.getOrDefault("outline_width",1),1,4);
        int flags=(flag(row,"auto_fit",true)?1:0)|(flag(row,"tint",false)?2:0)
            |(flag(row,"dim",false)?4:0)|(flag(row,"locator",false)?8:0)|(flag(row,"ping_pong",false)?16:0);
        Object background=row.getOrDefault("background","transparent");
        boolean clear="transparent".equals(background);
        int opacity=number("opacity",row.getOrDefault("opacity",clear?0:255),0,255);
        out[at]=rgb(signed(row,"x"),signed(row,"y"),padding);
        out[at+1]=rgb(w,h,thickness);
        out[at+2]=rgb(signed(row,"offset_x"),signed(row,"offset_y"),flags);
        out[at+3]=color("color",row.getOrDefault("color","#FFD54A"));
        out[at+4]=clear?0:color("background",background);
        out[at+5]=rgb(left,top,opacity);
        out[at+6]=rgb(right,bottom,0);
        out[at+7]=flag(row,"follow_fixed_scale",false)?1:0;
        int mode=EFFECTS.indexOf(str(row,"effect","none"));
        require(mode>=0,"Unknown effect "+row.get("effect"));
        int axis=0,position=0;
        if(row.containsKey("section")) {
            var plane=obj(row.get("section"));
            require(Set.of("axis","at","keep").containsAll(plane.keySet()),"Unknown section option");
            axis=1+List.of("x","y","z").indexOf(str(plane,"axis",""));
            String side=str(plane,"keep","low");
            double fraction=get(plane,"at",.5);
            require(axis>0 && Set.of("low","high").contains(side) && fraction>=0 && fraction<=1,
                "Expected axis x/y/z, keep low/high and at in 0..1");
            if(side.equals("high")) axis+=3;
            position=(int)Math.round(fraction*255);
        }
        require(mode==5 || !row.containsKey("allow_flash"),"allow_flash applies only to fault");
        boolean animated=mode==1 || mode==2 || mode==5 || mode==6;
        require(animated || !row.containsKey("cycles_per_minute"),"Expected an animated effect");
        require(mode==6 || mode==7 || !row.containsKey("surface_alpha"),"surface_alpha needs fade or translucent");
        int alpha=mode==6 || mode==7?number("surface_alpha",row.getOrDefault("surface_alpha",96),0,255):0;
        int speed=animated?number("cycles_per_minute",row.getOrDefault("cycles_per_minute",30),1,90):0;
        if(mode==5 && !flag(row,"allow_flash",false)) { mode=4; speed=0; }
        out[at+6]|=speed<<16;
        out[at+7]|=mode<<1 | axis<<5 | alpha<<8 | position<<16;
    }
}

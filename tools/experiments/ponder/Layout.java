package liveqa;

import com.google.gson.Gson;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import lab.modelcore.api.SceneAnnotation;
import lab.modelcore.api.SceneAnnotation.Region;

/** Bake server layout into a table for moving anchors. No client font or Minecraft classes on this path. */
final class Layout {
    static final int WIDTH=162, TOP=12, BOTTOM=79, GRID=82;
    record Text(String style,String title,String body,boolean near,boolean second) {}
    record Request(Map<String,Glyphs.Font> fonts, Map<String,Glyphs.Style> styles,LinkedHashMap<String,Text> texts) {}
    record Box(Glyphs.Message message,int left,int top,int table) {}
    record Shape(int width,int height,int margin,int dx,int dy,int top,int right,int bottom) {}
    static Region place(int left,int top,int w,int h,int margin,List<Region> avoid){
        var note=new SceneAnnotation("lesson",SceneAnnotation.Shape.TEXT,SceneAnnotation.Anchor.VIEWPORT,
            left-4,top-TOP-margin+h+4,0,w,h,true);
        // The layout API places the bottom edge four pixels above its seed. Reserve those four pixels.
        int bottom=BOTTOM-TOP-2*margin;
        var blocked=new ArrayList<>(avoid);
        blocked.add(new Region(0,bottom,WIDTH,bottom+4,0));
        var r=note.layout(null,null,null,1,WIDTH-margin,bottom+4,false,blocked);
        return r.map(SceneAnnotation.Label::box).map(b->new Region(b.left(),TOP+margin+b.top(),
            b.right(),TOP+margin+b.bottom(),0)).orElse(null);
    }
    static Region moving(int x,int y,Shape a){
        int left=Math.clamp(Math.round(55+.36f*x)+a.dx,x+5,a.right-a.margin-a.width);
        int limit=a.bottom-a.margin-a.height;
        int top=Math.clamp(y-a.height/2+a.dy,a.top+a.margin,limit);
        return place(left,top,a.width,a.height,a.margin,List.of(new Region(x-4,0,x+4,BOTTOM,0)));
    }
    private static void writeTable(DataOutputStream stream,Shape s)throws IOException{
        for(int y=TOP;y<BOTTOM;y++)for(int x=0;x<GRID;x++) {
            Region box=x+5+s.width+s.margin>s.right?null:moving(x,y,s);
            if(box!=null && (box.left()<x+4 || box.right()>s.right-s.margin || box.top()<s.top+s.margin
                    || box.bottom()>s.bottom-s.margin))throw new AssertionError("Reserved space at "+x+","+y);
            stream.writeByte(box==null?255:(int)box.left());
            stream.writeByte(box==null?255:(int)box.top());
        }
    }
    static Map<String,Box> compile(Request request,DataOutputStream stream)throws IOException{
        var tables=new LinkedHashMap<Shape,Integer>();
        var boxes=new LinkedHashMap<String,Box>();
        var reserved=new ArrayList<Region>();
        for(var entry:request.texts.entrySet()){
            var item=entry.getValue();
            var style=Objects.requireNonNull(request.styles.get(item.style));
            var message=Glyphs.encode(request.fonts.get(style.font()),style,item.title,item.body);
            if(message.clipped() || message.missing()>0)
                throw new IllegalArgumentException("Cannot fit "+entry.getKey()+": "+message.rows()+" missing="+message.missing());
            int w=message.width(),h=message.height(),m=style.margin();
            if(!item.second)reserved.clear();
            int top=style.top();
            if(item.second){
                if(reserved.isEmpty())throw new IllegalArgumentException("No preceding caption");
                top=(int)reserved.getFirst().bottom()+TOP+m;
            }
            var box=place(style.left(),top,w,h,m,reserved);
            if(box==null || box.left()!=style.left() || box.top()!=top || box.bottom()+m>style.area()[3])
                throw new IllegalArgumentException("No free caption region: "+entry.getKey()+" "+box);
            reserved.add(new Region(box.left()-m,box.top()-TOP-2*m,box.right()+m,box.bottom()-TOP,0));
            var shape=new Shape(w,h,m,style.offsetX(),style.offsetY(),style.area()[1],style.area()[2],style.area()[3]);
            int index=item.near?tables.computeIfAbsent(shape,unused->tables.size()):255;
            boxes.put(entry.getKey(),new Box(message,(int)box.left(),(int)box.top(),index));
        }
        if(tables.size()>=255)throw new IllegalArgumentException("Too many near-caption shapes");
        for(var shape:tables.keySet())writeTable(stream,shape);
        return boxes;
    }
    public static void main(String[] args)throws Exception{
        Path dir=Path.of(args[0]);
        var gson=new Gson();
        var data=gson.fromJson(Files.readString(dir.resolve("layout-input.json")),Request.class);
        try(var stream=new DataOutputStream(Files.newOutputStream(dir.resolve("layout.bin")))) {
            Files.writeString(dir.resolve("layout.json"),gson.toJson(compile(data,stream)));
        }
    }
}

package liveqa;

import java.util.*;
import org.bukkit.Color;

/** Shared metrics for compiled captions and server-generated messages. Widths are GUI pixels. */
final class Glyphs {
    record Font(Map<Integer,Integer> glyphs,int[] advances,int capacity) {
        int index(int cp){return glyphs.getOrDefault(cp,glyphs.get((int)'?'));}
        int width(int index,int size){return (advances[index]*size+4)/8;}
        int radix(){return advances.length+100;} // 100 paired decimal tokens after the actual glyphs
    }
    record Style(String font,int titleSize,int bodySize,int tracking,int leading,int maxLines,String align,
                 String titleAlign,int reserveDigits,int width,int height,int minWidth,int maxWidth,
                 int padding,int margin,int offsetX,int offsetY,int border,boolean shadow,boolean snap,
                 int[] area) {
        int bodyTop(){return padding+titleSize+3;}
        int lineHeight(){return bodySize+leading;}
        int available(){return (width>0?width:maxWidth)-2*padding;}
        int rows(){
            int maxH=height>0?height:area[3]-area[1]-2*margin-offsetY;
            return Math.min(maxLines,Math.max(0,(maxH-padding-bodyTop()+leading)/lineHeight()));
        }
        int left(){return area[0]+margin+offsetX;}
        int top(){return area[1]+margin+offsetY;}
        void validate(){
            if(area==null || area.length!=4 || area[0]<83 || area[1]<12 || area[2]>162 || area[3]>79 ||
               area[0]>=area[2] || area[1]>=area[3] ||
               titleSize<6 || titleSize>16 || bodySize<6 || bodySize>14 || tracking<0 || tracking>4 ||
               leading<0 || leading>8 || maxLines<1 || maxLines>5 || reserveDigits<0 || reserveDigits>8 ||
               minWidth<12 || maxWidth<minWidth || maxWidth>79 || width<0 ||
               (width>0 && (width<minWidth || width>maxWidth)) || height<0 || padding<1 || padding>12 ||
               margin<0 || margin>32 || Math.abs((long)offsetX)>79 || Math.abs((long)offsetY)>67 ||
               height>67 || border<0 || border>padding || available()<bodySize || rows()<1 ||
               left()<area[0] || top()<area[1] || left()+(width==0?maxWidth:width)+margin>area[2] ||
               top()+height+margin>area[3] || !Set.of("left","center","right").contains(align) ||
               !Set.of("left","center","right").contains(titleAlign))
                throw new IllegalArgumentException("Caption exceeds the panel, touches controls or has invalid metrics: "+this);
        }
    }
    record Mark(int id,int x,int row,int advance) {}
    record Message(int width,int height,List<Mark> marks,List<String> rows,int missing,boolean clipped) {
        List<Color> words(Font font,Style style){
            // Both title and body are runtime text. The first extra quad is the actual, measured box.
            var pixels=new ArrayList<Color>(marks.size()+1);
            pixels.add(Color.fromRGB(width | height<<8));
            for(int i=0;i<marks.size();i++){
                var m=marks.get(i);
                int index=m.id;
                if(i+1<marks.size()){
                    var next=marks.get(i+1);
                    int a=digit(font,index),b=digit(font,next.id);
                    int size=m.row==0?style.titleSize:style.bodySize;
                    if(a>=0 && b>=0 && next.row==m.row && font.width(index,size)==font.width(font.index('0'),size)
                       && next.x==m.x+font.width(index,size)+style.tracking){
                        index=font.advances.length+10*a+b;
                        i++;
                    }
                }
                long word=index+((long)m.x+80L*m.row)*font.radix();
                if(m.x<0 || m.x>=80 || m.row>5 || index<=0 || word>0xffffff)
                    throw new IllegalArgumentException("Glyph field overflow");
                pixels.add(Color.fromRGB((int)word));
            }
            if(pixels.size()>1+font.capacity)throw new IllegalStateException("Caption capacity");
            return List.copyOf(pixels);
        }
        private static int digit(Font f,int id){
            int n=id-f.index('0');
            return n>=0 && n<=9 && id==f.index('0'+n)?n:-1;
        }
    }
    private record Cell(int cp,int id,int pad,int width,boolean missing) {}
    private static final class Line {
        final List<Cell> cells=new ArrayList<>();
        int width;
        void add(Cell c,int tracking){width+=c.pad+c.width+(cells.isEmpty()?0:tracking);cells.add(c);}
        void pop(int tracking){
            Cell c=cells.removeLast();
            width-=c.pad+c.width+(cells.isEmpty()?0:tracking);
        }
        void trim(int tracking){while(!cells.isEmpty() && cells.getLast().cp==' ')pop(tracking);}
        // Prefer a whole word. When the glyph budget ends inside the first word on a new
        // line, move the ellipsis to the preceding body line instead of showing a fragment.
        boolean ellipsis(Font f,int size,int limit,int tracking,int next,boolean mayBacktrack){
            int id=f.index(0x2026);
            int w=f.width(id,size);
            while(!cells.isEmpty() && width+tracking+w>limit){
                next=cells.getLast().cp;
                pop(tracking);
            }
            if(word(next) && !cells.isEmpty() && word(cells.getLast().cp)){
                int start=cells.size();
                while(start>0 && word(cells.get(start-1).cp))start--;
                if(start==0 && mayBacktrack)return false;
                if(start>0)while(cells.size()>start)pop(tracking);
            }
            while(!cells.isEmpty() && " ，、：；。,…:;.".indexOf(cells.getLast().cp)>=0)pop(tracking);
            if(cells.isEmpty() && mayBacktrack)return false;
            add(new Cell(0x2026,id,0,w,false),tracking);
            return true;
        }
    }
    private static boolean decimal(int cp){return cp>='0' && cp<='9';}
    private static boolean word(int cp){return cp<128 && Character.isLetterOrDigit(cp);}
    private static boolean closing(int cp){return "，。！？、：；）】》”’…,.!?;:]%)".indexOf(cp)>=0;}
    private static boolean opening(int cp){return "（【《“‘([".indexOf(cp)>=0;}
    private static Cell cell(Font f,int[] text,int i,int size,Style s){
        int cp=text[i],id=f.index(cp),pad=0;
        if(s.reserveDigits>0 && decimal(cp) && (i==0 || !decimal(text[i-1]))){
            int end=i,used=0,max=0;
            for(int n='0';n<='9';n++)max=Math.max(max,f.width(f.index(n),size));
            while(end<text.length && decimal(text[end]))used+=f.width(f.index(text[end++]),size)+s.tracking;
            pad=Math.max(0,s.reserveDigits*(max+s.tracking)-used);
        }
        boolean missing=!f.glyphs.containsKey(cp);
        return new Cell(missing?'?':cp,id,pad,f.width(id,size),missing);
    }
    static void validate(Font f,Style style){
        style.validate();
        int limit=style.available();
        for(int size:new int[]{style.titleSize,style.bodySize}){
            int widestDigit=0;
            for(int d='0';d<='9';d++)widestDigit=Math.max(widestDigit,f.width(f.index(d),size));
            if(style.reserveDigits*(widestDigit+style.tracking)-style.tracking>limit)
                throw new IllegalArgumentException("Reserved digits exceed the inner width of "+limit+" px");
            if(Math.max(f.width(f.index(0x2026),size),f.width(f.index('?'),size))>limit)
                throw new IllegalArgumentException("Caption needs room for the fallback and ellipsis");
        }
    }
    static Message encode(Font f,Style style,String title,String body){
        validate(f,style);
        var lines=new ArrayList<Line>();
        boolean clipped=false;
        for(String source:List.of(title,body)){
            boolean heading=lines.isEmpty();
            int size=heading?style.titleSize:style.bodySize;
            int[] text=source.replace("\r","").codePoints().toArray();
            int limit=style.available(),spacing=style.tracking;
            int i=0,remaining=heading?1:style.rows();
            do {
                var line=new Line();
                int first=i,space=-1;
                for(;i<text.length && text[i]!='\n';i++){
                    Cell c=cell(f,text,i,size,style);
                    int width=line.width+c.pad+c.width+(line.cells.isEmpty()?0:spacing);
                    if(width>limit){
                        if(i==first){
                            // A wide character from a live expansion must not abort the server tick.
                            int id=f.index('?');
                            line.add(new Cell('?',id,0,f.width(id,size),true),spacing);
                            i++;
                            break;
                        }
                        if(space>first && word(text[i]) && word(text[i-1])){
                            while(i>space){line.pop(spacing);i--;}
                        }else if(i>first+1 && (closing(text[i]) || opening(text[i-1]))){
                            // Prefer a short previous line to orphaning punctuation at a CJK line break.
                            do{line.pop(spacing);i--;}while(i>first+1 && closing(text[i]));
                        }
                        break;
                    }
                    if(text[i]==' ')space=i;
                    line.add(c,spacing);
                }
                int next=i<text.length?text[i]:-1;
                line.trim(spacing);
                if(i<text.length && text[i]=='\n')i++;
                while(i<text.length && text[i]==' ')i++;
                if(--remaining==0 && i<text.length){
                    clipped=true;
                    if(!line.ellipsis(f,size,limit,spacing,next,lines.size()>1)){
                        lines.getLast().ellipsis(f,size,limit,spacing,-1,false);
                        break;
                    }
                }
                lines.add(line);
            }while(i<text.length && remaining>0);
        }
        int count=0;
        for(int i=0;i<lines.size();i++){
            var line=lines.get(i);
            for(int j=0;j<line.cells.size();j++){
                if(line.cells.get(j).cp!=' ' && ++count==f.capacity && (j+1<line.cells.size() || i+1<lines.size())){
                    int next=line.cells.get(j).cp;
                    while(line.cells.size()>j)line.pop(style.tracking);
                    boolean keep=line.ellipsis(f,i==0?style.titleSize:style.bodySize,style.available(),style.tracking,next,i>1);
                    if(!keep)lines.get(i-1).ellipsis(f,style.bodySize,style.available(),style.tracking,-1,false);
                    lines.subList(keep?i+1:i,lines.size()).clear();
                    clipped=true;
                    break;
                }
            }
        }
        int widest=lines.stream().mapToInt(l->l.width).max().orElse(0);
        int w=style.width!=0?style.width:Math.max(style.minWidth,widest+2*style.padding);
        int h=style.height!=0?style.height:style.bodyTop()+(lines.size()-1)*style.lineHeight()-style.leading+style.padding;
        var marks=new ArrayList<Mark>();
        var rows=new ArrayList<String>();
        int missing=0;
        for(int row=0;row<lines.size();row++){
            Line l=lines.get(row);
            int x=switch(row==0?style.titleAlign:style.align){
                case "right" -> w-style.padding-l.width;
                case "center" -> (w-l.width)/2;
                default -> style.padding;
            };
            var shown=new StringBuilder();
            for(Cell c:l.cells){
                x+=c.pad;
                if(c.cp!=' ')marks.add(new Mark(c.id,x,row,c.width));
                if(c.missing)missing++;
                shown.appendCodePoint(c.cp);
                x+=c.width+style.tracking;
            }
            rows.add(shown.toString());
        }
        return new Message(w,h,List.copyOf(marks),List.copyOf(rows),missing,clipped);
    }
}

package lab.modelcore.compiler;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** Validate the complete schedule before image decoding. A null sample list keeps the original frame order. */
record Flipbook(int width,int height,int frames,double fps,Sample[] samples,Map<String,Object> animation) {
    private record Frame(int index,int ticks) {}
    private record Sample(int index,int next,int fraction) {}
    private static final int MAX_SOURCE=4096, MAX_V5=255;

    static Flipbook read(Map<String,Object> t,Map<String,Object> meta,int w,int h,int frames,
                         String kind,Map<String,Object> options) {
        int fw=w,fh;
        boolean interpolate=false;
        Map<String,Object> animation=Map.of();
        ArrayList<Frame> rows;
        if(meta!=null) {
            require(Set.of("width","height","frametime","frames","interpolate").containsAll(meta.keySet()),
                "Unsupported animation field");
            // 26.3 AnimationMetadataSection.calculateFrameSize: only a missing pair defaults to a square.
            boolean square=!meta.containsKey("width") && !meta.containsKey("height");
            fw=square?Math.min(w,h):number(meta.getOrDefault("width",w),"width",1);
            fh=square?Math.min(w,h):number(meta.getOrDefault("height",h),"height",1);
            require(w%fw==0 && h%fh==0,"Animation frame size must divide PNG dimensions");
            frames=(w/fw)*(h/fh);
            rows=schedule(meta,frames);
            interpolate=flag(meta,"interpolate",false);
            boolean vanilla="native".equals(options.get("backend"));
            if(vanilla || options.containsKey("native_variant")) {
                require(fh<=4096 && (rows.size()==1 || fh*frames<=16384),"Native frame or strip too tall");
            }
            // The vanilla loader treats a singleton sequence as a static sprite. Crop the selected cell.
            if(rows.size()==1) {
                int index=rows.getFirst().index();
                return new Flipbook(fw,fh,1,0,frames==1?null:new Sample[]{new Sample(index,index,0)},Map.of());
            }
            animation=new LinkedHashMap<>(meta);
            animation.put("width",fw);
            animation.put("height",fh);
            if(vanilla) return new Flipbook(fw,fh,frames,0,null,animation);
            require(!interpolate || ("ray".equals(str(options,"backend","ray")) && flag(options,"bake_texture_interpolation",false)),
                "Interpolated flipbooks require Ray bake_texture_interpolation=true or Native");
        } else {
            require(frames>=1 && frames<=MAX_V5 && h%frames==0,"Invalid flipbook");
            fh=h/frames;
            if(frames==1) return new Flipbook(fw,fh,1,0,null,Map.of());
            require(!flag(t,"frame_interpolate",false),"Interpolated Blockbench flipbooks are not supported by v5");
            rows=new ArrayList<>();
            int base=Math.max(1,integer(t.getOrDefault("frame_time",1)));
            String mode=str(t,"frame_order_type","loop");
            if(mode.equals("custom")) {
                String order=str(t,"frame_order","").strip();
                require(order.length()<=4096,"Frame order too long");
                for(String token:order.split("\\s+")) {
                    var pair=token.split(":",2);
                    rows.add(new Frame(integer(pair[0]),pair.length==1?base:integer(pair[1])));
                }
            } else {
                require(Set.of("loop","backwards","back_and_forth").contains(mode),"Unsupported flipbook "+mode);
                for(int i=0;i<frames;i++) rows.add(new Frame(mode.equals("backwards")?frames-1-i:i,base));
                if(mode.equals("back_and_forth")) for(int i=frames-2;i>0;i--) rows.add(new Frame(i,base));
            }
        }
        require(!rows.isEmpty(),"Empty flipbook");
        int unit=interpolate?1:0,used=0;
        for(var row:rows) {
            require(row.index()>=0 && row.index()<frames && row.ticks()>=1,"Invalid flipbook index or duration");
            unit=gcd(unit,row.ticks());
            // Adjacent holds can share a page. Interpolated repeats have distinct blend start times.
            if(meta!=null && !interpolate && used>0 && rows.get(used-1).index()==row.index()) {
                int previous=rows.get(used-1).ticks();
                require(row.ticks()<=Integer.MAX_VALUE-previous,"Flipbook duration exceeds v5 limit");
                rows.set(used-1,new Frame(row.index(),previous+row.ticks()));
            } else rows.set(used++,row);
        }
        if(used<rows.size()) {
            rows.subList(used,rows.size()).clear();
            int common=0;
            for(var row:rows) common=gcd(common,row.ticks());
            // V5 stores milli-fps. Do not introduce a new period rounding error to save pages.
            if(common<=1280 && 20000%common==0) unit=common;
        }
        int count=0;
        boolean same=rows.size()==frames;
        for(var row:rows) {
            int length=row.ticks()/unit;
            require(length<=MAX_V5-count,"Flipbook exceeds v5 frame limit after duration expansion");
            same&=length==1 && count==row.index();
            count+=length;
        }
        Sample[] order=null;
        if(!same) {
            order=new Sample[count];
            boolean hold=interpolate && "hold".equals(sub(options,"texture_clock").get("mode"));
            int at=0;
            for(int i=0;i<rows.size();i++) {
                var row=rows.get(i);
                int next=hold && i+1==rows.size()?row.index():rows.get((i+1)%rows.size()).index();
                for(int j=0;j<row.ticks()/unit;j++) {
                    // 26.3 SpriteContents.AnimationState passes a truncated thousandth to animate_sprite.vsh.
                    int progress=interpolate && row.index()!=next?(int)((float)j/row.ticks()*1000f):0;
                    order[at++]=new Sample(row.index(),next,progress);
                }
            }
        }
        double fps=20./unit;
        if(meta==null && !kind.equals("java_block")) fps=get(t,"fps",t.containsKey("frame_time")?fps:7);
        require(fps>=1./64 && fps<=60,"Unsupported flipbook rate");
        return new Flipbook(fw,fh,count,fps,order,animation);
    }

    private static ArrayList<Frame> schedule(Map<String,Object> meta,int frames) {
        require(frames>0 && frames<=MAX_SOURCE,"Invalid source frame count");
        int base=number(meta.getOrDefault("frametime",1),"frametime",1);
        var rows=new ArrayList<Frame>();
        if(meta.containsKey("frames")) {
            var sequence=rows(meta,"frames");
            require(!sequence.isEmpty() && sequence.size()<=MAX_SOURCE,"Expected 1..4096 frame entries");
            for(var f:sequence) {
                Budget.poll();
                var frame=f instanceof Map?obj(f):null;
                require(frame==null || Set.of("index","time").containsAll(frame.keySet()),"Unsupported frame field");
                int index=number(frame==null?f:frame.get("index"),"frame index",0);
                int ticks=frame==null?base:number(frame.getOrDefault("time",base),"frame time",1);
                require(index<frames,"Frame index "+index+" outside 0.."+(frames-1));
                rows.add(new Frame(index,ticks));
            }
        } else for(int i=0;i<frames;i++) rows.add(new Frame(i,base));
        return rows;
    }

    /** Frames linked by an actual blend must have identical binary alpha masks to remain cutout.
     * Compare each used frame with one representative, even for thousands of repeated transitions. */
    static int[] alphaGroups(Map<String,Object> animation,int frames) {
        var sequence=schedule(animation,frames);
        var groups=new int[frames];
        Arrays.fill(groups,-1);
        for(var f:sequence) groups[f.index()]=f.index();
        if(flag(animation,"interpolate",false)) {
            for(int i=0;i<sequence.size();i++) {
                var from=sequence.get(i);
                if(from.ticks()>1) {
                    int to=sequence.get((i+1)%sequence.size()).index();
                    groups[root(groups,from.index())]=root(groups,to);
                }
            }
            for(int i=0;i<frames;i++) if(groups[i]>=0) groups[i]=root(groups,i);
        }
        return groups;
    }
    private static int root(int[] groups,int i) {
        while(groups[i]!=i) i=groups[i]=groups[groups[i]];
        return i;
    }

    private static int gcd(int a,int b) {
        while(b!=0) { int r=a%b; a=b; b=r; }
        return a;
    }

    private static int number(Object value,String key,int minimum) {
        require(value instanceof Number,"Expected integer "+key);
        int n=integer(value);
        if(value instanceof java.math.BigDecimal d)
            require(d.compareTo(java.math.BigDecimal.valueOf(n))==0,"Expected integer "+key);
        require(n>=minimum,"Invalid "+key);
        return n;
    }

    Scene.Texture texture(Inputs inputs,BufferedImage source,double u,double v) {
        int columns=source.getWidth()/width;
        int cells=columns*(source.getHeight()/height);
        var strip=source;
        if(columns>1 && (samples==null || !animation.isEmpty()))
            strip=draw(inputs,source,columns,cells,null);
        var pixels=samples==null?strip:draw(inputs,strip,strip.getWidth()/width,frames,samples);
        return new Scene.Texture(pixels,u,v,frames,fps,animation.isEmpty()?pixels:strip,animation);
    }

    private BufferedImage draw(Inputs inputs,BufferedImage source,int columns,int count,Sample[] order) {
        long pixels=(long)width*height*count;
        require(pixels<=Integer.MAX_VALUE-8,"Flipbook exceeds image allocation limit");
        inputs.reservePixels(pixels);
        var strip=new BufferedImage(width,height*count,BufferedImage.TYPE_INT_ARGB);
        int[] out=((DataBufferInt)strip.getRaster().getDataBuffer()).getData();
        int[] next=null;
        int area=width*height;
        for(int i=0;i<count;) {
            int index=order==null?i:order[i].index();
            // Each authored hold or transition begins with the unmodified source cell.
            // Read both rows once and use that first output row as the blend source.
            int end=i+1;
            if(order!=null) while(end<count && order[end].index()==index && order[end].next()==order[i].next()) end++;
            int x=index%columns*width,y=index/columns*height;
            for(int row=0;row<height;row++) {
                inputs.budget.check();
                int offset=i*area+row*width;
                source.getRGB(x,y+row,width,1,out,offset,width);
                boolean loaded=false;
                for(int j=i+1;j<end;j++) {
                    if((j&15)==0) inputs.budget.check();
                    int blend=order[j].fraction(),dst=offset+(j-i)*area;
                    if(blend==0) {
                        System.arraycopy(out,offset,out,dst,width);
                        continue;
                    }
                    if(!loaded) {
                        if(next==null) next=new int[width];
                        int b=order[i].next();
                        source.getRGB(b%columns*width,b/columns*height+row,width,1,next,0,width);
                        loaded=true;
                    }
                    for(int p=0;p<width;p++) out[dst+p]=mix(out[offset+p],next[p],blend);
                }
            }
            i=end;
        }
        return strip;
    }

    // 26.3 animate_sprite_interpolate.fsh mixes all four unpremultiplied channels.
    private static int mix(int a,int b,int t) {
        int color=0;
        for(int s=0;s<=24;s+=8)
            color|=(((a>>>s&255)*(1000-t)+(b>>>s&255)*t+500)/1000)<<s;
        return color;
    }
}

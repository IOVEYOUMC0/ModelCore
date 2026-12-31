package lab.modelcore.compiler;

import java.awt.image.*;
import static lab.modelcore.compiler.Data.*;

/** One cropped island per material. Edge extrusion is applied only to static artwork. */
final class Artwork {
    final Scene scene;
    final int[] x,y,w,h,book,canonical;
    private final int[] columns={1,1,1,1};
    boolean partial;
    int height,width;
    private final int pad;
    Artwork(Scene scene,int pad) {
        this(scene,pad,false);
    }
    // Native sprites have their own tick schedules and are never part of the static atlas.
    final java.util.BitSet separate=new java.util.BitSet();
    Artwork(Scene scene,int pad,boolean vanilla) {
        this.scene=scene; this.pad=pad;
        int n=scene.textures.size(),page=0;
        canonical=new int[n]; x=new int[n]; y=new int[n]; w=new int[n]; h=new int[n]; book=new int[n];
        java.util.Arrays.fill(x,Integer.MAX_VALUE);
        java.util.Arrays.fill(y,Integer.MAX_VALUE);
        var faces=new java.util.ArrayList<Scene.Face>();
        for(var box:scene.boxes) for(var f:box.faces()) if(f!=null) faces.add(f);
        for(var tri:scene.triangles) faces.add(tri.face());
        for(var f:faces) {
            int i=f.image(); double[] uv=f.uv();
            Scene.Texture t=scene.textures.get(i);
            if(vanilla && !t.animation().isEmpty()) {
                separate.set(i);
                continue;
            }
            for(int j=0;j<uv.length;j+=2) {
                double u=sourceUv(f,j),v=sourceUv(f,j+1);
                x[i]=Math.min(x[i],(int)u);
                y[i]=Math.min(y[i],(int)v);
                w[i]=Math.max(w[i],(int)Math.ceil(u));
                h[i]=Math.max(h[i],(int)Math.ceil(v));
            }
        }
        for(int i=0;i<n;i++) if(x[i]!=Integer.MAX_VALUE) {
            w[i]=Math.max(1,w[i]-x[i]); h[i]=Math.max(1,h[i]-y[i]);
            var t=scene.textures.get(i);
            canonical[i]=i;
            for(int j=0;j<i;j++) if(w[j]>0 && x[i]==x[j] && y[i]==y[j] && w[i]==w[j] && h[i]==h[j]
                && t.frames()==scene.textures.get(j).frames() && t.fps()==scene.textures.get(j).fps()
                && same(t.pixels(),scene.textures.get(j).pixels())) {
                canonical[i]=canonical[j]; book[i]=book[j]; break;
            }
            if(canonical[i]!=i) continue;
            if(t.frames()>1) book[i]=++page;
            width=Math.max(width,w[i]+2*pad);
            height+=h[i]*t.frames()+2*pad;
        }
        require(page<=3 && (width>0 || !separate.isEmpty()),"Invalid artwork or too many flipbooks");
        for(int i=separate.nextSetBit(0);i>=0;i=separate.nextSetBit(i+1)) x[i]=y[i]=0;
    }
    String slot(int i) {
        return !separate.get(i) || (width==0 && separate.nextSetBit(0)==i) ? "d" : "a"+i;
    }
    // V5 stores the number of page columns per clock. Only Ray pages have
    // zero padding and may span several columns. Aliases use the same clock.
    int heightAt(int tileWidth,boolean commit) {
        if(pad!=0) return height;
        int rows=0;
        for(int i=0;i<w.length;i++) if(w[i]>0 && canonical[i]==i) {
            int count=scene.textures.get(i).frames();
            int across=Math.min(count,tileWidth/w[i]);
            rows+=Math.ceilDiv(count,across)*h[i];
            if(commit) columns[book[i]]=across;
        }
        if(commit) height=rows;
        return rows;
    }
    int columns(int i) { return columns[book[i]]; }
    private static boolean same(BufferedImage a,BufferedImage b) {
        if(a.getWidth()!=b.getWidth() || a.getHeight()!=b.getHeight()) return false;
        for(int j=0;j<a.getHeight();j++) {
            Budget.poll();
            for(int i=0;i<a.getWidth();i++)
                if(a.getRGB(i,j)!=b.getRGB(i,j)) return false;
        }
        return true;
    }
    private long inspected;
    int alpha(Scene.Face face) {
        var t=scene.textures.get(face.image());
        var src=t.pixels();
        int fh=src.getHeight()/t.frames(),x0=src.getWidth()-1,y0=fh-1,x1=0,y1=0;
        for(int k=0;k<face.uv().length;k+=2) {
            x0=Math.min(x0,(int)face.uv()[k]); y0=Math.min(y0,(int)face.uv()[k+1]);
            x1=Math.max(x1,(int)Math.ceil(face.uv()[k]));
            y1=Math.max(y1,(int)Math.ceil(face.uv()[k+1]));
        }
        x1=Math.max(x0+1,x1); y1=Math.max(y0+1,y1);
        inspected+=(long)(x1-x0)*(y1-y0)*t.frames();
        require(inspected<=128L<<20,"Texture inspection budget exceeded");
        int flags=2;
        for(int f=0;f<t.frames();f++) for(int row=y0;row<y1;row++) {
            Budget.poll();
            for(int col=x0;col<x1;col++) {
                int a=src.getRGB(col,row+f*fh)>>>24;
                if(a>0 && a<255) return 1;
                if(a==0) flags=0;
            }
        }
        return flags;
    }
    void draw(BufferedImage out,int start) {
        int cursor=0;
        var output=((DataBufferInt)out.getRaster().getDataBuffer()).getData();
        int outputWidth=out.getWidth();
        for(int i=0;i<w.length;i++) if(w[i]>0) {
            var t=scene.textures.get(i);
            if(canonical[i]!=i) {
                x[i]=x[canonical[i]]; y[i]=y[canonical[i]];
                continue;
            }
            BufferedImage src=t.pixels();
            int across=columns(i);
            for(int v=-pad;v<h[i]*t.frames()+pad;v++) {
                Budget.poll();
                int row=Math.clamp(v,0,h[i]*t.frames()-1);
                int page=row/h[i];
                int sy=y[i]+row%h[i]+page*(src.getHeight()/t.frames());
                int left=pad+page%across*w[i];
                int top=start+cursor+pad+v-(page-page/across)*h[i];
                int dst=top*outputWidth+left;
                src.getRGB(x[i],sy,w[i],1,output,dst,outputWidth);
                for(int p=1;p<=pad;p++) {
                    output[dst-p]=output[dst];
                    output[dst+w[i]-1+p]=output[dst+w[i]-1];
                }
                if(!partial) for(int u=0;u<w[i];u++) {
                    int alpha=output[dst+u]>>>24;
                    if(alpha>0 && alpha<255) { partial=true; break; }
                }
            }
            x[i]=pad-x[i]; y[i]=cursor+pad-y[i];
            cursor+=h[i]*Math.ceilDiv(t.frames(),across)+2*pad;
        }
    }
    // A constant axis samples a pixel, even when it lies exactly on the
    // right/bottom crop boundary. Crop and encode that same pixel centre.
    private double sourceUv(Scene.Face face,int component) {
        double[] uv=face.uv();
        int axis=component&1;
        if(uv[axis]!=uv[axis+2] || (uv.length==6 && uv[axis]!=uv[axis+4])) return uv[component];
        var t=scene.textures.get(face.image());
        int size=axis==0?t.pixels().getWidth():t.pixels().getHeight()/t.frames();
        return Math.min(size-1,Math.floor(uv[axis]))+.5;
    }
    double uv(Scene.Face face,int component) {
        int i=face.image();
        return sourceUv(face,component)+(component%2==0?x[i]:y[i]);
    }
}

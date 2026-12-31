package lab.modelcore.compiler;

import java.awt.image.BufferedImage;
import java.util.Arrays;

/** Orthographic, bind-pose thumbnail. One z-buffer, no runtime sampling or client shader. */
public final class MenuPortrait {
    public static final int SIDE=72;
    private final BufferedImage image=new BufferedImage(SIDE,SIDE,BufferedImage.TYPE_INT_ARGB);
    private final double[] depth=new double[SIDE*SIDE];
    private final double[] right,up,eye;
    private double minX=Double.POSITIVE_INFINITY,minY=minX,maxX=-minX,maxY=-minX,scale;
    private final double[][] points=new double[4][5];

    private MenuPortrait(double yawDegrees) {
        Arrays.fill(depth,Double.NEGATIVE_INFINITY);
        double yaw=Math.toRadians(yawDegrees),pitch=Math.toRadians(10);
        double x=Math.sin(yaw),z=Math.cos(yaw),y=Math.sin(pitch),h=Math.cos(pitch);
        right=new double[]{z,0,-x};
        up=new double[]{-x*y,h,-z*y};
        eye=new double[]{x*h,y,z*h};
    }

    public static BufferedImage render(Scene scene) {
        return render(scene,18);
    }

    /** Bind-pose camera azimuth in degrees. Keep the original 18° default for existing packs. */
    public static BufferedImage render(Scene scene,double yawDegrees) {
        if(!Double.isFinite(yawDegrees)) throw new IllegalArgumentException("Non-finite thumbnail yaw");
        var portrait=new MenuPortrait(yawDegrees);
        var pose=new Animation.Pose(scene);
        Animation.bind().pose(scene,0,pose);
        // A second pass avoids retaining every transformed primitive or its face vertices.
        for(int pass=0;pass<2;pass++) {
            for(var box:scene.boxes) if(pose.shown[box.bone()])
                portrait.draw(scene,new Geometry(box,pose.matrix,box.bone()*12));
            for(var tri:scene.triangles) if(pose.shown[tri.bone()])
                portrait.draw(scene,new Geometry(tri,pose.matrix));
            double extent=Math.max(portrait.maxX-portrait.minX,portrait.maxY-portrait.minY);
            if(!(extent>0)) return null;
            portrait.scale=(SIDE-14)/extent;
        }
        for(double d:portrait.depth) if(Double.isFinite(d)) return portrait.image;
        return null;
    }

    private void draw(Scene scene,Geometry g) {
        Budget.poll();
        for(int side=0;side<g.faces.length;side++) {
            var face=g.faces[side];
            if(face==null) continue;
            int axis=side/2,sign=1-2*(side%2);
            // Use the Mesh encoder's face winding and UV axes, including authored quarter turns.
            for(int i=0;i<(g.triangle()?3:4);i++) {
                var p=points[i];
                int bits=i;
                if(g.triangle()) {
                    p[3]=face.uv()[2*i];
                    p[4]=face.uv()[2*i+1];
                } else {
                    int a=i==1 || i==2?1:-1,b=i>=2?1:-1;
                    int after=sign>0?a:b,last=sign>0?b:a;
                    int x=axis==0?sign:axis==1?last:after;
                    int y=axis==1?sign:axis==2?last:after;
                    int z=axis==2?sign:axis==0?last:after;
                    bits=(x>0?4:0)|(y>0?2:0)|(z>0?1:0);
                    int u=axis==0?-sign*z:axis==1?x:sign*x,v=axis==1?sign*z:-y;
                    for(int j=0;j<face.turn();j++) { int tmp=u;u=v;v=-tmp; }
                    p[3]=face.uv()[u<0?0:2];
                    p[4]=face.uv()[v<0?1:3];
                }
                double x=g.corner(0,bits),y=g.corner(1,bits),z=g.corner(2,bits);
                double horizontal=x*right[0]+z*right[2],vertical=x*up[0]+y*up[1]+z*up[2];
                if(scale==0) {
                    minX=Math.min(minX,horizontal); maxX=Math.max(maxX,horizontal);
                    minY=Math.min(minY,vertical); maxY=Math.max(maxY,vertical);
                } else {
                    p[0]=SIDE*.5+(horizontal-(minX+maxX)*.5)*scale;
                    p[1]=SIDE-6-(vertical-minY)*scale;
                    p[2]=x*eye[0]+y*eye[1]+z*eye[2];
                }
            }
            if(scale==0) continue;
            var texture=scene.textures.get(face.image());
            triangle(texture,points[0],points[1],points[2]);
            if(!g.triangle()) triangle(texture,points[0],points[2],points[3]);
        }
    }

    private void triangle(Scene.Texture source,double[] a,double[] b,double[] c) {
        double bx=b[0]-a[0],by=b[1]-a[1],cx=c[0]-a[0],cy=c[1]-a[1],det=bx*cy-by*cx;
        if(Math.abs(det)<1e-9) return;
        int x0=(int)Math.min(a[0],Math.min(b[0],c[0])),x1=(int)Math.max(a[0],Math.max(b[0],c[0]));
        int y0=(int)Math.min(a[1],Math.min(b[1],c[1])),y1=(int)Math.max(a[1],Math.max(b[1],c[1]));
        var texture=source.pixels();
        int maxU=texture.getWidth()-1,maxV=texture.getHeight()/source.frames()-1;
        for(int y=y0;y<=y1;y++) for(int x=x0;x<=x1;x++) {
            double dx=x+.5-a[0],dy=y+.5-a[1],r=(dx*cy-dy*cx)/det,s=(dy*bx-dx*by)/det,t=1-r-s;
            if(Math.min(r,Math.min(s,t)) < -1e-9) continue;
            double z=a[2]*t+b[2]*r+c[2]*s;
            int index=y*SIDE+x;
            if(z<=depth[index]) continue;
            int u=Math.clamp((int)(a[3]*t+b[3]*r+c[3]*s),0,maxU);
            int v=Math.clamp((int)(a[4]*t+b[4]*r+c[4]*s),0,maxV);
            int argb=texture.getRGB(u,v);
            if((argb>>>24)<16) continue;
            image.setRGB(x,y,argb);
            depth[index]=z;
        }
    }
}

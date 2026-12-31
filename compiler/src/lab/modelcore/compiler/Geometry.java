package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** One baked orientation per cube, never an object per corner or sample. */
final class Geometry {
    private static final double RAY_MIN_HALF = .003;
    static boolean thin(double[] half) {
        return half[0]<RAY_MIN_HALF || half[1]<RAY_MIN_HALF || half[2]<RAY_MIN_HALF;
    }
    final Scene.Box box;
    final Scene.Triangle sourceTriangle;
    final int bone;
    final Scene.Face[] faces;
    final boolean glow;
    final double[][] vertices;
    boolean triangle() { return vertices!=null; }

    Geometry(Scene.Triangle tri,double[] pose) {
        sourceTriangle=tri;
        bone=tri.bone(); glow=tri.glow(); faces=new Scene.Face[]{tri.face()};
        vertices=new double[3][3];
        box=null; half=new double[3];
        for(int k=0;k<3;k++) for(int j=0;j<3;j++) {
            double x=vertices[k][j]=Affine.dot(pose,12*bone+4*j,tri.points()[k]);
            bounds[j]=Math.min(bounds[j],x); bounds[j+3]=Math.max(bounds[j+3],x);
        }
        System.arraycopy(vertices[0],0,centre,0,3);
    }
    final double[] centre=new double[3], half, axes=new double[12];
    final double[] bounds=empty();

    Geometry(Scene.Box box,double[] pose,int at) {
        this(box,pose,at,false);
    }
    Geometry(Scene.Box box,double[] pose,int at,boolean ray) {
        sourceTriangle=null;
        this.box=box;
        bone=box.bone(); faces=box.faces(); glow=box.glow(); vertices=null;
        // Ray slab intersections divide by each half extent. Keep the existing
        // minimum in these encoders only, without moving Native or Mesh sheets.
        var h0=box.half();
        half=ray && thin(h0)
            ? new double[]{Math.max(RAY_MIN_HALF,h0[0]),Math.max(RAY_MIN_HALF,h0[1]),Math.max(RAY_MIN_HALF,h0[2])} : h0;
        Affine.compose(pose,at,box.transform(),0,axes,0);
        for(int i=0;i<3;i++) {
            int r=4*i;
            double x=centre[i]=Affine.dot(axes,r,box.centre());
            double h=Math.abs(axes[r])*half[0]+Math.abs(axes[r+1])*half[1]+Math.abs(axes[r+2])*half[2];
            bounds[i]=x-h; bounds[i+3]=x+h;
        }
    }
    int corners() { return triangle()?3:8; }
    double corner(int row,int bits) {
        if(triangle()) return vertices[bits][row];
        double x=centre[row];
        for(int i=0;i<3;i++) x+=axes[row*4+i]*half[i]*((bits&(4>>i))==0?-1:1);
        return x;
    }
    static double[] empty() {
        return new double[]{Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
    }
    static void union(double[] dst,double[] src) {
        for(int i=0;i<3;i++) { dst[i]=Math.min(dst[i],src[i]); dst[i+3]=Math.max(dst[i+3],src[i+3]); }
    }
    static double[] mid(double[] b) {
        return new double[]{(b[0]+b[3])/2,(b[1]+b[4])/2,(b[2]+b[5])/2};
    }
    static double extent(double[] b) { return Math.max(b[3]-b[0],Math.max(b[4]-b[1],b[5]-b[2]))/2; }
    static void warnSlabs(Scene scene) {
        if(scene.thinCubes==0) return;
        String message="Ray intersection approximates "+scene.thinCubes
            +" thin elements as slabs (minimum half extent "+RAY_MIN_HALF+" author pixels before quantization)";
        if(!scene.warnings.contains(message)) scene.warnings.add(message);
    }
    static List<Geometry> rest(Scene scene) {
        return rest(scene,false);
    }
    static List<Geometry> rest(Scene scene,boolean ray) {
        var pose=new Animation.Pose(scene);
        Animation.bind().pose(scene,0,pose);
        var result=new ArrayList<Geometry>();
        for(var b:scene.boxes) result.add(new Geometry(b,pose.matrix,12*b.bone(),ray));
        for(var tri:scene.triangles) result.add(new Geometry(tri,pose.matrix));
        return result;
    }
}

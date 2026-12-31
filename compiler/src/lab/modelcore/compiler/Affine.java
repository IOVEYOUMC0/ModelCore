package lab.modelcore.compiler;

/** Rz Ry Rx about an author-space pivot. Scratch storage may be reused between samples. */
public final class Affine {
    private Affine() {}
    public static final int STRIDE=12;
    public static double[] rotation(double[] pivot,double[] angles) {
        double[] m=new double[12];
        set(m,0,pivot,angles,0,null);
        return m;
    }
    static void set(double[] m,int at,double[] p,double[] a,int offset,double[] state) {
        double x=Math.toRadians(a[offset]), y=Math.toRadians(a[offset+1]), z=Math.toRadians(a[offset+2]);
        double cx=Math.cos(x),sx=Math.sin(x),cy=Math.cos(y),sy=Math.sin(y),cz=Math.cos(z),sz=Math.sin(z);
        m[at]=cz*cy; m[at+1]=cz*sy*sx-sz*cx; m[at+2]=cz*sy*cx+sz*sx;
        m[at+4]=sz*cy; m[at+5]=sz*sy*sx+cz*cx; m[at+6]=sz*sy*cx-cz*sx;
        m[at+8]=-sy; m[at+9]=cy*sx; m[at+10]=cy*cx;
        for(int i=0;i<3;i++) {
            int r=at+4*i;
            double t=p[i]+(state==null?0:state[offset+3+i]);
            for(int j=0;j<3;j++) {
                if(state!=null) m[r+j]*=state[offset+6+j];
                t-=m[r+j]*p[j];
            }
            m[r+3]=t;
        }
    }
    public static void compose(double[] a,int i,double[] b,int j,double[] out,int k) {
        for(int r=0;r<3;r++,i+=4,k+=4)
            for(int c=0;c<4;c++)
                out[k+c]=a[i]*b[j+c]+a[i+1]*b[j+c+4]+a[i+2]*b[j+c+8]+(c==3?a[i+3]:0);
    }
    public static double dot(double[] m,int at,double[] p) {
        return m[at]*p[0]+m[at+1]*p[1]+m[at+2]*p[2]+m[at+3];
    }
    static double[] euler(double[] r) {
        var angles=new double[3];
        euler(r,angles,0);
        return angles;
    }
    /** Orthonormal axes stored consecutively, without translation, scale or shear. */
    private static void axes(double[] world,int p,double[] frame) {
        double dot=0;
        for(int j=0;j<2;j++) {
            double norm=0;
            for(int r=0;r<3;r++) {
                double v=frame[3*j+r]=world[p+4*r+j]-dot*frame[r];
                norm+=v*v;
            }
            double s=(j==0 && TrackEncoder.det(world,p)<0?-1:1)/Math.max(1e-12,Math.sqrt(norm));
            for(int r=0;r<3;r++) frame[3*j+r]*=s;
            if(j==0) for(int r=0;r<3;r++) dot+=frame[r]*world[p+4*r+1];
        }
        for(int i=0;i<3;i++) {
            int a=(i+1)%3,b=(i+2)%3;
            frame[6+i]=frame[a]*frame[3+b]-frame[b]*frame[3+a];
        }
    }
    static void global(double[] world,int p,int mount,double[] m,double[] pivot,double[] state,int offset,double[] frame) {
        // A child's global orientation is expressed in the axes of its own mount.
        // Its pivot, translation and inherited scaling stay in the normal parent chain.
        if(mount>=0) {
            axes(world,mount,frame);
            for(int c=0;c<3;c++) {
                double x=m[c],y=m[4+c],z=m[8+c];
                for(int r=0;r<3;r++) m[4*r+c]=frame[r]*x+frame[3+r]*y+frame[6+r]*z;
            }
        }
        axes(world,p,frame);
        for(int c=0;c<3;c++) {
            double x=m[c],y=m[4+c],z=m[8+c];
            for(int r=0;r<3;r++) m[4*r+c]=frame[3*r]*x+frame[3*r+1]*y+frame[3*r+2]*z;
        }
        for(int r=0;r<3;r++) m[4*r+3]=pivot[r]+state[offset+3+r]
            -m[4*r]*pivot[0]-m[4*r+1]*pivot[1]-m[4*r+2]*pivot[2];
    }
    private static void quaternion(Molang.Expr[] key,double t,double life,double[] out,Molang.Runtime runtime) {
        double x=Math.toRadians(key[0].at(t,life,runtime))/2,y=Math.toRadians(key[1].at(t,life,runtime))/2,z=Math.toRadians(key[2].at(t,life,runtime))/2;
        double a=Math.sin(x),b=Math.sin(y),c=Math.sin(z),d=Math.cos(x),e=Math.cos(y),f=Math.cos(z);
        out[0]=a*e*f-d*b*c; out[1]=d*b*f+a*e*c; out[2]=d*e*c-a*b*f; out[3]=d*e*f+a*b*c;
    }
    private static void euler(double[] r,double[] out,int at) {
        // The first column still carries cos(y) at gimbal lock. Recovering it
        // via asin loses half the significant digits near either pole.
        double cy=Math.hypot(r[0],r[4]),y=Math.atan2(-r[8],cy),x,z;
        if(cy<1e-8) { x=0; z=Math.atan2(-r[1],r[5]); }
        else { x=Math.atan2(r[9],r[10]); z=Math.atan2(r[4],r[0]); }
        out[at]=Math.toDegrees(x); out[at+1]=Math.toDegrees(y); out[at+2]=Math.toDegrees(z);
    }
    static void slerp(double[] base,Molang.Expr[] a,Molang.Expr[] b,double t,double life,double f,
                      double[] state,int offset,double[] q,double[] r,double[] m,double[] turn,
                      double[] out,double[] zero,Molang.Runtime runtime) {
        quaternion(a,t,life,q,runtime); quaternion(b,t,life,r,runtime);
        interpolate(q,r,f,m);
        set(turn,0,zero,base,0,null);
        compose(turn,0,m,0,out,0);
        euler(out,state,offset);
    }
    static void blendRotation(double[] state,int at,double[] target,double weight,
                              double[] zero,double[] q,double[] r,double[] m) {
        if(weight==1) { System.arraycopy(target,at,state,at,3); return; }
        if(weight==0 || java.util.Arrays.equals(state,at,at+3,target,at,at+3)) return;
        set(m,0,zero,state,at,null); Tape.rotation(m,q);
        set(m,0,zero,target,at,null); Tape.rotation(m,r);
        interpolate(q,r,weight,m);
        euler(m,state,at);
    }
    private static void interpolate(double[] q,double[] r,double f,double[] m) {
        double dot=0;
        for(int i=0;i<4;i++) dot+=q[i]*r[i];
        double theta=Math.acos(Math.min(1,Math.abs(dot)));
        double l=theta<1e-9?1-f:Math.sin((1-f)*theta)/Math.sin(theta);
        double h=Math.copySign(theta<1e-9?f:Math.sin(f*theta)/Math.sin(theta),dot);
        for(int i=0;i<4;i++) q[i]=q[i]*l+r[i]*h;
        double x=q[0],y=q[1],z=q[2],w=q[3];
        m[0]=1-2*(y*y+z*z); m[1]=2*(x*y-z*w); m[2]=2*(x*z+y*w); m[3]=0;
        m[4]=2*(x*y+z*w); m[5]=1-2*(x*x+z*z); m[6]=2*(y*z-x*w); m[7]=0;
        m[8]=2*(x*z-y*w); m[9]=2*(y*z+x*w); m[10]=1-2*(x*x+y*y); m[11]=0;
    }
}

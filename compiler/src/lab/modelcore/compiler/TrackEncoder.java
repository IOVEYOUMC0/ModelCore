package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.compiler.Tape.*;

/** Fit uniform intervals against decoded v5 poses, including the shader's nlerp and hold bits. */
final class TrackEncoder {
    private final MotionTable motion;
    private final Tape tape;
    private final Map<java.nio.IntBuffer,Integer> shared=new HashMap<>();
    private final double[] matrix=new double[12],rot=new double[12];
    private double[] decoded,quat,blend,freeze,nodes;
    private int[] words;
    private boolean rigid;
    private int step,scale;
    int stored;

    TrackEncoder(MotionTable motion,Tape tape) {
        this.motion=motion;
        this.tape=tape;
    }
    /** V5 tracks are addressed independently. Two adjacent windows may point to the
     * same endpoint if every encoded word (including hold/visibility bits) matches. */
    void compact(int dir,int windows,int stride,int base) {
        int size=tape.size-base;
        if(size==0 || windows==1) return;
        try(var memory=motion.budget.reserve(8L*size)) {
            int[] old=Arrays.copyOfRange(tape.data,base,tape.size);
            int[] moved=new int[size];
            // Remove views before overwriting their backing words. Entries from previous
            // clips remain valid and can still be referenced by this directory.
            shared.values().removeIf(address->{ motion.budget.check(); return address>=base; });
            tape.size=base;
            for(int g=2;g<stride;g+=2) {
                int previous=0;
                for(int w=0;w<windows;w++) {
                    if((w&127)==0) motion.budget.check();
                    int entry=dir+stride*w+g;
                    int address=tape.data[entry],info=tape.data[entry+1],kind=info>>12;
                    if(address<base || kind==0 || kind==15) { previous=0; continue; }
                    int start=address-base,step=kind==1?4:8,length=step*((info&4095)+1);
                    if(moved[start]==0) {
                        int overlap=previous==step && Arrays.equals(old,start,start+step,tape.data,
                            tape.size-step,tape.size)?step:0;
                        int out=tape.size-overlap;
                        if(overlap>0) stored--;
                        System.arraycopy(old,start,tape.data,out,length);
                        tape.size=out+length;
                        moved[start]=out;
                        shared.put(java.nio.IntBuffer.wrap(tape.data,out,length),out);
                        previous=step;
                    } else previous=0;
                    tape.data[entry]=moved[start];
                }
            }
            // Tape.alloc relies on newly allocated directory words being zero.
            Arrays.fill(tape.data,tape.size,base+size,0);
        }
    }
    private void prepare(int n) {
        if(words!=null && words.length>=8*n) return;
        words=new int[8*n];
        decoded=new double[13*n];
        quat=new double[4*n];
        blend=new double[n];
        freeze=new double[n];
    }
    static double det(double[] a,int k) {
        return a[k]*(a[k+5]*a[k+10]-a[k+6]*a[k+9])
            +a[k+1]*(a[k+6]*a[k+8]-a[k+4]*a[k+10])
            +a[k+2]*(a[k+4]*a[k+9]-a[k+5]*a[k+8]);
    }
    private static boolean rigid(double[] a,int k) {
        if(det(a,k)<=0) return false;
        for(int i=0;i<3;i++) for(int j=i;j<3;j++) {
            double v=a[k+i]*a[k+j]+a[k+i+4]*a[k+j+4]+a[k+i+8]*a[k+j+8];
            if(Math.abs(v-(i==j?1:0))>1e-8) return false;
        }
        return true;
    }
    private void encode(double[] a,int k,int i) {
        int at=i*step,d=13*i;
        for(int r=0;r<3;r++) {
            int j=4*r+3;
            double x=(a[k+j]-motion.centre[r])*motion.unit;
            decoded[d+j]=(word(x,512)-32768)/512.;
            if(!rigid) {
                int p=k+j-3;
                vector(words,at+2+2*r,a[p],a[p+1],a[p+2],scale);
                for(int c=0;c<3;c++) {
                    int v=word(a[p+c],scale);
                    if(r==2 && c==2) v&=~1;
                    decoded[d+4*r+c]=(v-32768)/(double)scale;
                }
            }
        }
        if(rigid) {
            System.arraycopy(a,k,matrix,0,12);
            quaternion(words,at+2,matrix,quat,4*i);
        } else {
            words[at+7]&=~(1<<16);
            // Rounding can collapse a thin, reflected transform or wake a singular node.
            // Try an adjacent representable coefficient. The same decoded corner and
            // visibility tests below still have to pass for every original probe.
            double expected=det(a,k),actual=det(decoded,d);
            if(a[k+12]!=0 && sign(expected)!=sign(actual)) {
                double best=Double.POSITIVE_INFINITY,value=0;
                int index=-1;
                for(int j=0;j<11;j++) if(j%4!=3) {
                    double prev=decoded[d+j];
                    for(int direction=-1;direction<=1;direction+=2) {
                        double candidate=neighbor(prev,j,direction);
                        decoded[d+j]=candidate;
                        double observed=det(decoded,d);
                        double delta=Math.abs(observed-expected);
                        if(sign(observed)==sign(expected) && delta<best) {
                            best=delta; index=j; value=candidate;
                        }
                    }
                    decoded[d+j]=prev;
                }
                if(index>=0) replace(i,index,value);
            }
        }
        vector(words,at,decoded[d+3],decoded[d+7],decoded[d+11],512);
        decoded[d+12]=a[k+12];
        if(a[k+12]==0) words[at]=0xffffff;
    }
    private static int sign(double det) { return Math.abs(det)<=1e-6?0:det<0?-1:1; }
    private double neighbor(double original,int index,int direction) {
        double value=original+direction*(index==10?2.:1.)/scale;
        return value*scale>=32768 || value*scale< -32768?original:value;
    }
    private void replace(int node,int index,double value) {
        decoded[13*node+index]=value;
        int row=index/4,src=13*node+4*row;
        vector(words,node*step+2+2*row,decoded[src],decoded[src+1],decoded[src+2],scale);
    }
    private void interpolate(int i,int j,double f) {
        int a=i*13,b=j*13;
        for(int k=0;k<12;k++) matrix[k]=decoded[a+k]+f*(decoded[b+k]-decoded[a+k]);
        if(!rigid) return;
        double dot=0,n=0;
        for(int k=0;k<4;k++) dot+=quat[4*i+k]*quat[4*j+k];
        for(int k=0;k<4;k++) {
            double v=rot[k]=(1-f)*quat[4*i+k]+Math.copySign(f,dot)*quat[4*j+k];
            n+=v*v;
        }
        double x=rot[0],y=rot[1],z=rot[2],w=rot[3],s=2/n;
        matrix[0]=1-s*(y*y+z*z); matrix[1]=s*(x*y-z*w); matrix[2]=s*(x*z+y*w);
        matrix[4]=s*(x*y+z*w); matrix[5]=1-s*(x*x+z*z); matrix[6]=s*(y*z-x*w);
        matrix[8]=s*(x*z-y*w); matrix[9]=s*(y*z+x*w); matrix[10]=1-s*(x*x+y*y);
    }
    // Exact max L-infinity displacement of the local AABB, without allocating its corners.
    private double error(double[] src,int k,double[] box,int i,int j,double f) {
        interpolate(i,j,f);
        double actual=rigid?1:det(matrix,0),expected=det(src,k);
        boolean shown=decoded[i*13+12]!=0 && Math.abs(actual)>1e-6;
        boolean visible=src[k+12]!=0 && Math.abs(expected)>1e-6;
        if(shown!=visible) return Double.POSITIVE_INFINITY;
        if(!shown) return 0;
        if((actual<0)!=(expected<0)) return Double.POSITIVE_INFINITY;
        double worst=0;
        for(int r=0;r<3;r++) {
            int p=4*r;
            double lo=matrix[p+3]-(src[k+p+3]-motion.centre[r])*motion.unit,hi=lo;
            for(int c=0;c<3;c++) {
                double delta=matrix[p+c]-src[k+p+c];
                double x=box[c]*delta,y=box[c+3]*delta;
                lo+=Math.min(x,y); hi+=Math.max(x,y);
            }
            worst=Math.max(worst,Math.max(-lo,hi));
        }
        return worst;
    }
    private void bounds(double[] range,double[] box,int n) {
        for(int i=0;i<=n;i++) {
            if(decoded[13*i+12]==0) continue;
            interpolate(i,i,0);
            // Affine interpolation is inside the endpoint hull. For nlerp enclose the
            // whole arc by padding both endpoints with a bound on the chord deviation.
            double pad=.01;
            if(rigid) for(int j=Math.max(0,i-1);j<=Math.min(i+1,n);j++) {
                double dot=0,radius=0;
                for(int k=0;k<4;k++) dot+=quat[i*4+k]*quat[j*4+k];
                for(int k=0;k<3;k++) {
                    double r=Math.max(-box[k],box[k+3]);
                    radius+=r*r;
                }
                pad=Math.max(pad,.01+Math.sqrt(radius)*4*(1-Math.min(1,Math.abs(dot))));
            }
            for(int r=0;r<3;r++) {
                double lo=matrix[4*r+3],hi=lo;
                for(int c=0;c<3;c++) {
                    double x=matrix[4*r+c]*box[c],y=matrix[4*r+c]*box[c+3];
                    lo+=Math.min(x,y); hi+=Math.max(x,y);
                }
                range[r]=Math.min(range[r],lo-pad);
                range[r+3]=Math.max(range[r+3],hi+pad);
            }
        }
    }
    private int singularInterval;
    private int extraChecks;
    // At a determinant threshold, nearest component-wise rounding can put the crossing
    // on the wrong side of a probe even when both keys are correct. Try one LSB on either
    // endpoint and accept only after verifying the entire window, including its neighbors.
    private double refineCrossing(double[] src,int start,int stride,double[] box,int n,double[] times,int interval,int grid) {
        for(int i=interval;i<=Math.min(interval+1,n);i++) {
            int node=start+(i*(grid/n))*stride;
            for(int j=0;j<11;j++) if(j%4!=3) {
                double original=decoded[i*13+j];
                for(int dir=-1;dir<=1;dir+=2) {
                    double value=neighbor(original,j,dir);
                    if(value==original) continue;
                    decoded[i*13+j]=value;
                    if(sign(det(decoded,13*i))==sign(det(src,node))) {
                        if((extraChecks+=times.length)>2_000_000) {
                            decoded[i*13+j]=original;
                            return Double.POSITIVE_INFINITY;
                        }
                        double worst=verify(src,start,stride,box,n,times);
                        if(worst<=motion.tolerance) {
                            replace(i,j,value);
                            return worst;
                        }
                    }
                    decoded[i*13+j]=original;
                }
            }
        }
        return Double.POSITIVE_INFINITY;
    }
    private double verify(double[] src,int start,int stride,double[] box,int n,double[] times) {
        singularInterval=-1;
        Arrays.fill(blend,0,n+1,0);
        Arrays.fill(freeze,0,n+1,0);
        double worst=0;
        for(int k=0;k<times.length;k++) {
            if((k&1023)==0) motion.budget.check();
            double u=times[k]*n;
            int i=(int)Math.floor(u+1e-12),j=Math.min(n,i+1);
            int at=start+k*stride;
            double held=error(src,at,box,i,i,0);
            freeze[i]=Math.max(freeze[i],held);
            double e=decoded[j*13+12]==0?Double.POSITIVE_INFINITY:
                error(src,at,box,i,j,Math.max(0,u-i));
            blend[i]=Math.max(blend[i],e);
            worst=Math.max(worst,Math.min(freeze[i],blend[i]));
            if(worst>motion.tolerance) {
                if(!rigid && n>0 && Double.isInfinite(worst) && src[at+12]!=0
                    && decoded[13*i+12]!=0 && decoded[13*j+12]!=0
                    && Math.abs(det(src,at))<=.001) singularInterval=i;
                break;
            }
        }
        return worst;
    }
    private void commit(int entry,double[] box,int n,double worst,double[] range) {
        for(int i=0;i<n;i++) if(freeze[i]<blend[i])
            words[(i+1)*step-1]|=rigid?1<<23:1<<16;
        motion.worst=Math.max(motion.worst,worst);
        bounds(range,box,n);
        int size=(n+1)*step;
        var key=java.nio.IntBuffer.wrap(words,0,size);
        Integer address=shared.get(key);
        if(address==null) {
            address=tape.alloc(size);
            System.arraycopy(words,0,tape.data,address,size);
            shared.put(java.nio.IntBuffer.wrap(tape.data,address,size),address);
            stored+=n+1;
        }
        tape.data[entry]=address;
        tape.data[entry+1]=n|((rigid?1:2)<<12);
    }
    boolean fit(int entry,double[] src,int g,int grid,double[] times,double[] range,
             Animation clip,int window,int cadence) {
        int stride=motion.scratch.length,start=g*13;
        var group=motion.groups.get(g);
        double[] box=group.local;
        prepare(grid/2+1);
        rigid=true;
        boolean hidden=true;
        for(int k=start;k<src.length;k+=stride) {
            if(src[k+12]!=0) hidden=false;
            rigid&=rigid(src,k);
        }
        if(hidden) { tape.data[entry+1]=15<<12; return true; }
        step=rigid?4:8;
        scale=4096>>motion.shift;
        int previous=0;
        for(int n=0;n<=Math.min(grid/2,4095);n++) {
            if(n!=0 && grid%(2*n)!=0) continue;
            if(n!=0 && n<cadence && cadence%(2*n)!=0) continue;
            motion.budget.check();
            for(int i=0;i<=n;i++) encode(src,start+(n==0?0:i*(grid/n))*stride,i);
            double worst=verify(src,start,stride,box,n,times);
            if(singularInterval>=0 && extraChecks<2_000_000) {
                worst=refineCrossing(src,start,stride,box,n,times,singularInterval,grid);
                if(worst<=motion.tolerance) {
                    commit(entry,box,n,worst,range);
                    return true;
                }
            }
            if(worst>motion.tolerance) {
                previous=n;
                continue;
            }
            // The divisor grid can skip useful key counts (for example 12 keys when
            // the first passing divisor is 16). Try the intervening counts against
            // exact Clip poses before accepting the coarser divisor.
            int chosen=n;
            // Optional exact probes must leave enough budget to finish all remaining groups.
            if(cadence==0 && n>previous+1 && motion.canRefine(n)) {
                if(nodes==null) nodes=new double[motion.scratch.length];
                for(int candidate=Math.max(previous+1,n-6);candidate<n;candidate++) {
                    motion.budget.check();
                    double nodeError=0;
                    for(int i=0;i<=candidate;i++) {
                        motion.evaluateNode(clip,window,i,candidate,nodes);
                        if(rigid && !rigid(nodes,g*13)) { nodeError=Double.POSITIVE_INFINITY; break; }
                        encode(nodes,g*13,i);
                        nodeError=Math.max(nodeError,error(nodes,g*13,box,i,i,0));
                        if(nodeError>worst) break;
                    }
                    if(nodeError>worst) continue;
                    double measured=Math.max(nodeError,verify(src,start,stride,box,candidate,times));
                    if(measured<=worst) {
                        chosen=candidate;
                        worst=measured;
                        break;
                    }
                }
                if(chosen==n) {
                    // Failed non-divisor attempts reused the working arrays.
                    for(int i=0;i<=n;i++) encode(src,start+(n==0?0:i*(grid/n))*stride,i);
                    worst=verify(src,start,stride,box,n,times);
                }
            }
            commit(entry,box,chosen,worst,range);
            return true;
        }
        return false;
    }
}

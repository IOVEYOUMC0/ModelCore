package lab.modelcore;

import java.util.Arrays;
import lab.modelcore.api.AnimationController.Blend;
import lab.modelcore.compiler.RuntimeControllerSpec.Mask;
import org.joml.Quaterniond;

/** One instance's reusable local transform scratch. Never blends world matrices. */
final class AnimationMixer {
    final double[] pose;
    private final double[] bind,weighted,weights;
    private final Quaterniond a=new Quaterniond(),b=new Quaterniond(),q=new Quaterniond();
    private boolean pending;
    AnimationMixer(double[] bind) {
        this.bind=bind;
        pose=bind.clone();
        weighted=new double[bind.length];
        weights=new double[bind.length];
    }
    void begin() {
        System.arraycopy(bind,0,pose,0,pose.length);
        pending=false;
    }
    private Quaterniond read(Quaterniond target,double[] values,int p) {
        target.set(values[p+3],values[p+4],values[p+5],values[p+6]);
        if(!(target.lengthSquared()>1e-20 && Double.isFinite(target.lengthSquared())))
            throw new IllegalArgumentException("Invalid animation quaternion");
        return target.normalize();
    }
    private void store(Quaterniond src,double[] values,int p) {
        src.normalize();
        values[p+3]=src.x; values[p+4]=src.y; values[p+5]=src.z; values[p+6]=src.w;
    }
    void add(double[] values,byte[] channels,Mask mask,Blend mode,double w) {
        add(values,channels,mask,mode,w,null);
    }
    // A weighted voice can have different effective weights on each channel when
    // interrupted. Collapse only that voice, leaving its peers in the same group.
    record Weighted(double[] pose,double[] weights) {}
    Weighted freeze() { return new Weighted(weighted.clone(),pending?weights.clone():new double[weights.length]); }
    void add(Weighted frozen,byte[] channels,double w) {
        add(frozen.pose,channels,null,Blend.WEIGHTED,w,frozen.weights);
    }
    private void add(double[] values,byte[] channels,Mask mask,Blend mode,double w,double[] factors) {
        if(!(w>=0 && w<=1)) throw new IllegalArgumentException("Invalid blend weight");
        if(w==0) return;
        boolean group=mode==Blend.WEIGHTED,delta=mode==Blend.ADDITIVE;
        if(group && !pending) {
            Arrays.fill(weights,0);
            pending=true;
        }
        if(!group) flush();
        var target=group?weighted:pose;
        for(int i=0,p=0;i<channels.length;i++,p+=8) {
            int bits=channels[i];
            if(bits==0 || mask!=null && !mask.includes(i)) continue;
            if((bits&1)!=0) {
                double part=factors==null?w:w*factors[p];
                double f=group && part>0?part/(weights[p]+=part):part;
                for(int k=p;k<p+3;k++) {
                    if(delta) target[k]+=(values[k]-bind[k])*w;
                    else target[k]=f==1?values[k]:target[k]+(values[k]-target[k])*f;
                }
            }
            if((bits&2)!=0 && (factors==null || factors[p+3]>0)) {
                double part=factors==null?w:w*factors[p+3];
                double f=group?part/(weights[p+3]+=part):part;
                read(b,values,p);
                if(delta) {
                    read(q,bind,p).conjugate().mul(b);
                    read(a,pose,p).mul(b.identity().slerp(q,w));
                } else if(f==1) a.set(b);
                else read(a,target,p).slerp(b,f);
                store(a,target,p);
            }
            if((bits&4)!=0 && (factors==null || factors[p+7]>0)) {
                int k=p+7;
                if(!(bind[k]>0 && values[k]>0 && Double.isFinite(values[k])))
                    throw new IllegalArgumentException("Invalid animation scale");
                double part=factors==null?w:w*factors[k];
                double f=group?part/(weights[k]+=part):part;
                if(delta) target[k]*=Math.pow(values[k]/bind[k],w);
                else target[k]=f==1?values[k]:target[k]+(values[k]-target[k])*f;
            }
        }
    }
    void flush() {
        if(!pending) return;
        pending=false;
        for(int p=0;p<pose.length;p+=8) {
            double t=Math.min(1,weights[p]);
            if(t>0) for(int k=p;k<p+3;k++) pose[k]+=(weighted[k]-pose[k])*t;
            double r=Math.min(1,weights[p+3]);
            if(r>0) store(read(a,pose,p).slerp(read(b,weighted,p),r),pose,p);
            double s=Math.min(1,weights[p+7]);
            if(s>0) pose[p+7]+=(weighted[p+7]-pose[p+7])*s;
        }
    }
}

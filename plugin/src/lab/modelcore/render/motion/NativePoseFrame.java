package lab.modelcore.render.motion;

import java.util.Arrays;
import lab.modelcore.compiler.NativeRig;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * One bounded entry for adjacent synchronized displays. The pose can survive a change
 * of parent, but the published transforms cannot. Near and far samples own separate
 * frames. A per-instance override never reads or populates the transform cache.
 */
public final class NativePoseFrame {
    private final float[][] values=new float[NativeRig.MAX_GROUPS][10];
    private final Transformation[] transforms=new Transformation[NativeRig.MAX_GROUPS];
    private final Vector3f offset=new Vector3f(),translation=new Vector3f(),size=new Vector3f();
    private final Quaternionf rotation=new Quaternionf(),identity=new Quaternionf(),parent=new Quaternionf();
    private NativeRig rig;
    private int clip;
    private double phase;
    private float scale;
    private boolean complete;

    public boolean prepare(NativeRig rig,int clip,double phase,float scale,Vector3f offset,Quaternionf parent) {
        boolean samePose=this.rig==rig && this.clip==clip && this.phase==phase;
        if(!samePose) complete=false;
        if(samePose && this.scale==scale && this.offset.equals(offset) && this.parent.equals(parent)) return true;
        clearTransforms();
        this.rig=rig;
        this.clip=clip;
        this.phase=phase;
        this.scale=scale;
        this.offset.set(offset);
        this.parent.set(parent);
        return samePose;
    }
    public boolean complete() { return complete; }
    public void markComplete() { complete=true; }
    public float[] value(int index) { return values[index]; }
    public Transformation transform(int index) { return transforms[index]; }

    private void clearTransforms() {
        if(rig!=null) Arrays.fill(transforms,0,rig.groups(),null);
    }
    public void clear() {
        clearTransforms();
        rig=null;
        complete=false;
    }

    public Transformation snapshot(float scale,Vector3f offset,Quaternionf parent,float[] value,int index,boolean share) {
        if(share && transforms[index]!=null) return transforms[index];
        rotation.set(parent).mul(value[3],value[4],value[5],value[6]).normalize();
        translation.set(value[0],value[1],value[2]).mul(scale).rotate(parent).add(offset);
        size.set(value[7],value[8],value[9]).mul(scale);
        // Bukkit copies the scratch vectors. The network can retain this transform after flush.
        var result=new Transformation(translation,rotation,size,identity);
        if(share) transforms[index]=result;
        return result;
    }
}

package lab.modelcore;

import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.compiler.NativeControls;
import org.bukkit.Location;
import org.joml.Matrix4d;
import org.joml.Quaterniond;
import org.joml.Quaternionfc;
import org.joml.Vector3d;
import org.joml.Vector3fc;

/** Scratch and validated edits owned by a single live display. Never shared by the tick caches. */
final class NativeBonePose {
    private NativeControls controls;
    private final List<BoneNode> nodes;
    private final double[] local;
    private final BoneOverride[] changes;
    private final boolean[] changed;
    private final Matrix4d[] original,edited,delta;
    private final Matrix4d root=new Matrix4d();
    private final Matrix4d scratch=new Matrix4d(),transform=new Matrix4d();
    private final Quaterniond rotation=new Quaterniond();
    private final Vector3d point=new Vector3d();
    private final double[] correction=new double[12];
    private Map<String,BoneOverride> overrides=Map.of();
    private boolean mixed;
    NativeSprings springs;
    private int clip=-1;
    private double phase;

    NativeBonePose(NativeControls controls) {
        this.controls=Objects.requireNonNull(controls);
        nodes=describe(controls);
        local=new double[8*controls.bones()];
        original=matrices(controls.bones());
        edited=matrices(controls.bones());
        delta=matrices(controls.bones());
        changes=new BoneOverride[controls.bones()];
        changed=new boolean[changes.length];
    }
    private static Matrix4d[] matrices(int n) {
        var result=new Matrix4d[n];
        Arrays.setAll(result,i->new Matrix4d());
        return result;
    }
    static List<BoneNode> describe(NativeControls source) {
        return source==null?List.of():source.nodes().stream()
            .map(n->new BoneNode(n.key(),n.id(),n.name(),n.parent(),n.writable(),n.locator())).toList();
    }
    private NativeConstraints constraints;
    private boolean ownRecipe;
    private Quaterniond[] constrained;
    boolean constrained() { return constraints!=null; }
    boolean constraints(BoneConstraints recipe,boolean privateView) {
        Objects.requireNonNull(recipe);
        NativeConstraints next=recipe.rules().isEmpty()?null:new NativeConstraints(controls,recipe);
        ownRecipe=privateView;
        if(next==null?constraints==null:constraints!=null && constraints.recipe.equals(recipe)) return false;
        plan(next);
        return true;
    }
    private void plan(NativeConstraints next) {
        constraints=next;
        if(next!=null && constrained==null) {
            constrained=new Quaterniond[changes.length];
            Arrays.setAll(constrained,i->new Quaterniond());
        }
        if(next==null) constrained=null;
        invalidate();
    }
    boolean active() { return mixed || constraints!=null || springs!=null && springs.enabled() || !overrides.isEmpty(); }
    Map<String,BoneOverride> overrides() { return overrides; }
    int find(String key) { return controls.resolve(key); }
    private long mixedRevision=Long.MIN_VALUE;
    void sampleMixed(NativeControls source,int clip,double phase,double[] target,long revision) {
        if(mixed && this.controls==source && this.clip==clip && this.phase==phase && mixedRevision==revision) return;
        sample(source,clip,phase,target);
        mixedRevision=revision;
    }
    private long revision,inherited=Long.MIN_VALUE;
    long evaluations;
    void invalidate() { clip=-1; revision++; }
    /** A visual clip on the same skeleton uses separate sample scratch, but reads
     * the base corrections and never advances or copies the physics simulation. */
    void inherit(NativeBonePose base) {
        if(inherited==base.revision && overrides==base.overrides && springs==base.springs) return;
        inherited=base.revision;
        if(overrides!=base.overrides) {
            overrides=base.overrides;
            System.arraycopy(base.changes,0,changes,0,changes.length);
        }
        if(!ownRecipe && constraints!=base.constraints) plan(base.constraints);
        springs=base.springs;
        invalidate();
    }
    int writable(String key) {
        int index=find(key);
        if(!nodes.get(index).writable()) throw new IllegalArgumentException("Read-only runtime node "+key);
        return index;
    }
    boolean update(Map<String,BoneOverride> edits) {
        if(edits.isEmpty() || edits.size()>changes.length) throw new IllegalArgumentException("Invalid bone batch size");
        var next=new HashMap<>(overrides);
        var touched=new BitSet();
        for(var entry:edits.entrySet()) {
            int i=writable(entry.getKey());
            if(touched.get(i)) throw new IllegalArgumentException("Duplicate bone "+entry.getKey());
            touched.set(i);
            next.put(nodes.get(i).key(),Objects.requireNonNull(entry.getValue()));
        }
        return commit(next);
    }
    boolean clear(String key) {
        var next=new HashMap<>(overrides);
        next.remove(nodes.get(writable(key)).key());
        return commit(next);
    }
    boolean clearAll() { return commit(Map.of()); }
    private void validateScales(NativeControls source,Map<String,BoneOverride> next) {
        var low=new double[changes.length];
        var high=new double[changes.length];
        // The first controls.bones() entries are source bones. Locators are
        // metadata nodes appended after them and do not have animation tracks.
        for(int i=0;i<source.bones();i++) {
            var node=nodes.get(i);
            var edit=next.get(node.key());
            low[i]=node.parent()<0?1:low[node.parent()];
            high[i]=node.parent()<0?1:high[node.parent()];
            if(edit!=null && edit.scale()!=null) {
                double min=edit.scale(),max=min;
                // The part already contains its authored scale. REPLACE applies
                // the ratio between the requested and the authored local scale.
                if(edit.mode()==BoneOverride.Mode.REPLACE) {
                    min/=source.maximumScale(i);
                    max/=source.minimumScale(i);
                }
                // Any one override must also be safe to clear independently.
                low[i]*=Math.min(1,min);
                high[i]*=Math.max(1,max);
            }
            if(!(low[i]>=1./256 && high[i]<=256))
                throw new IllegalArgumentException("Combined bone scale must be within 1/256..256 at "+node.key());
        }
    }
    void checkPage(NativeControls source) {
        if(source==controls) return;
        if(!controls.compatible(source)) throw new IllegalStateException("Incompatible Native control skeleton");
        if(active()) validateScales(source,overrides);
    }
    private boolean commit(Map<String,BoneOverride> next) {
        if(overrides.equals(next)) return false;
        validateScales(controls,next);
        overrides=Map.copyOf(next);
        for(int i=0;i<changes.length;i++) changes[i]=overrides.get(nodes.get(i).key());
        clip=-1;
        return true;
    }

    void bind(NativeControls source) {
        if(source!=controls) {
            checkPage(source);
            controls=source;
            this.clip=-1;
        }
    }
    void sample(NativeControls source,int clip,double phase) {
        sample(source,clip,phase,null);
    }
    /** Use an exact baked key as the correction reference for arbitrary local animation. */
    void sample(NativeControls source,int clip,double phase,double[] target) {
        bind(source);
        if(target==null && !mixed && this.clip==clip && this.phase==phase) return;
        evaluations++;
        mixedRevision=Long.MIN_VALUE;
        mixed=target!=null;
        this.clip=-1;
        controls.sample(clip,mixed?0:phase,local);
        if(constraints!=null) {
            double[] input=mixed?target:local;
            for(int i=0;i<changes.length;i++) {
                int p=i*8;
                constrained[i].set(input[p+3],input[p+4],input[p+5],input[p+6]);
                manualRotation(constrained[i],changes[i]);
            }
            constraints.apply(constrained,point);
        }
        for(int i=0;i<changes.length;i++) {
            var node=controls.nodes().get(i);
            int parent=node.parent();
            int p=i*8;
            double x=local[p],y=local[p+1],z=local[p+2],scale=local[p+7];
            rotation.set(local[p+3],local[p+4],local[p+5],local[p+6]);
            compose(original,i,parent,node.pivot(),x,y,z,scale);
            if(mixed) {
                x=target[p]; y=target[p+1]; z=target[p+2]; scale=target[p+7];
                rotation.set(target[p+3],target[p+4],target[p+5],target[p+6]);
            }
            var edit=changes[i];
            if(edit!=null) {
                boolean replace=edit.mode()==BoneOverride.Mode.REPLACE;
                var t=edit.translation();
                if(t!=null) {
                    x=(replace?0:x)+t.x();
                    y=(replace?0:y)+t.y();
                    z=(replace?0:z)+t.z();
                }
                if(constraints==null) manualRotation(rotation,edit);
                if(edit.scale()!=null) scale=(replace?1:scale)*edit.scale();
            }
            if(constraints!=null) rotation.set(constrained[i]);
            boolean spring=springs!=null && springs.apply(i,rotation);
            changed[i]=spring || mixed || constraints!=null && constraints.targets.get(i) ||
                (parent>=0 && changed[parent]) || edit!=null && !identity(edit);
            if(!changed[i]) {
                edited[i].set(original[i]);
                continue;
            }
            compose(edited,i,parent,node.pivot(),x,y,z,scale);
            if(mixed || node.writable()) {
                // Correct the already animated rig. Never apply its bind or the animated pivot twice.
                original[i].invertAffine(scratch);
                edited[i].mulAffine(scratch,delta[i]);
            }
        }
        this.clip=clip;
        this.phase=phase;
    }
    private static void manualRotation(Quaterniond rotation,BoneOverride edit) {
        if(edit==null || edit.rotation()==null) return;
        var q=edit.rotation();
        if(edit.mode()==BoneOverride.Mode.REPLACE) rotation.set(q.x(),q.y(),q.z(),q.w());
        else rotation.mul(q.x(),q.y(),q.z(),q.w()).normalize();
    }
    private static boolean identity(BoneOverride edit) {
        var t=edit.translation();
        var q=edit.rotation();
        return edit.mode()==BoneOverride.Mode.ADD && (edit.scale()==null || edit.scale()==1) &&
            (t==null || t.x()==0 && t.y()==0 && t.z()==0) && (q==null || q.x()==0 && q.y()==0 && q.z()==0);
    }
    private void compose(Matrix4d[] matrices,int index,int parent,List<Double> pivot,
                         double x,double y,double z,double scale) {
        var m=matrices[index];
        if(parent<0) m.identity(); else m.set(matrices[parent]);
        double px=pivot.get(0),py=pivot.get(1),pz=pivot.get(2);
        m.translate(px+x,py+y,pz+z).rotate(rotation).scale(scale).translate(-px,-py,-pz);
    }
    /** Conjugate the model-space correction by the same origin and world unit as NativeRig. */
    void apply(int part,float[] values) {
        int owner=controls.partOwner(part);
        if(owner<0 || !changed[owner]) return;
        var matrix=delta[owner];
        double unit=controls.unit();
        double ox=controls.origin(0),oy=controls.origin(1),oz=controls.origin(2);
        matrix.transformPosition(ox+values[0]/unit,oy+values[1]/unit,oz+values[2]/unit,point);
        values[0]=(float)((point.x-ox)*unit);
        values[1]=(float)((point.y-oy)*unit);
        values[2]=(float)((point.z-oz)*unit);
        rotation.setFromUnnormalized(matrix).normalize().mul(values[3],values[4],values[5],values[6]).normalize();
        values[3]=(float)rotation.x; values[4]=(float)rotation.y;
        values[5]=(float)rotation.z; values[6]=(float)rotation.w;
        double scale=matrix.getScale(point).x;
        for(int i=7;i<10;i++) values[i]*=scale;
        for(float v:values) if(!Float.isFinite(v)) throw new IllegalStateException("Invalid Native override transform");
    }
    /** Source-space correction used by the existing CPU sampler for arbitrary descendants. */
    double[] correction(int source) {
        int owner=controls.sourceOwner(source);
        if(owner<0 || !changed[owner]) return null;
        copy(delta[owner],correction);
        return correction;
    }
    private static void copy(Matrix4d m,double[] dst) {
        dst[0]=m.m00(); dst[1]=m.m10(); dst[2]=m.m20(); dst[3]=m.m30();
        dst[4]=m.m01(); dst[5]=m.m11(); dst[6]=m.m21(); dst[7]=m.m31();
        dst[8]=m.m02(); dst[9]=m.m12(); dst[10]=m.m22(); dst[11]=m.m32();
    }
    private List<Double> matrix(Matrix4d value) {
        copy(value,correction);
        return lab.modelcore.compiler.Data.values(correction);
    }
    interface Access {
        boolean valid();
        void prepare(Matrix4d root);
        default boolean visible(int node) { return true; }
    }
    static NativeSampler.Bones offline(NativeControls controls) {
        class Cursor implements NativeSampler.Bones,Access {
            final NativeBonePose sample=new NativeBonePose(controls);
            final Matrix4d anchor=new Matrix4d();
            @Override public void sample(int clip,double phase,double[] root) {
                if(root.length!=12) throw new IllegalArgumentException("Expected a row-major 3x4 root");
                for(double v:root) if(!Double.isFinite(v)) throw new IllegalArgumentException("Non-finite root");
                sample.sample(controls,clip,phase);
                anchor.set(root[0],root[4],root[8],0,root[1],root[5],root[9],0,
                    root[2],root[6],root[10],0,root[3],root[7],root[11],1);
            }
            public boolean valid() { return sample.clip>=0; }
            public void prepare(Matrix4d root) {
                if(!valid()) throw new IllegalStateException("Sample a clip first");
                root.set(anchor);
            }
            public BonePoint point(String name) { return sample.point(name,this); }
        }
        return new Cursor();
    }
    BonePoint point(String key,Access access) {
        int i=find(key);
        return new BonePoint() {
            public BoneNode node() { return nodes.get(i); }
            public Geometry geometry() {
                boolean found=false;
                for(int part=0;part<controls.parts();part++) {
                    int coverage=controls.coverage(part,i,false);
                    if(coverage<0) return Geometry.MERGED;
                    if(coverage>0) found=true;
                }
                return found?Geometry.INDEPENDENT:Geometry.EMPTY;
            }
            public boolean valid() { return access.valid(); }
            public boolean visible() { return valid() && access.visible(i); }
            public BonePose pose() {
                access.prepare(root);
                return snapshot(i);
            }
            public void matrix(Space space,double[] dst,int offset) {
                Objects.checkFromIndexSize(offset,12,dst.length);
                access.prepare(root);
                modelMatrix(i);
                var matrix=switch(space) {
                    case LOCAL -> localMatrix(i);
                    case MODEL -> transform;
                    case WORLD -> worldMatrix(root);
                };
                copy(matrix,correction);
                System.arraycopy(correction,0,dst,offset,12);
            }
        };
    }
    static Matrix4d root(Matrix4d dst,Location at,Vector3fc offset,Quaternionfc parent,float scale) {
        return dst.translation(at.getX(),at.getY(),at.getZ())
            .rotateY(-Math.toRadians(at.getYaw())).rotateX(Math.toRadians(at.getPitch()))
            .translate(offset.x(),offset.y(),offset.z()).rotate(parent).scale(scale);
    }
    BonePose pose(String key,Location at,Vector3fc offset,Quaternionfc parent,float scale) {
        root(root,at,offset,parent,scale);
        return snapshot(find(key));
    }
    BonePose pose(String key,Access access) {
        int i=find(key);
        access.prepare(root);
        return snapshot(i);
    }
    private BonePose snapshot(int i) {
        modelMatrix(i);
        return new BonePose(nodes.get(i),clip,phase,matrix(localMatrix(i)),matrix(transform),matrix(worldMatrix(root)));
    }
    private void modelMatrix(int i) {
        var node=controls.nodes().get(i);
        var p=node.pivot();
        transform.set(edited[node.locator()?node.parent():i]).translate(p.get(0),p.get(1),p.get(2));
        if(node.locator()) {
            var r=node.rotation();
            transform.rotateZYX(Math.toRadians(r.get(2)),Math.toRadians(r.get(1)),Math.toRadians(r.get(0)));
        }
    }
    private Matrix4d localMatrix(int i) {
        int ancestor=controls.nodes().get(i).parent();
        if(ancestor<0) return scratch.set(transform);
        var pivot=controls.nodes().get(ancestor).pivot();
        return scratch.set(edited[ancestor]).translate(pivot.get(0),pivot.get(1),pivot.get(2))
            .invertAffine().mulAffine(transform);
    }
    private Matrix4d worldMatrix(Matrix4d root) {
        return scratch.set(root).scale(controls.unit())
            .translate(-controls.origin(0),-controls.origin(1),-controls.origin(2)).mulAffine(transform);
    }
    /** Position in blocks with a unit orientation/scale basis for child displays. */
    Matrix4d mount(int index,Matrix4d dst) {
        modelMatrix(index);
        return dst.scale(controls.unit()).translate(-controls.origin(0),-controls.origin(1),-controls.origin(2))
            .mulAffine(transform).scale(1/controls.unit());
    }
}

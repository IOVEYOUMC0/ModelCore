package lab.modelcore;

import java.util.List;
import java.util.Objects;
import lab.modelcore.api.BoneBox;
import lab.modelcore.api.BoneSampler;
import lab.modelcore.compiler.Affine;
import lab.modelcore.compiler.ModelPose;
import org.bukkit.Location;
import org.joml.Matrix4d;
import org.joml.Quaternionfc;
import org.joml.Vector3fc;

/** No reference from a retained sampler to a Bukkit world, a display, or a resource generation. */
record RuntimeBones(String modelId,String version,List<String> nodes,ModelPose.Prepared program) implements BoneSampler {
    RuntimeBones {
        nodes=List.copyOf(nodes);
        if(nodes.size()!=program.size()) throw new IllegalArgumentException("Bone selection size mismatch");
    }
    @Override public int activeBones() { return program.activeBones(); }
    @Override public double seconds(int clip) { return program.seconds(clip); }
    @Override public java.util.Map<String,String> inputs(int clip) {
        var result=new java.util.TreeMap<String,String>();
        program.inputs(clip).forEach((key,value)->result.put(key,value.name()));
        return java.util.Map.copyOf(result);
    }
    @Override public List<lab.modelcore.api.AnimationTimeline.Marker> events(int clip) {
        double end=seconds(clip);
        return program.events(clip).stream().filter(e->e.seconds()<=end).map(e->
            new lab.modelcore.api.AnimationTimeline.Marker(e.seconds(),e.kind(),e.payload())).toList();
    }
    @Override public Frame frame() { return new Buffer(); }

    static Buffer match(Frame frame,String model,String version) {
        if(!(frame instanceof Buffer b) || !b.matches(model,version))
            throw new IllegalArgumentException("Expected a current bone frame for "+model);
        return b;
    }

    final class Buffer implements Frame {
        private final ModelPose.Prepared.Cursor cursor=program.cursor();
        private final double[] source=new double[program.size()*12], placed=new double[source.length];
        private final boolean[] shown=new boolean[program.size()];
        private final Matrix4d parent=new Matrix4d();
        private final double[] rows=new double[12];
        private final double[] corrected=new double[12];
        private double[] data;
        private int clip;
        private double phase;
        private boolean mixed;

        private boolean matches(String id,String key) { return modelId.equals(id) && version.equals(key); }
        private void ready() {
            if(data==null) throw new IllegalStateException("Sample a pose first");
        }
        private int at(int node) {
            ready();
            return 12*Objects.checkIndex(node,shown.length);
        }
        @Override public int clip() { ready(); return clip; }
        @Override public double phase() { ready(); return phase; }
        @Override public boolean worldSpace() { ready(); return data==placed; }
        @Override public boolean visible(int node) { ready(); return shown[node]; }

        private void evaluate(int clip,double phase) {
            // A frame can serve multiple synchronised displays. Only the source pose may be reused.
            boolean same=!mixed && data!=null && this.clip==clip && Double.compare(this.phase,phase)==0;
            data=null;
            if(!same) cursor.sample(clip,phase,source,shown);
            mixed=false;
            this.clip=clip;
            this.phase=phase;
        }
        @Override public void sample(int clip,double phase) {
            evaluate(clip,phase);
            data=source;
        }

        @Override public void sample(int clip,double phase,Mix mix) {
            data=null;
            lab.modelcore.compiler.Molang.Runtime runtime=mix.queries()==null?null:mix.queries()::resolve;
            cursor.begin(clip,phase,runtime);
            finishMix(clip,phase,mix,runtime);
        }
        @Override public void transition(int previous,double from,int target,double to,double weight,Mix mix) {
            data=null;
            lab.modelcore.compiler.Molang.Runtime runtime=mix.queries()==null?null:mix.queries()::resolve;
            cursor.begin(previous,from,runtime);
            cursor.transition(target,to,weight,runtime);
            finishMix(target,to,mix,runtime);
        }
        private void finishMix(int clip,double phase,Mix mix,lab.modelcore.compiler.Molang.Runtime runtime) {
            for(var l:mix.layers()) cursor.overlay(l.clip(),l.phase(),l.weight(),l.mask(),runtime);
            for(var a:mix.adjustments()) cursor.adjust(a.node(),a.rx(),a.ry(),a.rz(),a.x(),a.y(),a.z(),
                a.sx(),a.sy(),a.sz(),a.visible());
            cursor.finish(source,shown);
            this.clip=clip;
            this.phase=phase;
            mixed=true;
            data=source;
        }

        void world(int clip,double phase,Location at,Vector3fc translation,Quaternionfc left,
                   double sx,double sy,double sz,Quaternionfc right) {
            world(clip,phase,at,translation,left,sx,sy,sz,right,null);
        }
        void world(int clip,double phase,Location at,Vector3fc translation,Quaternionfc left,
                   double sx,double sy,double sz,Quaternionfc right,NativeBonePose overrides) {
            evaluate(clip,phase);
            // The item's Y half turn cancels the client's ItemDisplay half turn. The source already
            // includes the animated bone chain, so do not apply Native part motion a second time.
            parent.translation(at.getX(),at.getY(),at.getZ())
                .rotateY(-Math.toRadians(at.getYaw())).rotateX(Math.toRadians(at.getPitch()))
                .translate(translation.x(),translation.y(),translation.z()).rotate(left).scale(sx,sy,sz);
            if(right!=null) parent.rotate(right);
            parent.scale(program.unit()).translate(-program.origin(0),-program.origin(1),-program.origin(2));
            rows[0]=parent.m00(); rows[1]=parent.m10(); rows[2]=parent.m20(); rows[3]=parent.m30();
            rows[4]=parent.m01(); rows[5]=parent.m11(); rows[6]=parent.m21(); rows[7]=parent.m31();
            rows[8]=parent.m02(); rows[9]=parent.m12(); rows[10]=parent.m22(); rows[11]=parent.m32();
            // Keep the unmodified source frame reusable by a second display at the same phase.
            for(int i=0;i<source.length;i+=12) {
                var delta=overrides!=null && overrides.active()
                    ? overrides.correction(program.sourceBone(i/12)) : null;
                if(delta==null) Affine.compose(rows,0,source,i,placed,i);
                else {
                    Affine.compose(delta,0,source,i,corrected,0);
                    Affine.compose(rows,0,corrected,0,placed,i);
                }
            }
            for(double value:placed) if(!Double.isFinite(value)) throw new IllegalStateException("Invalid display pose");
            data=placed;
        }

        @Override public void matrix(int node,double[] dst,int offset) {
            int base=at(node);
            System.arraycopy(data,base,dst,offset,12);
        }
        @Override public void point(int node,double x,double y,double z,double[] dst,int offset) {
            int base=at(node);
            Objects.checkFromIndexSize(offset,3,dst.length);
            if(!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
                throw new IllegalArgumentException("Invalid bone offset");
            for(int i=0;i<3;i++,base+=4)
                dst[offset+i]=data[base]*x+data[base+1]*y+data[base+2]*z+data[base+3];
        }
        @Override public double intersect(int node,BoneBox box,double ox,double oy,double oz,
                                           double dx,double dy,double dz,double maxDistance) {
            int base=at(node);
            return shown[node]?box.intersect(data,base,ox,oy,oz,dx,dy,dz,maxDistance):Double.POSITIVE_INFINITY;
        }
    }
}

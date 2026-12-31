package lab.modelcore.api;

import java.util.*;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Experimental rigid retargeter for exported Native bones. A reference clip and phase are
 * explicit because the first frame of a clip need not be the author's bind pose. Map keys
 * are semantic names. To mirror left/right limbs, pair opposite slots and set mirrorX.
 * All poses are local, in author pixels. No Bukkit access or mutable global cache.
 */
public final class Retargeting {
    private Retargeting() {}
    private static final double[] ROOT={1,0,0,0, 0,1,0,0, 0,0,1,0};
    public record Reference(int clip,double phase) {
        public Reference { check(clip,phase); }
    }
    public enum Status { READY, PARTIAL, UNAVAILABLE }
    public record Joint(String source,String target,boolean required,boolean rotation,boolean translation,
                        double lengthRatio,boolean mirrorX,BoneOverride.Rotation axes) {
        public Joint {
            if(source==null || target==null || source.isBlank() || target.isBlank() ||
                    !(rotation || translation) || !(lengthRatio>0 && Double.isFinite(lengthRatio)))
                throw new IllegalArgumentException("Expected a named joint, enabled channel and positive length ratio");
            Objects.requireNonNull(axes);
        }
        public static Joint rotation(String source,String target) {
            return new Joint(source,target,true,true,false,1,false,new BoneOverride.Rotation(0,0,0,1));
        }
    }
    private record Key(String from,String to,Reference source,Reference target,Map<String,Joint> joints) {}
    /** Bounded, caller-owned cache. Reuse a cache across jobs, and one cursor per worker. */
    public static final class Cache {
        private final Map<Key,Plan> plans=new LinkedHashMap<>();
        public synchronized Plan bind(NativeSampler from,Reference source,NativeSampler to,Reference target,
                                      Map<String,Joint> joints) {
            if(joints.isEmpty() || joints.size()>128 || joints.keySet().stream().anyMatch(String::isBlank))
                throw new IllegalArgumentException("Expected 1..128 semantic joint keys");
            var key=new Key(from.version(),to.version(),Objects.requireNonNull(source),Objects.requireNonNull(target),Map.copyOf(joints));
            if(from.boneNodes().isEmpty() || to.boneNodes().isEmpty()) return new Plan(from,to,key);
            var cached=plans.get(key);
            if(cached!=null) return cached;
            var plan=new Plan(from,to,key);
            if(plans.size()>=32) plans.remove(plans.keySet().iterator().next());
            plans.put(key,plan);
            return plan;
        }
        public synchronized void clear() { plans.clear(); }
    }
    private record Bind(String source,String target,Joint rule,Quaterniond axes,Quaterniond inverse,
                        Quaterniond intoBind,Quaterniond toBind,Vector3d origin) {}
    public static final class Plan {
        private final NativeSampler source;
        private final List<Bind> bindings;
        private final Map<String,String> issues;
        private final Status status;
        private final Key key;
        private Plan(NativeSampler a,NativeSampler b,Key key) {
            this.key=key;
            source=a;
            var result=new ArrayList<Bind>();
            var problems=new LinkedHashMap<String,String>();
            var outputs=new HashSet<String>();
            boolean invalid=false;
            NativeSampler.Bones left=null,right=null;
            if(!a.boneNodes().isEmpty() && !b.boneNodes().isEmpty()) {
                left=a.bones(); right=b.bones();
                left.sample(key.source.clip,key.source.phase,ROOT.clone());
                right.sample(key.target.clip,key.target.phase,ROOT.clone());
            }
            for(var entry:new TreeMap<>(key.joints).entrySet()) {
                var joint=entry.getValue();
                try {
                    if(left==null) throw new IllegalArgumentException("Missing exported skeleton");
                    var l=left.point(joint.source);
                    var r=right.point(joint.target);
                    if(!r.node().writable()) throw new IllegalArgumentException("Read-only target "+joint.target);
                    var axes=new Quaterniond(joint.axes.x(),joint.axes.y(),joint.axes.z(),joint.axes.w());
                    var m=new double[12];
                    l.matrix(BonePoint.Space.LOCAL,m,0);
                    var origin=new Vector3d(m[3],m[7],m[11]);
                    var inv=orientation(m).conjugate();
                    r.matrix(BonePoint.Space.LOCAL,m,0);
                    var target=orientation(m);
                    if(!outputs.add(r.node().key())) {
                        invalid=true;
                        throw new IllegalArgumentException("Duplicate target "+r.node().key());
                    }
                    result.add(new Bind(l.node().key(),r.node().key(),joint,axes,
                        new Quaterniond(axes).conjugate(),inv,target,origin));
                } catch(IllegalArgumentException ex) {
                    problems.put(entry.getKey(),joint.source+" -> "+joint.target+": "+ex.getMessage());
                    invalid|=joint.required;
                }
            }
            bindings=List.copyOf(result);
            issues=Map.copyOf(problems);
            status=invalid || result.isEmpty()?Status.UNAVAILABLE:problems.isEmpty()?Status.READY:Status.PARTIAL;
        }
        public Status status() { return status; }
        public Map<String,String> issues() { return issues; }
        public String sourceVersion() { return key.from; }
        public String targetVersion() { return key.to; }
        public Cursor cursor() {
            if(status==Status.UNAVAILABLE) throw new IllegalStateException("Unusable mapping "+issues);
            return new Cursor(this);
        }
    }
    public static final class Cursor {
        private final Plan plan;
        private final NativeSampler.Bones sampler;
        private final List<BonePoint> points;
        private final double[] scratch=new double[12],root=ROOT.clone();
        private Cursor(Plan plan) {
            this.plan=plan;
            sampler=plan.source.bones();
            points=plan.bindings.stream().map(b->sampler.point(b.source)).toList();
        }
        /** A validated batch for NativeDisplay.setBoneOverrides. Unmapped channels are omitted. */
        public Map<String,BoneOverride> sample(int clip,double phase) {
            check(clip,phase);
            sampler.sample(clip,phase,root);
            var edits=new LinkedHashMap<String,BoneOverride>();
            for(int i=0;i<points.size();i++) {
                var b=plan.bindings.get(i);
                var rule=b.rule;
                points.get(i).matrix(BonePoint.Space.LOCAL,scratch,0);
                BoneOverride.Rotation q=null;
                BoneOverride.Translation t=null;
                if(rule.rotation) {
                    var delta=orientation(scratch).premul(b.intoBind);
                    if(rule.mirrorX) delta.set(delta.x,-delta.y,-delta.z,delta.w);
                    delta.premul(b.axes).mul(b.inverse).premul(b.toBind).normalize();
                    q=new BoneOverride.Rotation(delta.x,delta.y,delta.z,delta.w);
                }
                if(rule.translation) {
                    var move=new Vector3d(scratch[3],scratch[7],scratch[11]).sub(b.origin);
                    if(rule.mirrorX) move.x=-move.x;
                    move.rotate(b.axes).mul(rule.lengthRatio);
                    t=new BoneOverride.Translation(move.x,move.y,move.z);
                }
                edits.put(b.target,new BoneOverride(BoneOverride.Mode.REPLACE,t,q,null));
            }
            return Map.copyOf(edits);
        }
    }
    private static void check(int clip,double phase) {
        if(clip<0 || !(phase>=0 && phase<=1)) throw new IllegalArgumentException("Invalid source clip or phase");
    }
    private static Quaterniond orientation(double[] m) {
        for(double v:m) if(!Double.isFinite(v)) throw new IllegalArgumentException("Invalid joint matrix");
        var axes=new Matrix3d(m[0],m[4],m[8],m[1],m[5],m[9],m[2],m[6],m[10]);
        if(!(axes.determinant()>0)) throw new IllegalArgumentException("Expected a non-singular right-handed basis");
        return new Quaterniond().setFromUnnormalized(axes).normalize();
    }
}

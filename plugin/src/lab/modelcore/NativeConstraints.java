package lab.modelcore;

import java.util.*;
import lab.modelcore.api.BoneConstraints;
import lab.modelcore.api.BoneConstraints.*;
import lab.modelcore.compiler.NativeControls;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/** Immutable local recipe compiled against one Native skeleton. Scratch belongs to NativeBonePose. */
final class NativeConstraints {
    private record Op(int target,int source,Quaterniond aim,Limit limit) {}
    private final Op[] operations;
    final BoneConstraints recipe;
    final BitSet targets=new BitSet();

    NativeConstraints(NativeControls rig,BoneConstraints recipe) {
        this.recipe=recipe;
        var writers=new BitSet();
        var limits=new HashMap<Integer,Limit>();
        var aims=new HashMap<Integer,Quaterniond>();
        var copies=new HashMap<Integer,Integer>();
        for(var rule:recipe.rules()) {
            int i=target(rig,rule.target());
            if(rule instanceof Limit limit) {
                if(limits.put(i,limit)!=null) duplicate(rule.target());
                continue;
            }
            write(writers,i,rule.target());
            if(rule instanceof Copy c) {
                int src=rig.resolve(c.source());
                if(src>=rig.bones()) throw new IllegalArgumentException("Copy expects a bone: "+c.source());
                copies.put(i,src);
            } else if(rule instanceof LookAt a) {
                double horizontal=Math.hypot(a.x(),a.z());
                if(horizontal>1e-9 || Math.abs(a.y())>1e-9)
                    aims.put(i,new Quaterniond().rotationY(Math.atan2(a.x(),a.z()))
                        .rotateX(-Math.atan2(a.y(),horizontal)));
            } else if(rule instanceof TwoBone ik) {
                int child=target(rig,ik.child());
                if(rig.nodes().get(child).parent()!=i)
                    throw new IllegalArgumentException("IK expects a direct child: "+ik.child());
                write(writers,child,ik.child());
                // Nearest reachable target on this ray. For zero distance choose +X.
                double a=ik.upper(),b=ik.lower(),d=Math.clamp(Math.hypot(ik.x(),ik.y()),Math.abs(a-b),a+b);
                double theta=Math.acos(Math.clamp((d*d-a*a-b*b)/(2*a*b),-1,1))*(ik.elbowNegative()?-1:1);
                double shoulder=d<1e-9?0:Math.atan2(ik.y(),ik.x())-Math.atan2(b*Math.sin(theta),a+b*Math.cos(theta));
                aims.put(i,new Quaterniond().rotationZ(shoulder));
                aims.put(child,new Quaterniond().rotationZ(theta));
            }
        }
        var ordered=new ArrayList<Op>();
        var pending=(BitSet)targets.clone();
        while(!pending.isEmpty()) {
            int before=pending.cardinality();
            for(int i=pending.nextSetBit(0);i>=0;i=pending.nextSetBit(i+1)) {
                int src=copies.getOrDefault(i,-1);
                if(src>=0 && pending.get(src)) continue;
                ordered.add(new Op(i,src,aims.get(i),limits.get(i)));
                pending.clear(i);
            }
            if(before==pending.cardinality())
                throw new IllegalArgumentException("Constraint cycle: "+pending.stream().mapToObj(i->rig.nodes().get(i).key()).toList());
        }
        operations=ordered.toArray(Op[]::new);
    }

    private int target(NativeControls rig,String key) {
        int n=rig.resolve(key);
        if(n>=rig.bones() || !rig.nodes().get(n).writable()) throw new IllegalArgumentException("Read-only node "+key);
        targets.set(n);
        return n;
    }
    private static void duplicate(String key) { throw new IllegalArgumentException("Conflicting constraints on "+key); }
    private static void write(BitSet written,int n,String key) {
        if(written.get(n)) duplicate(key);
        written.set(n);
    }
    private static double limit(double radians,double min,double max) {
        double value=Math.toDegrees(radians);
        if(min<=max) return Math.toRadians(Math.clamp(value,min,max));
        if(value>=min || value<=max) return radians;
        return Math.toRadians(Math.abs(Math.IEEEremainder(value-min,360))<=
            Math.abs(Math.IEEEremainder(value-max,360))?min:max);
    }
    void apply(Quaterniond[] rotations,Vector3d angles) {
        for(var op:operations) {
            var rotation=rotations[op.target];
            if(op.source>=0) rotation.set(rotations[op.source]);
            else if(op.aim!=null) rotation.set(op.aim);
            if(op.limit!=null) {
                var min=op.limit.minimum();
                var max=op.limit.maximum();
                rotation.getEulerAnglesZYX(angles);
                rotation.rotationZYX(limit(angles.z,min.z(),max.z()),limit(angles.y,min.y(),max.y()),
                    limit(angles.x,min.x(),max.x()));
            }
        }
    }
}

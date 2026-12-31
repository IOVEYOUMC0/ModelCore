package lab.modelcore.api;

import java.util.*;

/**
 * Optional local Native pose constraints. Compile on the owning thread by calling
 * NativeDisplay.constraints or passing a ViewerAppearance layer. Rules are immutable.
 * One writer per joint plus one angle limit. Copy reads a constrained local rotation.
 */
public record BoneConstraints(List<Rule> rules) {
    public static final BoneConstraints NONE=new BoneConstraints(List.of());
    public BoneConstraints {
        rules=List.copyOf(rules);
        if(rules.size()>256) throw new IllegalArgumentException("At most 256 constraints");
    }
    public static BoneConstraints of(Rule... rules) { return new BoneConstraints(List.of(rules)); }
    public sealed interface Rule permits LookAt,Copy,Limit,TwoBone {
        String target();
    }
    /** Aim local +Z along a vector in the parent frame. A coincident target holds the animated rotation. */
    public record LookAt(String target,double x,double y,double z) implements Rule {
        public LookAt {
            named(target);
            if(!finite(x,y,z)) throw new IllegalArgumentException("Invalid look direction");
        }
    }
    public record Copy(String target,String source) implements Rule {
        public Copy { named(target); named(source); }
    }
    /** ZYX Euler angles in degrees. Min > max denotes an interval crossing the +/-180 seam. */
    public record Limit(String target,BoneSpring.Axes minimum,BoneSpring.Axes maximum) implements Rule {
        public Limit { named(target); range(minimum); range(maximum); }
        private static void range(BoneSpring.Axes a) {
            if(!(Math.abs(a.x())<=180 && Math.abs(a.y())<=180 && Math.abs(a.z())<=180))
                throw new IllegalArgumentException("Invalid angle limit");
        }
    }
    /** Experimental planar IK. The child must be a direct child. Both links extend
     * along local +X. The endpoint is relative to the shoulder in the parent's XY plane. */
    public record TwoBone(String target,String child,double upper,double lower,double x,double y,
                          boolean elbowNegative) implements Rule {
        public TwoBone {
            named(target); named(child);
            if(!(upper>1e-8 && upper<=1e6 && lower>1e-8 && lower<=1e6 && finite(x,y,0)))
                throw new IllegalArgumentException("Invalid IK dimensions or endpoint");
        }
    }
    private static void named(String id) {
        if(id==null || id.isBlank()) throw new IllegalArgumentException("Missing joint name");
    }
    private static boolean finite(double x,double y,double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }

    /** Caller-owned, critically damped visual suspension in author pixels. Feed a bounded
     * owner-thread ground sample per wheel. Reset on teleports. Never drives collision. */
    public static final class Suspension {
        private final double travel,omega;
        private double displacement,velocity;
        public Suspension(double travelPixels,double frequencyHz) {
            if(!(travelPixels>0 && travelPixels<=256 && frequencyHz>=.05 && frequencyHz<=15))
                throw new IllegalArgumentException("Invalid travel or frequency");
            travel=travelPixels;
            omega=2*Math.PI*frequencyHz;
        }
        public void reset() { displacement=velocity=0; }
        public double sample(double groundOffsetPixels,double elapsedSeconds,boolean teleported) {
            if(!(Double.isFinite(groundOffsetPixels) && elapsedSeconds>=0 && Double.isFinite(elapsedSeconds)))
                throw new IllegalArgumentException("Invalid suspension input");
            double target=Math.clamp(groundOffsetPixels,-travel,travel);
            if(teleported || elapsedSeconds>.25) {
                reset();
                displacement=target;
            } else {
                double delta=displacement-target;
                double term=velocity+omega*delta;
                double decay=Math.exp(-omega*elapsedSeconds);
                velocity=(velocity-omega*term*elapsedSeconds)*decay;
                displacement=Math.clamp(target+(delta+term*elapsedSeconds)*decay,-travel,travel);
            }
            return displacement;
        }
    }
}

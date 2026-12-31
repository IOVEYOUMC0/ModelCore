package lab.modelcore.api;

import java.util.Objects;

/** Owner-thread, display-owned local rotation offset. Local degrees use Z * Y * X
 * after authored, mixed and manual rotation. Each simulation tick is 1/20 second.
 * Clock pause freezes physics. Reverse and speed changes never reverse the integrator.
 * Closing a replaced handle has no effect. */
public interface BoneSpring extends AutoCloseable {
    record Axes(double x,double y,double z) {
        public Axes {
            if(!(Math.abs(x)<=3600 && Math.abs(y)<=3600 && Math.abs(z)<=3600))
                throw new IllegalArgumentException("Expected finite local axes within +/-3600");
        }
        public static Axes all(double amount) { return new Axes(amount,amount,amount); }
    }
    /** Limits contain zero and lie within +/-180 degrees. Frequency is Hz,
     * damping is a ratio, threshold is degrees and degrees/second. */
    record Settings(Axes influence,Axes minimum,Axes maximum,double frequency,double damping,
                    double weight,double threshold) {
        public Settings {
            Objects.requireNonNull(influence);
            if(!(frequency>=.05 && frequency<=15 && damping>=.05 && damping<=4 && weight>=0 && weight<=1
                    && threshold>=1e-6 && threshold<=1)) throw new IllegalArgumentException("Invalid spring settings");
            check(minimum.x,maximum.x);
            check(minimum.y,maximum.y);
            check(minimum.z,maximum.z);
        }
        private static void check(double min,double max) {
            if(!(min>=-180 && min<=0 && max>=0 && max<=180)) throw new IllegalArgumentException("Invalid spring limits");
        }
        public static Settings defaults() {
            return new Settings(Axes.all(1),Axes.all(-30),Axes.all(30),3,.75,1,.01);
        }
    }
    record State(Settings settings,Axes drive,Axes degrees,boolean enabled,boolean asleep,long steps) {}
    boolean active();
    State state();
    /** Target in the bone's own axes, multiplied by influence and clamped per axis. */
    void drive(Axes degrees);
    void configure(Settings settings);
    void enabled(boolean enabled);
    /** Clear offset and velocity, keeping the current input. */
    void reset();
    @Override void close();
}

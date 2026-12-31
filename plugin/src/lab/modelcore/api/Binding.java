package lab.modelcore.api;

import java.util.Objects;

/** Immutable mapping from a synchronization position to one animation clip.
 * Ratios may be negative or fractional. The unwrapped value is multiplied,
 * shifted by {@code offsetCycles}, then passed through the selected boundary. */
public record Binding(String clip, Mapping mapping, Boundary boundary, double ratio,
                      double offsetCycles, double secondsPerCycle, Join join) {
    public enum Mapping { CYCLE, TIME, PROGRESS }
    public enum Boundary {
        LOOP, CLAMP, PING_PONG;
        /** Fold target-local cycles only after applying the signed ratio and offset. */
        public double phase(double x) {
            if(!Double.isFinite(x)) throw new IllegalArgumentException("Non-finite synchronized phase");
            return switch(this) {
                case LOOP -> x-Math.floor(x);
                case CLAMP -> Math.clamp(x,0,1);
                case PING_PONG -> 1-Math.abs(1-(x-2*Math.floor(x/2)));
            };
        }
    }
    public enum Join { ALIGN, KEEP_POSE }
    public Binding {
        if (clip == null || clip.isBlank() || clip.length() > 256) throw new IllegalArgumentException("clip");
        Objects.requireNonNull(mapping); Objects.requireNonNull(boundary); Objects.requireNonNull(join);
        if (!Double.isFinite(ratio) || !Double.isFinite(offsetCycles) || !Double.isFinite(secondsPerCycle) ||
            secondsPerCycle < 0) throw new IllegalArgumentException("Invalid animation binding");
        if (mapping == Mapping.TIME && !(secondsPerCycle > 0)) throw new IllegalArgumentException("secondsPerCycle");
    }
    public static Binding loop(String clip) { return new Binding(clip,Mapping.CYCLE,Boundary.LOOP,1,0,1,Join.ALIGN); }
    public static Binding time(String clip, double secondsPerCycle) {
        return new Binding(clip,Mapping.TIME,Boundary.LOOP,1,0,secondsPerCycle,Join.ALIGN);
    }
    public static Binding progress(String clip) { return new Binding(clip,Mapping.PROGRESS,Boundary.CLAMP,1,0,1,Join.ALIGN); }
    public Binding ratio(double value) { return new Binding(clip,mapping,boundary,value,offsetCycles,secondsPerCycle,join); }
    public Binding offsetCycles(double value) { return new Binding(clip,mapping,boundary,ratio,value,secondsPerCycle,join); }
    public Binding boundary(Boundary value) { return new Binding(clip,mapping,value,ratio,offsetCycles,secondsPerCycle,join); }
    public Binding secondsPerCycle(double value) { return new Binding(clip,mapping,boundary,ratio,offsetCycles,value,join); }
    public Binding join(Join value) { return new Binding(clip,mapping,boundary,ratio,offsetCycles,secondsPerCycle,value); }
    public Binding keepPose() { return join(Join.KEEP_POSE); }
    /** Target cycles per source cycle. Both clip and time mapping durations are in seconds. */
    public double slope(double clipSeconds) {
        if(!(clipSeconds>0 && Double.isFinite(clipSeconds)))
            throw new IllegalArgumentException("Expected a positive clip duration");
        double value=mapping==Mapping.TIME?ratio*secondsPerCycle/clipSeconds:ratio;
        if(!Double.isFinite(value)) throw new IllegalArgumentException("Synchronization ratio overflow");
        return value;
    }
    /** Stateless absolute mapping for a preview or offline sampler. For an already
     * anchored KEEP_POSE member, read SyncBinding.phase() or use its checkpoint mapping. */
    public double phaseAt(double position,double clipSeconds) {
        return boundary.phase(position*slope(clipSeconds)+offsetCycles);
    }
}

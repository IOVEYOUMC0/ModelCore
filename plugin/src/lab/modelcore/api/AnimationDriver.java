package lab.modelcore.api;

import java.util.Map;
import java.util.OptionalDouble;

/**
 * A logical animation source expressed in cycles. Implementations are stateful
 * and owned by one synchronization group. Callers must use the owning server
 * scheduler for mutating methods. Twenty logical ticks represent one second.
 */
public interface AnimationDriver extends AutoCloseable {
    /** Optional controls. DISTANCE means the one-argument overload with a saved
     * scale. Built-ins also accept a signed delta, a silent seek, a continuous
     * position, an explicit distance scale and a 0..1 scrub. */
    enum Control { RATE, DISTANCE, INPUT_DATA, REPLACE_SOURCE }

    /** Capability discovery does not evaluate the source or change its time. */
    default boolean supports(Control control) { return false; }
    /** Immutable result published for a logical tick or control change. Delta is
     * the signed change in cycles. A discontinuity, including a seek, has delta zero. */
    record Snapshot(long sequence, long controlVersion, long tick, double position,
                    double delta, boolean continuous, boolean paused, boolean finished,
                    boolean predictable, double cyclesPerSecond, String failure) {
        public Snapshot {
            if (sequence < 0 || controlVersion < 0 || !Double.isFinite(position) ||
                !Double.isFinite(delta) || !Double.isFinite(cyclesPerSecond) || failure == null)
                throw new IllegalArgumentException("Invalid animation driver snapshot");
            }
        public boolean failed() { return !failure.isEmpty(); }
    }

    /** Input visible to a custom source. The previous snapshot is immutable. */
    record Input(long tick, double deltaSeconds, Snapshot previous, Map<String, Double> data) {
        public Input {
            if (tick < 0 || !(deltaSeconds >= 0) || !Double.isFinite(deltaSeconds) || previous == null)
                throw new IllegalArgumentException("Invalid animation driver input");
            data = Map.copyOf(data == null ? Map.of() : data);
        }
    }

    @FunctionalInterface
    interface Source {
        /** Return an unwrapped cycle position. Do not perform I/O or block. */
        double sample(Input input) throws Exception;
    }

    Snapshot snapshot();

    /** Advance exactly once for the supplied logical tick. Repeated ticks are idempotent. */
    Snapshot advance(long tick);

    /** Predict without invoking a custom source. Unknown sources return the current snapshot. */
    default Snapshot predict(long tick) { return snapshot(); }

    default OptionalDouble cyclesPerSecond() {
        var value = snapshot();
        return value.predictable() ? OptionalDouble.of(value.cyclesPerSecond()) : OptionalDouble.empty();
    }

    void setRate(double cyclesPerSecond);
    void pause();
    void resume();
    void seekCycles(double position);
    /** A continuous, absolute input. Paused samples update the input anchor only. */
    void setPosition(double position);
    void advanceBy(double cycles);
    void setProgress(double progress);
    void setDistance(double distance, double unitsPerCycle);
    /** Use the units supplied to Drivers.distance(...). */
    default void setDistance(double distance) { throw new UnsupportedOperationException("No distance scale"); }
    /** Replace a custom source's immutable input map. Values must be finite and keys
     * non-blank. Built-in non-custom sources reject this operation with
     * UnsupportedOperationException. Check supports(Control.INPUT_DATA) first. */
    void setData(Map<String, Double> data);
    /** Custom drivers only. The next sample adopts the new absolute input
     * without replaying markers from the previous source. */
    void replace(Source source);
    /** KEEP_POSE uses the first new input as an anchor. ALIGN adopts it.
     * Sampling waits for the next logical tick. This also clears a source fault. */
    default void replace(Source source,Rebind mode) {
        java.util.Objects.requireNonNull(mode);
        double previous=snapshot().position();
        replace(source);
        if(mode==Rebind.KEEP_POSE) seekCycles(previous);
    }
    /** Resume from a fault. A custom source adopts its first good sample silently. */
    void recover();

    default boolean closed() { return false; }
    @Override default void close() { pause(); }
}

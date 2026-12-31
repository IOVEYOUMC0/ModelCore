package lab.modelcore.api;

import java.util.List;
import java.util.Map;

/** A group-local logical clock shared by independently owned model displays.
 * The clock uses 20 logical ticks per second. Bindings are evaluated from one
 * immutable driver snapshot per tick. Direct driver mutations are reflected by
 * the next {@link #snapshot()} call or the next runtime tick. All group operations
 * run on the Paper primary thread. Use the group setters to preserve every
 * interval. Repeated direct driver writes between reads can coalesce. Controls
 * submitted from the source or onMarkers apply in submission order at the
 * next step. Deferred failures appear in the group's diagnostics. */
public interface SyncGroup extends AutoCloseable {
    record Member(SyncBinding binding, double localCycles, double phase, String clip, String backend,
                  boolean exact, String diagnostic) {}
    record Snapshot(String id, long sequence, AnimationDriver.Snapshot driver,
                    List<Member> members, int evaluations, int faults, String diagnostic) {
        public Snapshot { members = List.copyOf(members); }
    }
    /** Detached state without display handles, callback functions or world references. */
    record SavedMember(String model,Binding mapping,double localCycles,double phase) {}
    record Checkpoint(String id,AnimationDriver.Snapshot driver,List<SavedMember> members) {
        public Checkpoint { members=List.copyOf(members); }
    }
    /** Capture effective offsets in binding order, including KEEP_POSE adjustments.
     * Recreate displays and a source at driver.position() before binding these mappings. */
    default Checkpoint checkpoint() { throw new UnsupportedOperationException("No synchronization checkpoint"); }
    String id();
    AnimationDriver driver();
    /** Bind an existing Native display. The display remains owned by the caller. */
    SyncBinding bind(ModelDisplay display, Binding binding);
    /**
     * Validate and bind a batch atomically. The list is copied before any
     * display is configured. If validation or binding fails, no new binding is
     * retained by the group. Displays remain owned by the caller.
     */
    List<SyncBinding> bindAll(List<BindingRequest> requests);
    List<SyncBinding> bindings();
    /** Read the latest immutable group and member state without advancing time. */
    Snapshot snapshot();
    /** Re-anchor a time driver at its published position. Zero and negative rates are valid. */
    void setRate(double cyclesPerSecond);
    void pause();
    void resume();
    /** Silent, signed absolute position. Progress drivers require 0..1. */
    void seekCycles(double position);
    /** Continuous absolute position. Use seekCycles for a silent discontinuity. */
    void setPosition(double position);
    /** Continuous, finite delta. Paused drivers ignore it. */
    default void advanceBy(double cycles) { driver().advanceBy(cycles); }
    /** Silent input in [0,1]. Use Binding.progress to hold the last frame. */
    default void setProgress(double progress) { driver().setProgress(progress); }
    /** Continuous, signed cumulative distance in the units of Drivers.distance. */
    default void setDistance(double distance) { driver().setDistance(distance); }
    void setData(Map<String, Double> values);
    boolean active();
    @Override void close();
}

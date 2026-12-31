package lab.modelcore.api;

/** A member of an {@link SyncGroup}. All writes require the owning server scheduler. */
public interface SyncBinding extends AutoCloseable {
    ModelDisplay display();
    Binding binding();
    double localCycles();
    double phase();
    long sequence();
    boolean active();
    /** Change the multiplier. KEEP_POSE preserves the current local phase. */
    void setRatio(double ratio, Rebind mode);
    default void setRatio(double ratio) { setRatio(ratio, Rebind.KEEP_POSE); }
    /** Change the target-local cycle offset. */
    void setOffsetCycles(double offset, Rebind mode);
    /** One marker hit in travel order. localCycles is the unwrapped mapped position.
     * Reverse refers to the clip direction, including ping-pong reflections. */
    record Crossing(long sequence,double localCycles,boolean reverse,AnimationTimeline.Marker marker) {}
    /** Use clip-local seconds, for example BoneSampler.events(clip). Silent seeks,
     * joining and rendering never replay history. Delivery follows the logical tick.
     * The subscription expires with the binding. */
    default AnimationController.Subscription onMarkers(java.util.List<AnimationTimeline.Marker> markers,
            java.util.function.Consumer<Crossing> listener) {
        throw new UnsupportedOperationException("Synchronized markers unavailable");
    }
    /** Number of marker intervals truncated at the safety budget. */
    default long truncated() { return 0; }
    /** Transfer to another group belonging to this plugin. The previous handle and
     * its subscriptions expire only on success. KEEP_POSE uses the current phase. */
    default SyncBinding moveTo(SyncGroup group,Binding next) {
        throw new UnsupportedOperationException("Atomic transfer unavailable");
    }
    /** Park at the exact current phase. Call display().play(...) to start a new action. */
    @Override void close();
}

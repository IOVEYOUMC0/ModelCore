package lab.modelcore.api;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Instance-local controller for an opted-in Native model. Call on the owning scheduler.
 * Time is in game seconds. Callback mutations take effect at the next logical boundary.
 * Snapshots contain no live entities. Events are data, never server commands.
 */
public interface AnimationController {
    enum Loop { LOOP, ONCE, HOLD }
    enum Blend { OVERRIDE, ADDITIVE, WEIGHTED }
    enum Channel { POSITION, ROTATION, SCALE }
    /** One inclusion rule. Empty node means the complete skeleton. Rules are unioned
     * and then intersected with the track's named mask and authored channels. */
    record Channels(String node,boolean subtree,java.util.Set<Channel> include) {
        public Channels {
            Objects.requireNonNull(node);
            include=java.util.Set.copyOf(include);
            if(include.isEmpty()) throw new IllegalArgumentException("Empty channel selection");
        }
        public static Channels rotation(String node,boolean subtree) {
            return new Channels(node,subtree,java.util.Set.of(Channel.ROTATION));
        }
    }
    enum Replay { RESTART, CONTINUE, IGNORE }
    enum End { COMPLETED, STOPPED, REPLACED, INTERRUPTED, EXITED, DESTROYED }

    /** Empty mask means every bone. Equal-priority weighted tracks form a single group. */
    record Track(String key,String clip,Loop loop,Blend blend,int priority,String mask,double weight,
                 double speed,double fade,boolean events) {
        public Track {
            Objects.requireNonNull(loop);
            Objects.requireNonNull(blend);
            Objects.requireNonNull(mask);
            if(key==null || !key.matches("[a-zA-Z0-9_./:-]{1,128}") || clip==null || clip.isBlank() ||
               clip.length()>256 || priority<-32768 || priority>32767 || !(weight>=0 && weight<=1) ||
               !(speed>=0.001 && speed<=16) || !(fade>=0 && fade<=60))
                throw new IllegalArgumentException("Invalid animation track");
        }
        public static Track loop(String key,String clip) {
            return new Track(key,clip,Loop.LOOP,Blend.OVERRIDE,0,"",1,1,0,true);
        }
    }
    record Playback(String key,long generation,String clip,double elapsed,long cycle,double phase,
                    double weight,double speed,boolean paused,boolean finished,boolean fading) {}
    record Snapshot(UUID instance,long generation,double life,double seconds,boolean paused,
                    Map<String,String> states,List<Playback> tracks,Map<String,Double> variables,
                    long events,long evaluations,long expressions,long dirtyBones,long faults,String diagnostic) {
        public Snapshot {
            states=Map.copyOf(states);
            tracks=List.copyOf(tracks);
            variables=Map.copyOf(variables);
        }
    }
    /** locator is null for events with no locator. sequence identifies the authored event within its clip. */
    record Event(UUID instance,long controller,long playback,String key,String clip,long cycle,int sequence,
                 double seconds,String kind,String id,String source,String payload,UUID world,BonePose locator) {}
    record Termination(String key,String clip,long playback,End reason) {}
    interface Subscription extends AutoCloseable {
        @Override void close();
    }
    interface Handle extends AutoCloseable {
        long generation();
        boolean active();
        Playback playback();
        void pause();
        void resume();
        void speed(double speed);
        void weight(double weight);
        /** Absolute elapsed seconds. No skipped markers are delivered. */
        void seek(double seconds);
        void stop(double fade);
        @Override default void close() { stop(0); }
    }
    Handle play(Track track,Replay replay);
    /** Owner thread. Replace the same key with a bounded transition from its current
     * local layer output. Empty selection preserves the original authored mask. */
    default Handle play(Track track,Replay replay,List<Channels> channels) {
        if(!channels.isEmpty()) throw new UnsupportedOperationException("Channel masks unavailable");
        return play(track,replay);
    }
    default Handle play(Track track) { return play(track,Replay.RESTART); }
    void pause();
    void resume();
    void speed(double factor);
    void stop(String key,double fade);
    void stopAll(double fade);
    /** Stop the automatic layer until release or reset. */
    void clearLayer(String layer,double fade);
    void force(String layer,String state,double fade);
    void release(String layer);
    void reset();
    void trigger(String trigger);
    void variables(Map<String,Double> values);
    void resetVariables();
    Map<String,Double> persistentVariables();
    Snapshot snapshot();
    /** Empty filter strings match all values. Subscriptions expire with the owning display. */
    Subscription subscribe(String kind,String id,Consumer<Event> listener);
    default Subscription marker(String id,Consumer<Event> listener) { return subscribe("marker",id,listener); }
    Subscription onEnd(Consumer<Termination> listener);
}

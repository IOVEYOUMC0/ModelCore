package lab.modelcore.api;

import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/** Common controls for single items and grouped displays. Use on the server thread. */
public interface ModelDisplay extends AutoCloseable {
    /** CATALOG keeps the configured backend. NATIVE requires verified vanilla world geometry. */
    enum Renderer { CATALOG, NATIVE, RAY, MESH }

    /** Packet admission at this display's origin. Zero disables the corresponding test. */
    record Delivery(String profile,Source source,double distance,double vertical,double hysteresis) {
        public enum Source { GLOBAL, MODEL, INSTANCE }
    }
    /** Select a named server profile. An empty string restores the model or global policy.
     * Applied at the next interest calculation. This never widens a private audience. */
    default void renderProfile(String name) { throw new UnsupportedOperationException("Packet display required"); }
    default Delivery delivery() { throw new UnsupportedOperationException("Packet display required"); }

    /** Owner thread only. Requires a Native runtime_animation resource. */
    default AnimationController controller() {
        throw new UnsupportedOperationException("Runtime animation unavailable on this model or backend");
    }
    String modelId();
    boolean virtual();
    List<UUID> entityIds();
    boolean isAlive();
    double progress();
    /** Current playback choice, including a paused phase. */
    default DisplayAnimation animation() { throw new UnsupportedOperationException(); }
    /** True after ONCE or HOLD completes, or when paused at phase 1. */
    default boolean finished() { throw new UnsupportedOperationException(); }
    /** Fill a reusable frame with this display's logical world pose in blocks, even without viewers.
     * Uses the current clip, clock and parent transform. Excludes client interpolation and renderer
     * approximation. The frame must match the physical model and its deployed source fingerprint. */
    default void sampleBones(BoneSampler.Frame frame) { throw new UnsupportedOperationException(); }
    void play(DisplayAnimation animation);
    /** Uses the action name in the current catalog. Unknown or ambiguous names fail before changing playback. */
    default void playAnimation(String name) { throw new UnsupportedOperationException(); }
    /** Server thread. Last packet selection for this connection. Level -1 means no active
     * PARTS/item stream. Bukkit entities always share level 0. */
    record Geometry(int level,int levels,int faces,long switches,int forcedLevel,Reason reason) {
        public enum Reason { DISTANCE, FORCED, BUKKIT_SHARED, NO_LOD, NOT_TRACKED, OTHER_REPRESENTATION }
    }
    default Geometry geometry(Player viewer) { throw new UnsupportedOperationException("No geometry statistics"); }
    /** Server thread. Debug this instance at one level for all PARTS viewers, or -1 to resume distance selection. */
    default void geometryLevel(int level) { throw new UnsupportedOperationException("Geometry LOD unavailable"); }
    void pause();
    void resume();
    void scale(float scale);
    void visible(Player viewer, boolean show);
    boolean move(Location target, int interpolationTicks);
    void remove();
    @Override default void close() { remove(); }
}

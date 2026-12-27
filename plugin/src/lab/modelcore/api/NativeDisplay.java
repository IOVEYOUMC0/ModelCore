package lab.modelcore.api;

import java.util.List;
import java.util.UUID;
import org.bukkit.entity.Player;

/** A non-persistent group of vanilla items. All methods require the primary thread.
 * Unchanged resources survive catalog reloads. Changed resources retire the whole group. */
public interface NativeDisplay extends ModelDisplay {
    String modelId();
    /** Stable client entity UUIDs for each part. Virtual parts have no Bukkit Entity. */
    List<UUID> entityIds();
    /** True if ModelCore sends the group directly to viewers. */
    default boolean virtual() { return false; }
    /** PARTS is always the default. FRAMES and RAY require packet transport and compiled assets. */
    enum Representation { PARTS, FRAMES, RAY }
    /** Whether the current action can be shown this way. No shader-pack detection is attempted. */
    default boolean supports(Representation kind) { return kind == Representation.PARTS; }
    /** Explicit per-connection preference. The first viewer of an alternative reserves one extra
     * virtual part. An unsupported action temporarily uses PARTS until a compatible loop resumes.
     * Throws if unavailable or over quota, leaving the previous preference in place. */
    default void representation(Player viewer, Representation kind) {
        throw new UnsupportedOperationException("Per-viewer representations unavailable");
    }
    /** Effective representation, independent of visibility and resource-pack readiness. */
    default Representation representation(Player viewer) { return Representation.PARTS; }
    /** UUIDs for this viewer's current representation. The no-argument form always lists the rig. */
    default List<UUID> entityIds(Player viewer) { return entityIds(); }
    boolean isAlive();
    double progress();
    void play(DisplayAnimation animation);
    void pause();
    void resume();
    void scale(float scale);
    /** Same world, loaded chunk only. A partially failed teleport retires the group. */
    default boolean move(org.bukkit.Location at,int interpolationTicks) { throw new UnsupportedOperationException(); }
    /** Parent transform in display-local coordinates. Rotation is normalized and applied before translation. */
    default void transform(org.joml.Vector3fc translation,org.joml.Quaternionfc rotation,float scale,int ticks) {
        throw new UnsupportedOperationException();
    }
    /** Toggle vanilla interpolation of animation targets. */
    default void interpolate(boolean enabled) { throw new UnsupportedOperationException(); }
    enum Reason { REMOVED, RESOURCE_CHANGED, PART_LOST, OWNER_DISABLED, SHUTDOWN, FAILURE }
    /** Replaces the listener. Called once after cleanup. */
    default void onRetire(java.util.function.Consumer<Reason> listener) { throw new UnsupportedOperationException(); }
    void visible(Player viewer,boolean show);
    void remove();
    @Override default void close() { remove(); }
}

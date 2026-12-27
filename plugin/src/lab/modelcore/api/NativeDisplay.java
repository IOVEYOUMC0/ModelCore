package lab.modelcore.api;

import java.util.List;
import java.util.UUID;
import org.bukkit.entity.Player;

/** A non-persistent group of vanilla items. All methods require the primary thread.
 * Unchanged resources survive catalog reloads. Changed resources retire the whole group. */
public interface NativeDisplay extends AutoCloseable {
    String modelId();
    List<UUID> entityIds();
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

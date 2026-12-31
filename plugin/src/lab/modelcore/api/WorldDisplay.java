package lab.modelcore.api;

import java.util.UUID;

/**
 * A non-persistent world ItemDisplay tracked by ModelCore for an external plugin.
 *
 * <p>All operations except entityId() must run on the server's primary thread. The display is removed when its owner plugin
 * disables, ModelCore disables, the owner calls {@link ModelCoreService#clear(org.bukkit.plugin.Plugin)}, or its entity is
 * unloaded. An externally removed Bukkit entity also invalidates its handle.
 */
public interface WorldDisplay extends ModelDisplay {
    /** Stable client entity UUID. Only a physical display can be looked up through Bukkit. */
    UUID entityId();

    @Override default java.util.List<UUID> entityIds() { return java.util.List.of(entityId()); }
    @Override default double progress() { return playback().progress(); }
    @Override default DisplayAnimation animation() { return playback().state(); }
    @Override default boolean finished() { return playback().finished(); }

    /** True when ModelCore manages this display directly through packets. */
    default boolean virtual() { return false; }

    String modelId();

    boolean isAlive();

    /** The playback state most recently applied to this entity. */
    AnimationPlayback playback();

    /** Replaces the animation, starting moving playback at the entity world's current game time. */
    void play(DisplayAnimation animation);

    /** Changes only the uniform display scale. */
    void scale(float scale);

    /** Primary-thread controls. A cross-world teleport rebases the logical clock. */
    default boolean move(org.bukkit.Location location) { throw new UnsupportedOperationException(); }
    @Override default boolean move(org.bukkit.Location location, int interpolationTicks) {
        throw new UnsupportedOperationException();
    }
    default void transform(org.bukkit.util.Transformation value, int ticks) { throw new UnsupportedOperationException(); }
    default void brightness(org.bukkit.entity.Display.Brightness value) { throw new UnsupportedOperationException(); }
    default void visible(org.bukkit.entity.Player viewer, boolean show) { throw new UnsupportedOperationException(); }
    default void switchModel(String id, DisplayAnimation animation) { throw new UnsupportedOperationException(); }
    default void pause() { throw new UnsupportedOperationException(); }
    default void resume() { throw new UnsupportedOperationException(); }

    /** Removes this entity when it still belongs to the plugin that created it. */
    void remove();
}

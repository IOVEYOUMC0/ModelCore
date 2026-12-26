package lab.modelcore.api;

import java.util.List;
import java.util.UUID;
import org.bukkit.entity.Player;

/** A non-persistent group of vanilla items. All methods require the primary thread.
 * Removing a part, reloading the catalog or disabling the owner retires the entire group. */
public interface NativeDisplay extends AutoCloseable {
    String modelId();
    List<UUID> entityIds();
    boolean isAlive();
    double progress();
    void play(DisplayAnimation animation);
    void pause();
    void resume();
    void scale(float scale);
    void visible(Player viewer,boolean show);
    void remove();
    @Override default void close() { remove(); }
}

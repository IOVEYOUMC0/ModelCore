package lab.modelcore.api;

import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/** Common controls for single items and grouped displays. Use on the server thread. */
public interface ModelDisplay extends AutoCloseable {
    /** CATALOG keeps the configured backend. NATIVE requires verified vanilla world geometry. */
    enum Renderer { CATALOG, NATIVE, RAY, MESH }

    String modelId();
    boolean virtual();
    List<UUID> entityIds();
    boolean isAlive();
    double progress();
    void play(DisplayAnimation animation);
    /** Uses the action name in the current catalog. Unknown or ambiguous names fail before changing playback. */
    default void playAnimation(String name) { throw new UnsupportedOperationException(); }
    void pause();
    void resume();
    void scale(float scale);
    void visible(Player viewer, boolean show);
    boolean move(Location target, int interpolationTicks);
    void remove();
    @Override default void close() { remove(); }
}

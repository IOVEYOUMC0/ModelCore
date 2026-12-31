package lab.modelcore.api;

import org.bukkit.entity.Player;

/** Per-integration policy. Called on the viewer's thread with the canonical physical ID. */
@FunctionalInterface
public interface ModelAccessProvider {
    ModelAccessProvider ALLOW_ALL = (viewer, id) -> true;

    /** Keep this check synchronous and free of side effects. */
    boolean allowed(Player viewer, String id);
}

package lab.modelcore.api;

import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;

/** Input-driven part picking on the Paper primary thread. No additional entities or tick tasks. */
public interface PartInteractions {
    interface Binding extends AutoCloseable {
        boolean active();
        @Override void close();
    }

    /**
     * One registration per live display, up to 128 regions, reach in (0, 8] blocks.
     * The display must belong to the owner or be returned by hostedModels for this host.
     * The predicate checks current per-part access and should be side-effect free.
     * Receives only the nearest allowed hit. Call close before replacing the mapping.
     * Rebind after display replacement, removal, host unload or module retirement.
     */
    Binding bind(Plugin owner, Entity host, ModelDisplay display, List<PartRegion> regions, double reach,
                 BiPredicate<Player, String> access, Consumer<PartHit> listener);

    /**
     * Forward an authorized right click captured by another adapter. Uses the same
     * visibility, distance, occlusion and per-connection tick checks as Bukkit and
     * CraftEngine inputs. Never accepts a caller-supplied ray or claimed part ID.
     * Returns true when a hit was dispatched. Does not cancel the original event.
     */
    boolean rightClick(Player player, Entity host, EquipmentSlot hand);
}

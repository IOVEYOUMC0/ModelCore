package lab.modelcore.api;

import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.Vector;

/** A server-validated right click. Distance is measured in blocks from the eye.
 * The local point uses the selected region's units. Location and vector are snapshots.
 * The player and display remain live objects and require the Paper primary thread. */
public record PartHit(Player player, UUID host, ModelDisplay display, String partId, EquipmentSlot hand,
                      Location worldHit, Vector localHit, double distance) {
    public PartHit {
        worldHit = worldHit.clone();
        localHit = localHit.clone();
    }
    @Override public Location worldHit() { return worldHit.clone(); }
    @Override public Vector localHit() { return localHit.clone(); }
}

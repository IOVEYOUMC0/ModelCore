package lab.modelcore;

import lab.modelcore.api.PartInteractions;
import net.momirealms.craftengine.bukkit.api.event.FurnitureInteractEvent;
import net.momirealms.craftengine.core.entity.player.InteractionHand;
import org.bukkit.entity.Entity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.EquipmentSlot;

/** Only instantiated when the optional furniture bridge is installed. */
final class CraftPartClicks implements Listener {
    private final PartInteractions parts;

    CraftPartClicks(PartInteractions parts) { this.parts = parts; }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void clicked(FurnitureInteractEvent event) {
        if (!event.isAsynchronous() && event.furniture().metaDataEntity().platformEntity() instanceof Entity host)
            parts.rightClick(event.player(), host, event.hand() == InteractionHand.MAIN_HAND
                ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND);
    }
}

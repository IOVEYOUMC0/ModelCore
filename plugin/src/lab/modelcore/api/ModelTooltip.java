package lab.modelcore.api;

import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.JoinConfiguration;

/**
 * Immutable, viewer-free result. Recreate after a pack change. Append lore() as separate
 * lines to an item, pass component() to a Dialog button or attach hoverEvent() to chat.
 * A fallback occupies just the supplied component, without any custom fonts or blank lines.
 */
public record ModelTooltip(Status status, List<Component> lore, String resourceVersion) {
    public enum Status {
        READY, PACK_NOT_LOADED, UNKNOWN_MODEL, UNKNOWN_ANIMATION, AMBIGUOUS_ANIMATION,
        UNSUPPORTED_MODEL, UNSUPPORTED_PACK, UNSUPPORTED_CLIENT, UNAVAILABLE
    }

    public ModelTooltip {
        Objects.requireNonNull(status);
        lore = List.copyOf(lore);
        Objects.requireNonNull(resourceVersion);
    }

    public static ModelTooltip fallback(Status reason, Component fallback) {
        if (reason == Status.READY) throw new IllegalArgumentException("Expected fallback reason");
        return new ModelTooltip(reason, List.of(fallback), "");
    }

    public boolean rendered() { return status == Status.READY; }
    public Component component() { return Component.join(JoinConfiguration.newlines(), lore); }
    public HoverEvent<Component> hoverEvent() { return HoverEvent.showText(component()); }
}

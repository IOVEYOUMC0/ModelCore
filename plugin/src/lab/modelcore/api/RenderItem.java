package lab.modelcore.api;

import java.util.Objects;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.inventory.ItemStack;

/** A complete ModelCore carrier and its public wire value. */
public record RenderItem(ModelInfo model, DisplayAnimation animation, CarrierData carrier, ItemStack itemStack) {
    public RenderItem {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(animation, "animation");
        Objects.requireNonNull(carrier, "carrier");
        Objects.requireNonNull(itemStack, "itemStack");
        itemStack = itemStack.clone();
    }

    /** A chat component with a hover explanation and a copy action for carrier fields. */
    public Component component() {
        String details = "item_model: " + carrier.itemModel()
            + "\ncustom_model_data.colors[0]: " + carrier.rgb()
            + "\n动作: " + animation.animation();
        String copy = "item_model=" + carrier.itemModel()
            + "\ncustom_model_data.colors[0]=" + carrier.rgb();
        return Component.text("[" + model.name() + "]", NamedTextColor.AQUA)
            .hoverEvent(HoverEvent.showText(Component.text(details, NamedTextColor.GRAY)))
            .clickEvent(ClickEvent.copyToClipboard(copy));
    }

    /**
     * CraftEngine definition for the shared static item-model resource. CE's public custom model
     * data processor is integer-based and cannot encode ModelCore's animated colour carrier.
     */
    public String craftEngineDefinition() {
        String id = model.id().replaceAll("[^a-zA-Z0-9_.-]", "_").toLowerCase(java.util.Locale.ROOT);
        return "items:\n"
            + "  modelcore:" + id + ":\n"
            + "    material: paper\n"
            + "    item_model: " + carrier.itemModel() + "\n"
            + "    # 动画载体仍需由 ModelCore API 生成，CE 的整数 custom_model_data 不等价\n";
    }

    /** The vanilla material used by the generated carrier. */
    public Key carrierMaterial() {
        return Key.key(itemStack.getType().getKey().asString());
    }
}

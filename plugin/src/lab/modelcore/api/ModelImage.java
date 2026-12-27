package lab.modelcore.api;

import java.util.Objects;
import java.util.regex.Pattern;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.object.ObjectContents;

/**
 * A text-image view of a compiled model.
 *
 * <p>{@link #component()} is a ModelCore sprite object and can be sent directly through Adventure when the
 * ModelCore resource pack is loaded. {@link #placeholder()} is the CraftEngine image tag for the same texture.
 * CraftEngine still needs the definition returned by {@link #craftEngineDefinition()} before it can resolve that
 * tag. The placeholder is deliberately exposed as text rather than silently pretending that Paper parses it.
 */
public record ModelImage(ModelInfo model) {
    private static final Key ITEMS_ATLAS = Key.key("minecraft", "items");
    private static final Pattern CATALOG_ID = Pattern.compile("[a-zA-Z0-9_.-]+");
    private static final Pattern ITEM_KEY = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public ModelImage {
        Objects.requireNonNull(model, "model");
        // Manual catalogs can assign a mixed-case alias to a lower-case resource.
        // Only the physical key is interpolated into a CE tag, filename or YAML.
        if (!CATALOG_ID.matcher(model.id()).matches())
            throw new IllegalArgumentException("Invalid catalog alias");
        if (!ITEM_KEY.matcher(model.itemModel()).matches())
            throw new IllegalArgumentException("Invalid namespaced item model");
        for (String segment : model.itemModel().split("[:/]", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals(".."))
                throw new IllegalArgumentException("Invalid item model path");
        }
    }

    /** The sprite used by ModelCore's generated item resource. */
    public Key sprite() {
        Key item = Key.key(model.itemModel());
        return Key.key(item.namespace(), "item/" + item.value());
    }

    /** The CE image identifier, including the item path for an unambiguous mapping. */
    public Key imageId() {
        return sprite();
    }

    /** Resource path accepted by CraftEngine's image.file setting. */
    public String file() {
        return sprite().namespace() + ":" + sprite().value() + ".png";
    }

    private static final boolean SUPPORTED = hasSpriteApi();

    /** Only the Adventure component needs the object API. CE definitions and tags are plain strings. */
    public static boolean supported() { return SUPPORTED; }

    private static boolean hasSpriteApi() {
        try {
            Class<?> contents = Class.forName("net.kyori.adventure.text.object.ObjectContents", false, ModelImage.class.getClassLoader());
            contents.getMethod("sprite", Key.class, Key.class);
            Component.class.getMethod("object", contents);
            return true;
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return false;
        }
    }

    /** A ModelCore sprite object that can be placed directly in an Adventure component. */
    public Component component() {
        if (!SUPPORTED) throw new UnsupportedOperationException("This server lacks Adventure sprite components");
        return Sprite.component(sprite());
    }

    // Keep the optional ObjectContents symbols outside ModelImage's verification path.
    private static final class Sprite {
        static Component component(Key sprite) {
            return Component.object(ObjectContents.sprite(ITEMS_ATLAS, sprite))
                .shadowColor(ShadowColor.none())
                .decoration(TextDecoration.ITALIC, false)
                .decoration(TextDecoration.BOLD, false);
        }
    }

    /** CraftEngine's MiniMessage-style image tag. Paper itself does not parse this tag. */
    public String placeholder() {
        return "<image:" + imageId().asString() + ">";
    }

    /** Alias used by integrations that call all MiniMessage text a template. */
    public String miniMessage() {
        return placeholder();
    }

    /**
     * A CE configuration fragment. Height is intentionally omitted so CE can inspect the actual PNG dimensions.
     * The ModelCore resource pack must be available to the CE pack build that loads this fragment.
     */
    public String craftEngineDefinition() {
        return "images:\n"
            + "  " + imageId().asString() + ":\n"
            + "    file: " + file() + "\n"
            + "    font: modelcore:images\n";
    }
}

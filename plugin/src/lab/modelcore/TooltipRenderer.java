package lab.modelcore;

import java.util.ArrayList;
import java.util.Objects;
import lab.modelcore.api.*;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

import static lab.modelcore.api.ModelTooltip.Status.*;

/** Component generation uses an immutable catalog, never a world, display, player or menu. */
final class TooltipRenderer {
    private static final Key SPACE = Key.key("modelcore", "space");
    private static final Key BACKGROUND = Key.key("modelcore", "tooltip");
    private TooltipRenderer() {}

    static ModelTooltip render(ModelCoreServiceImpl.Snapshot snapshot, ModelPreviewOptions options,
                               PackState state, Component fallback) {
        Objects.requireNonNull(options);
        Objects.requireNonNull(fallback);
        if (snapshot == null) return ModelTooltip.fallback(UNAVAILABLE, fallback);
        if (state != PackState.LOADED) return ModelTooltip.fallback(PACK_NOT_LOADED, fallback);
        int index = snapshot.index(options.modelId());
        if (index < 0) return ModelTooltip.fallback(UNKNOWN_MODEL, fallback);
        var selected=snapshot.clip(snapshot.models().get(index),options.animation());
        if(selected.index()==ModelCoreServiceImpl.Snapshot.Clip.UNKNOWN)
            return ModelTooltip.fallback(UNKNOWN_ANIMATION,fallback);
        if(selected.index()==ModelCoreServiceImpl.Snapshot.Clip.AMBIGUOUS)
            return ModelTooltip.fallback(AMBIGUOUS_ANIMATION,fallback);
        var model=selected.model();
        var metadata = snapshot.build().details().get(model.id());
        if (metadata == null || !metadata.supportsGui() || !metadata.supportsRay())
            return ModelTooltip.fallback(UNSUPPORTED_MODEL, fallback);
        if (!metadata.supportsTooltip()) return ModelTooltip.fallback(UNSUPPORTED_PACK, fallback);
        if (!ModelImage.supported()) return ModelTooltip.fallback(UNSUPPORTED_CLIENT, fallback);
        return layout(snapshot.sprites().sprite(model), selected.index(), options, metadata.resourceVersion());
    }

    // Keep an integer-pixel model rectangle, including for odd widths and sub-line offsets.
    // A pair of opposing space advances carries its side and the sub-line Y displacement
    // in the fractional X of the sprite. All values are exactly representable in binary.
    record Layout(int side, int left, int top) {
        int anchor() { return top / 10 + Math.max(1, (side + 2) / 20); }
        int fraction() {
            int code = (side - 16) * 10 + top % 10;
            // Skip all multiples of 1/512, including ordinary half-pixel centering.
            return code + 1 + code / 3;
        }
    }

    static Layout fit(ModelPreviewOptions options) {
        int x = options.offsetX(), y = options.offsetY();
        int side = options.modelSize() == 0
            ? Math.min(options.width() - 2 * Math.abs(x), options.canvasHeight() - 2 * Math.abs(y))
            : options.modelSize();
        if (!options.borderless() && options.modelSize() == 0) side -= 2;
        return new Layout(side, (options.width() - side) / 2 + x, (options.canvasHeight() - side) / 2 + y);
    }

    // The same 22 bits as GuiTag with a separate prefix on a fractional Ray carrier.
    static int tag(ModelPreviewOptions options, int clip) {
        var speed = options.paused() ? DisplayAnimation.Speed.PAUSED : options.speed();
        var motion = ApiBridge.tag(new DisplayAnimation(clip, speed, DisplayAnimation.Playback.DEFAULT, 0), 0);
        var gui = new GuiTag(clip, 0, 0, GuiTag.FULL_SIZE, motion.speed(), options.autoRotate() && !options.paused())
            .turned(options.yaw() % 360).tilted(options.pitch()).scaled(options.scale());
        return 0x800000 | (gui.encode() & 0x3fffff);
    }

    private static Component clean(Component c) {
        return c.shadowColor(ShadowColor.none()).decoration(TextDecoration.ITALIC, false)
            .decoration(TextDecoration.BOLD, false).decoration(TextDecoration.UNDERLINED, false)
            .decoration(TextDecoration.STRIKETHROUGH, false).decoration(TextDecoration.OBFUSCATED, false);
    }

    static Component space(int pixels) {
        if (pixels == 0) return Component.empty();
        StringBuilder chars = new StringBuilder();
        for (int bits = Math.abs(pixels); bits != 0; bits &= bits - 1)
            chars.append((char) ((pixels < 0 ? 0xE210 : 0xE200) + Integer.numberOfTrailingZeros(bits)));
        return Component.text(chars.toString()).font(SPACE);
    }

    static Component fraction(int units) {
        StringBuilder chars = new StringBuilder();
        for (int bits = Math.abs(units); bits != 0; bits &= bits - 1)
            chars.append((char) ((units < 0 ? 0xE510 : 0xE500) + Integer.numberOfTrailingZeros(bits)));
        return Component.text(chars.toString()).font(BACKGROUND);
    }

    // Bitmap advances include one trailing pixel. Cancel it after every strip.
    private static Component band(int start, int width, int rgb) {
        var line = Component.text().font(BACKGROUND).color(TextColor.color(rgb));
        for (int bits = width; bits != 0; bits &= bits - 1) {
            line.append(Component.text(String.valueOf((char) (start + Integer.numberOfTrailingZeros(bits)))))
                .append(space(-1));
        }
        return line.build();
    }

    private static Component background(ModelPreviewOptions options) {
        int width = options.width(), row = (options.rows() - 1) * 8;
        if (options.borderless()) return band(0xE300 + row, width, options.background());
        // Atlas pages can be rendered in either order. Inside and edge masks must
        // never paint the same pixel, even when a pack reload changes that order.
        var vertical = band(0xE300 + row, 1, options.border());
        var line = Component.text().append(vertical);
        if (options.background() != ModelPreviewOptions.TRANSPARENT)
            line.append(band(0xE600 + row, width - 2, options.background())).append(space(2 - width));
        return line.append(band(0xE400 + row, width - 2, options.border())).append(vertical).build();
    }

    private static ModelTooltip layout(Component image, int slot, ModelPreviewOptions options, String version) {
        var layout = fit(options);
        int width = options.width();
        var lines = new ArrayList<Component>(options.rows());
        var spacer = clean(space(width));
        for (int row = 0; row < options.rows(); row++) {
            if (row == layout.anchor()) {
                var sprite = image.color(TextColor.color(tag(options, slot)));
                lines.add(clean(Component.empty().append(space(layout.left()))
                    .append(fraction(layout.fraction())).append(sprite).append(fraction(-layout.fraction()))
                    .append(space(width - layout.left() - 8))));
            } else if (row == 0 && (!options.borderless() || options.background() >= 0)) {
                lines.add(clean(background(options)));
            } else lines.add(spacer);
        }
        return new ModelTooltip(READY, lines, version);
    }
}

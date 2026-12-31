package lab.modelcore.api;

import java.util.List;
import java.util.Objects;
import net.kyori.adventure.key.Key;

/** Immutable image layers composed around the shared ModelCore tooltip preview. */
public record ModelTemplate(ModelPreviewOptions preview, List<ImageLayer> background, List<ImageLayer> foreground) {
    public record ImageLayer(Key font, int x, int y, int width, int height) {
        public ImageLayer {
            Objects.requireNonNull(font, "font");
            if (x < 0 || y < 0 || width < 1 || height < 1)
                throw new IllegalArgumentException("Template image bounds must be positive");
        }
        public int advance() { return width + 1; }
    }

    public ModelTemplate {
        Objects.requireNonNull(preview, "preview");
        background = List.copyOf(background);
        foreground = List.copyOf(foreground);
        if (background.size() + foreground.size() > 32)
            throw new IllegalArgumentException("A template can have at most 32 image layers");
        int height = preview.canvasHeight();
        for (var layer : background) checkBounds(layer, preview.width(), height);
        for (var layer : foreground) checkBounds(layer, preview.width(), height);
    }

    private static void checkBounds(ImageLayer layer, int width, int height) {
        if (layer.x() + (long) layer.width() > width || layer.y() + (long) layer.height() > height)
            throw new IllegalArgumentException("Template image exceeds the canvas");
    }
}

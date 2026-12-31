package lab.modelcore;

import java.util.ArrayList;
import java.util.List;
import lab.modelcore.api.ModelTemplate;
import lab.modelcore.api.ModelTooltip;
import lab.modelcore.api.ModelTemplate.ImageLayer;
import lab.modelcore.api.PackState;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.format.TextDecoration;

/** Composes configured artwork around the same model glyph and camera layout as the Java API. */
final class TemplateRenderer {
    private TemplateRenderer() {}

    static ModelTooltip render(ModelCoreServiceImpl.Snapshot snapshot, ModelTemplate template,
            PackState state, Component fallback) {
        var preview = template.preview();
        var model = TooltipRenderer.render(snapshot, preview, state, fallback);
        if (!model.rendered()) return model;
        var lines = new ArrayList<>(model.lore());
        Component first = lines.getFirst();
        for (var layer : template.background()) first = first.append(image(layer, preview.width()));
        lines.set(0, first);
        int lastIndex = lines.size() - 1;
        Component last = lines.get(lastIndex);
        for (var layer : template.foreground()) last = last.append(image(layer, preview.width()));
        lines.set(lastIndex, last);
        return new ModelTooltip(model.status(), List.copyOf(lines), model.resourceVersion());
    }

    private static Component image(ImageLayer layer, int canvasWidth) {
        return TooltipRenderer.space(layer.x() - canvasWidth)
            .append(Component.text("\ue000").font(layer.font())
                .decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, false))
            .append(TooltipRenderer.space(canvasWidth - layer.x() - layer.advance()));
    }
}

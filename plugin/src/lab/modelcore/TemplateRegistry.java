package lab.modelcore;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.ModelPreviewOptions;
import lab.modelcore.api.ModelTemplate;
import lab.modelcore.pack.TemplateConfig;
import lab.modelcore.pack.TemplatePackAssets;
import net.kyori.adventure.key.Key;
import org.bukkit.plugin.Plugin;

/** Validated, atomically replaced preview definitions. */
final class TemplateRegistry {
    record State(TemplateConfig config, Map<String, TemplatePackAssets.Image> images) {}
    private final Plugin plugin;
    private final LanguageMessages messages;
    private final AtomicReference<State> state = new AtomicReference<>();

    TemplateRegistry(Plugin plugin) { this(plugin, new LanguageMessages(plugin)); }

    TemplateRegistry(Plugin plugin, LanguageMessages messages) {
        this.plugin = plugin;
        this.messages = messages;
    }

    private volatile Object generation=new Object();

    void reload() throws IOException {
        var issued=generation;
        messages.reload();
        var next=plugin.getConfig().getBoolean("modules.templates",true)?prepare():null;
        synchronized(this) {
            if(issued!=generation) throw new IOException("Template reload superseded");
            install(next);
        }
    }

    State prepare() throws IOException {
        Path project = ModelCoreStorage.project(plugin);
        if (project == null || !java.nio.file.Files.isDirectory(project))
            throw new IOException(messages.get("template.project_missing"));
        var config = TemplateConfig.load(project.resolve("templates.yml"));
        var images = new HashMap<String, TemplatePackAssets.Image>();
        for (var image : TemplatePackAssets.inspect(project)) images.put(image.id(), image);
        for (String id : config.ids()) validate(config.resolve(id, Map.of()), images);
        return new State(config, Map.copyOf(images));
    }

    synchronized void install(State next) {
        generation=new Object();
        state.set(next);
    }

    private void validate(TemplateConfig.Definition definition,
            Map<String, TemplatePackAssets.Image> images) throws IOException {
        var model = definition.model();
        try {
            var builder = ModelPreviewOptions.builder(model.id()).animation(model.animation())
                .canvas(model.width(), model.height()).modelSize(model.size()).offset(model.x(), model.y())
                .scale(model.scale()).speed(speed(model.speed())).paused(model.paused())
                .autoRotate(model.autoRotate()).yaw(model.yaw()).pitch(model.pitch())
                .background(model.background()).borderless(model.borderless());
            if (!model.borderless()) builder.border(model.border());
            var preview = builder.build();
            var background = imageLayers(definition.id(), "background", definition.background(), images);
            var foreground = imageLayers(definition.id(), "foreground", definition.foreground(), images);
            new ModelTemplate(preview, background, foreground);
        } catch (IllegalArgumentException error) {
            throw new IOException(messages.get("template.invalid", Map.of(
                "id", definition.id(), "error", String.valueOf(error.getMessage()))), error);
        }
    }

    ModelTemplate resolve(String id, Map<String, String> variables) throws IOException {
        State current = state.get();
        if (current == null) throw new IOException(messages.get("template.not_loaded"));
        if (id == null || !current.config().ids().contains(id))
            throw new IOException(messages.get("template.unknown", id == null ? "" : id));
        var definition = current.config().resolve(id, variables);
        validate(definition, current.images());
        var model = definition.model();
        var builder = ModelPreviewOptions.builder(model.id()).animation(model.animation())
            .canvas(model.width(), model.height()).modelSize(model.size()).offset(model.x(), model.y())
            .scale(model.scale()).speed(speed(model.speed())).paused(model.paused())
            .autoRotate(model.autoRotate()).yaw(model.yaw()).pitch(model.pitch())
            .background(model.background()).borderless(model.borderless());
        if (!model.borderless()) builder.border(model.border());
        var preview = builder.build();
        return new ModelTemplate(preview,
            imageLayers(id, "background", definition.background(), current.images()),
            imageLayers(id, "foreground", definition.foreground(), current.images()));
    }

    private List<ModelTemplate.ImageLayer> imageLayers(String id, String zone,
            List<TemplateConfig.Layer> layers, Map<String, TemplatePackAssets.Image> images) throws IOException {
        var result = new ArrayList<ModelTemplate.ImageLayer>();
        for (int index = 0; index < layers.size(); index++) {
            var layer = layers.get(index);
            var image = images.get(layer.image());
            if (image == null) throw new IOException(messages.get("template.missing_image",
                Map.of("id", id, "image", layer.image())));
            int scale = (int) Math.round(layer.scale() * 100);
            String font = "modelcore:" + TemplatePackAssets.fontName(id, zone, index);
            result.add(new ModelTemplate.ImageLayer(Key.key(font), layer.x(), layer.y(),
                image.scaledWidth(scale), image.scaledHeight(scale)));
        }
        return List.copyOf(result);
    }

    TemplateConfig config() {
        var current=state.get();
        return current==null?null:current.config();
    }

    List<String> ids() { State current = state.get(); return current == null ? List.of() : current.config().ids(); }
    String message(String key, Object... arguments) { return messages.get(key, arguments); }
    String message(String key, Map<String,?> arguments) { return messages.get(key, arguments); }

    private DisplayAnimation.Speed speed(double factor) throws IOException {
        for (var value : DisplayAnimation.Speed.values()) if (value.factor() == factor) return value;
        throw new IOException(messages.get("template.unsupported_speed"));
    }
}

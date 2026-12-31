package lab.modelcore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import lab.modelcore.compiler.NativeControls;
import lab.modelcore.pack.PackBuilder;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for the plugin-side, atomically replaced template registry. */
final class TemplateRegistryTest {
    @TempDir Path root;
    private YamlConfiguration config;
    private Plugin plugin;

    @BeforeEach void setup() throws Exception {
        config = new YamlConfiguration();
        config.set("converter.project-root", root.toString());
        config.set("language.locale", "en");
        plugin = PacketDisplaysTest.proxy(Plugin.class, (proxy, method, args) -> switch (method.getName()) {
            case "getDataFolder" -> root.toFile();
            case "getConfig" -> config;
            case "getLogger" -> Logger.getAnonymousLogger();
            case "getName" -> "ModelCore";
            case "getResource" -> resource((String) args[0]);
            default -> throw new AssertionError("Unexpected Plugin call: " + method.getName());
        });
        Files.createDirectories(root.resolve("templates/images"));
        writeImage(root.resolve("templates/images/frame.png"), 16, 8);
    }

    @Test void statusResolvesNamedArgumentsThroughTheActualRegistry() throws Exception {
        var registry=new TemplateRegistry(plugin);
        registry.reload();
        assertEquals("Managed bindings 1, Native instances 2, charged parts 9, runtime controllers 2.",
            registry.message("admin.status",Map.of("bindings",1,"instances",2,"parts",9,"controllers",2)));
        config.set("language.locale","zh_cn");
        registry.reload();
        assertEquals("受管绑定 1，Native 实例 2，计费部件 9，运行时控制器 2。",
            registry.message("admin.status",Map.of("bindings",1,"instances",2,"parts",9,"controllers",2)));
    }

    @Test void publishedTemplatesMatchBuiltInPreviewsAndCompiledBlueprints() throws Exception {
        var expected = List.of("brass_skiff", "post_fox", "tide_coffer", "trail_rover");
        var clips = List.of(List.of("idle", "cruise", "bank"), List.of("idle", "walk", "sniff"),
            List.of("idle", "open", "close", "reveal"),
            List.of("idle", "drive", "wheel_left", "wheel_right", "door_left", "door_right"));
        var bones = List.of(Set.of("rudder", "prop_l", "prop_r"), Set.of("head", "tail"), Set.of("lid", "relic"),
            Set.of("rover_root", "body", "chassis", "door_l", "door_r", "steer_l", "steer_r", "steering_wheel",
                "wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr", "interior", "bonnet", "tail_door", "roof"));
        var locators = List.of(Set.of("cargo_hook", "bow_light", "mast_tip"), Set.of("muzzle_tip", "mail_hook"),
            Set.of("loot_anchor", "lid_handle"), Set.of("seat_driver", "seat_passenger", "seat_rear_left", "seat_rear_right"));

        // Build an isolated copy of the published files. Never scan private models in the checkout.
        Files.copy(Path.of("pack/gallery.json"), Files.createDirectory(root.resolve("pack")).resolve("gallery.json"));
        var folder = Path.of("blueprints/wayfarers");
        Files.createDirectories(root.resolve(folder));
        for (String id : expected) for (String extension : List.of(".bbmodel", ".ui.json")) {
            var source = folder.resolve(id + extension);
            Files.copy(source, root.resolve(source));
        }
        var docs = Path.of("docs/examples");
        Files.copy(docs.resolve("templates.yml"), root.resolve("templates.yml"));
        Files.createDirectories(root.resolve("templates/images/badge"));
        for (String image : List.of("images/frame.png", "images/badge/star.png"))
            Files.copy(docs.resolve(image), root.resolve("templates").resolve(image),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);

        var output = root.resolve("pack-output");
        PackBuilder.build(root, output, PackBuilder.Options.defaults(), null);
        var build = ArtifactStore.validate(output);
        var previews = build.catalog().previews(build.details());
        var defaults = Catalog.defaults();
        assertEquals(expected, defaults.ids());
        assertEquals(expected, previews.ids());
        assertEquals(expected.stream().flatMap(id -> Stream.of(id, id + ".native")).toList(), build.catalog().ids());
        for (int i = 0; i < expected.size(); i++) {
            String id = expected.get(i);
            assertEquals(defaults.get(i).name(), previews.get(i).name());
            assertEquals(defaults.get(i).sprite(), previews.get(i).sprite());
            assertTrue(defaults.get(i).clips().isEmpty());
            assertEquals("ray", build.details().get(id).backend());
            assertEquals("native", build.details().get(id + ".native").backend());
            assertEquals(clips.get(i), previews.get(i).clips());
            var nodes = build.rigs().get(id + ".native").controls().nodes();
            assertEquals(bones.get(i), nodes.stream().filter(NativeControls.Node::writable)
                .map(NativeControls.Node::name).collect(Collectors.toSet()));
            assertEquals(locators.get(i), nodes.stream().filter(NativeControls.Node::locator)
                .map(NativeControls.Node::name).collect(Collectors.toSet()));
        }

        var registry = new TemplateRegistry(plugin);
        registry.reload();
        assertEquals(List.of("animated_card", "base_card"), registry.ids());
        try (var zip = new ZipFile(output.resolve(PackBuilder.PACK).toFile())) {
            for (String id : registry.ids()) {
                var card = registry.resolve(id, Map.of());
                assertEquals("post_fox", card.preview().modelId());
                assertEquals("idle", card.preview().animation());
                assertEquals(0, previews.get(1).clip(card.preview().animation()));
                assertEquals(id.equals("animated_card") ? 2 : 1, card.background().size());
                assertEquals(id.equals("animated_card") ? 1 : 0, card.foreground().size());
                for (var layer : Stream.concat(card.background().stream(), card.foreground().stream()).toList()) {
                    var font = layer.font();
                    String file = "assets/" + font.namespace() + "/font/" + font.value() + ".json";
                    assertNotNull(zip.getEntry(file), file);
                }
            }
        }
    }

    @Test void reloadResolvesVariablesAndReportsImages() throws Exception {
        writeTemplates("""
            templates:
              card:
                variables: {model: post_fox, clip: idle}
                canvas: {width: 96, height: 88}
                model: {id: '${model}', animation: '${clip}', size: 48, x: 2, y: 1}
                background:
                  - {image: frame, x: 4, y: 4, scale: 1}
            """);

        var registry = new TemplateRegistry(plugin);
        registry.reload();

        assertEquals(List.of("card"), registry.ids());
        var template = registry.resolve("card", Map.of("clip", "walk"));
        assertEquals("post_fox", template.preview().modelId());
        assertEquals("walk", template.preview().animation());
        assertEquals(1, template.background().size());
        assertEquals("ModelCore templates reloaded.", registry.message("template.reload_success"));
    }

    @Test void failedReloadKeepsPreviousSnapshot() throws Exception {
        writeTemplates("""
            templates:
              stable:
                model: {id: post_fox, size: 48}
            """);
        var registry = new TemplateRegistry(plugin);
        registry.reload();
        assertEquals(List.of("stable"), registry.ids());

        writeTemplates("""
            templates:
              broken:
                model: {id: '${missing}'}
            """);
        IOException error = assertThrows(IOException.class, registry::reload);
        assertTrue(error.getMessage().toLowerCase().contains("missing"), error::getMessage);
        assertEquals(List.of("stable"), registry.ids());
        assertEquals("post_fox", registry.resolve("stable", Map.of()).preview().modelId());
    }

    private void writeTemplates(String content) throws IOException {
        Files.writeString(root.resolve("templates.yml"), content);
    }

    private static void writeImage(Path file, int width, int height) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++)
            image.setRGB(x, y, 0xff40a0c0);
        assertTrue(ImageIO.write(image, "png", file.toFile()));
    }

    private static InputStream resource(String name) {
        return TemplateRegistryTest.class.getClassLoader().getResourceAsStream(name);
    }
}

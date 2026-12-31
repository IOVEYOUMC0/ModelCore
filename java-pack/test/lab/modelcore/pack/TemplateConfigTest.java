package lab.modelcore.pack;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Regression tests for the YAML template contract shared by builds and the plugin loader. */
class TemplateConfigTest {
    @TempDir Path root;

    @Test void inheritanceVariablesAndLayerOrderAreResolved() throws Exception {
        Files.createDirectories(root.resolve("templates/images/ui"));
        writeImage(root.resolve("templates/images/ui/frame.png"), 12, 8);
        writeImage(root.resolve("templates/images/ui/star.png"), 4, 4);
        Files.writeString(root.resolve("templates.yml"), """
            templates:
              base:
                variables:
                  model: post_fox
                  clip: idle
                canvas: {width: 96, height: 88}
                model: {id: '${model}', animation: '${clip}', size: 48, x: 2, y: 1, scale: 1.25}
                background:
                  - {image: ui/frame, x: 0, y: 0, scale: 1}
              card:
                extends: base
                variables: {clip: walk}
                model: {x: 4}
                foreground:
                  - {image: ui/star, x: 80, y: 72, scale: 1.5}
            """);

        var config = TemplateConfig.load(root.resolve("templates.yml"));
        assertEquals(java.util.List.of("base", "card"), config.ids());
        var card = config.resolve("card", Map.of());
        assertEquals("post_fox", card.model().id());
        assertEquals("walk", card.model().animation());
        assertEquals(4, card.model().x());
        assertEquals(1.25, card.model().scale());
        assertEquals(java.util.List.of("ui/frame"), card.background().stream()
                .map(TemplateConfig.Layer::image).toList());
        assertEquals(java.util.List.of("ui/star"), card.foreground().stream()
                .map(TemplateConfig.Layer::image).toList());
    }

    @Test void unresolvedVariablesAndUnsafeColorsFailBeforePackGeneration() throws Exception {
        Files.writeString(root.resolve("templates.yml"), """
            templates:
              bad:
                model: {id: post_fox, background: 16777216}
            """);
        IOException error = assertThrows(IOException.class,
                () -> TemplateConfig.load(root.resolve("templates.yml")).resolve("bad", Map.of()));
        assertTrue(error.getMessage().contains("background"), error::getMessage);

        Files.writeString(root.resolve("templates.yml"), """
            templates:
              bad:
                model: {id: '${missing}'}
            """);
        error = assertThrows(IOException.class,
                () -> TemplateConfig.load(root.resolve("templates.yml")).resolve("bad", Map.of()));
        assertTrue(error.getMessage().contains("missing"), error::getMessage);

        Files.writeString(root.resolve("templates.yml"), "templates: {bad: {model: {}}}\n");
        error = assertThrows(IOException.class,
                () -> TemplateConfig.load(root.resolve("templates.yml")).resolve("bad", Map.of()));
        assertTrue(error.getMessage().contains("model.id"), error::getMessage);

        Files.writeString(root.resolve("templates.yml"), """
            templates:
              bad:
                variables: {image: frame}
                model: {id: post_fox}
                background: [{image: '${image}', x: 0, y: 0}]
            """);
        error = assertThrows(IOException.class,
                () -> TemplateConfig.load(root.resolve("templates.yml")).resolve("bad", Map.of()));
        assertTrue(error.getMessage().contains("model fields"), error::getMessage);
    }

    @Test void packAssetsContainOnlyReferencedImageScalesAndFonts() throws Exception {
        Files.createDirectories(root.resolve("templates/images"));
        writeImage(root.resolve("templates/images/frame.png"), 12, 8);
        writeImage(root.resolve("templates/images/unused.png"), 5, 5);
        Files.writeString(root.resolve("templates.yml"), """
            templates:
              card:
                model: {id: post_fox, size: 48}
                background:
                  - {image: frame, x: 0, y: 0, scale: 1}
                  - {image: frame, x: 14, y: 0, scale: 1.5}
            """);

        var files = TemplatePackAssets.files(root, new BuildSnapshot());
        assertTrue(files.containsKey("assets/modelcore/textures/templates/frame_100.png"));
        assertTrue(files.containsKey("assets/modelcore/textures/templates/frame_150.png"));
        assertTrue(files.containsKey("assets/modelcore/font/template/card/background_0.json"));
        String font = new String(files.get("assets/modelcore/font/template/card/background_0.json"),
            java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(font.contains(new String(Character.toChars(0xE000))),
            () -> "template font must map the U+E000 glyph: " + font);
        assertFalse(font.contains("\\\\ue000"),
            () -> "template font must not map a literal escape sequence: " + font);
        assertFalse(files.keySet().stream().anyMatch(name -> name.contains("unused")));
        assertFalse(files.keySet().stream().anyMatch(name -> name.endsWith("background_1.json")
                && !name.contains("card")));
    }

    @Test void zeroModelSizeUsesAutomaticFit() throws Exception {
        Files.createDirectories(root.resolve("templates/images"));
        writeImage(root.resolve("templates/images/frame.png"), 4, 4);
        Files.writeString(root.resolve("templates.yml"), """
            templates:
              card:
                model: {id: post_fox, size: 0, x: 4, y: 2}
                background:
                  - {image: frame, x: 0, y: 0}
            """);

        var files = TemplatePackAssets.files(root, new BuildSnapshot());
        assertTrue(files.containsKey("assets/modelcore/textures/templates/frame_100.png"));
    }

    @Test void scalarVariablesCanDriveNumericAndBooleanModelFields() throws Exception {
        Files.writeString(root.resolve("templates.yml"), """
            templates:
              card:
                variables: {size: 52, zoom: 1.5, paused: true, border: 112233}
                model: {id: post_fox, size: '${size}', scale: '${zoom}', paused: '${paused}', border: '${border}'}
            """);
        var model = TemplateConfig.load(root.resolve("templates.yml")).resolve("card", Map.of()).model();
        assertEquals(52, model.size());
        assertEquals(1.5, model.scale());
        assertTrue(model.paused());
        assertEquals(0x112233, model.border());
    }

    private static void writeImage(Path file, int width, int height) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++)
            image.setRGB(x, y, 0xff40a0c0);
        assertTrue(ImageIO.write(image, "png", file.toFile()));
    }
}

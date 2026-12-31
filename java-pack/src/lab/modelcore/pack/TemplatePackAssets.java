package lab.modelcore.pack;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.imageio.ImageIO;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.Inputs;
import static lab.modelcore.compiler.Data.*;

/** Bounded image resources used by declarative preview templates. */
public final class TemplatePackAssets {
    public record Image(String id, int width, int height) {
        public int scaledWidth(int scale) { return Math.max(1, (width * scale + 50) / 100); }
        public int scaledHeight(int scale) { return Math.max(1, (height * scale + 50) / 100); }
        public int advance(int scale) { return scaledWidth(scale) + 1; }
    }

    private TemplatePackAssets() {}

    public static List<Image> inspect(Path project) throws IOException {
        Path root = imageRoot(project);
        if (root == null) return List.of();
        var images = new ArrayList<Image>();
        try (var paths = Files.walk(root)) {
            for (Path file : paths.sorted().toList()) {
                if (file.equals(root) || Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
                    if (Files.isSymbolicLink(file)) throw new IOException("Template image path contains a symbolic link");
                    continue;
                }
                if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Template image path is not a regular file");
                String name = root.relativize(file).toString().replace('\\', '/');
                if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".png")) continue;
                String id = name.substring(0, name.length() - 4);
                validateId(id);
                var image = read(file);
                images.add(new Image(id, image.getWidth(), image.getHeight()));
                if (images.size() > 32) throw new IOException("At most 32 template images are allowed");
            }
        }
        return List.copyOf(images);
    }

    static Map<String, byte[]> files(Path project, BuildSnapshot snapshot) throws IOException {
        Path root = imageRoot(project);
        Path configFile = project.resolve("templates.yml");
        var dependencies = new TreeMap<String, String>();
        dependencies.put("templates.yml", Files.isRegularFile(configFile, LinkOption.NOFOLLOW_LINKS)
            ? Inputs.hash(Files.readAllBytes(configFile)) : "-");
        var config = TemplateConfig.load(configFile);
        var images = new HashMap<String, Image>();
        long pixels = 0;
        if (root != null) try (var paths = Files.walk(root)) {
            for (Path file : paths.sorted().toList()) {
                Budget.poll();
                if (file.equals(root) || Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
                    if (Files.isSymbolicLink(file)) throw new IOException("Template image path contains a symbolic link");
                    continue;
                }
                if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Template image path is not a regular file");
                String name = root.relativize(file).toString().replace('\\', '/');
                if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".png")) continue;
                String id = name.substring(0, name.length() - 4);
                validateId(id);
                if (Files.size(file) > 4L << 20) throw new IOException("Template image exceeds 4 MiB: " + id);
                byte[] source = Files.readAllBytes(file);
                dependencies.put("templates/images/" + name, Inputs.hash(source));
                var original = read(source);
                pixels = Math.addExact(pixels, (long) original.getWidth() * original.getHeight());
                if (pixels > 2_000_000) throw new IOException("Template image pixels exceed 2 megapixels");
                images.put(id, new Image(id, original.getWidth(), original.getHeight()));
            }
        } catch (ArithmeticException overflow) {
            throw new IOException("Template image pixel count overflowed", overflow);
        }
        if (images.size() > 32) throw new IOException("At most 32 template images are allowed");

        List<TemplateConfig.Definition> definitions = config.forPack();
        var variants = new HashMap<String, Set<Integer>>();
        for (var definition : definitions) {
            var model = definition.model();
            int rows = (model.height() + 11) / 10;
            int canvasHeight = rows * 10 - 2;
            if (model.width() < 24 || model.width() > 160 || model.height() < 24 || model.height() > 158
                    || model.size() < 0 || model.size() > 160)
                throw new IOException("Invalid canvas or model size in template " + definition.id());
            int side = model.size() == 0
                ? (int) Math.min(model.width() - 2L * Math.abs((long) model.x()),
                    canvasHeight - 2L * Math.abs((long) model.y()))
                : model.size();
            if (side < 18)
                throw new IOException("Model does not leave the minimum preview size in template " + definition.id());
            int left = (model.width() - side) / 2 + model.x();
            int top = (canvasHeight - side) / 2 + model.y();
            if (left < 0 || top < 0 || left + side > model.width() || top + side > canvasHeight)
                throw new IOException("Model does not fit the canvas in template " + definition.id());
            validateLayers(definition, definition.background(), "background", images, variants,
                model.width(), canvasHeight, 0);
            validateLayers(definition, definition.foreground(), "foreground", images, variants,
                model.width(), canvasHeight, (rows - 1) * 10);
        }

        var output = new TreeMap<String, byte[]>();
        for (var entry : variants.entrySet()) {
            var source = read(root.resolve(entry.getKey() + ".png"));
            for (int scale : entry.getValue()) {
                Budget.poll();
                var sized = resize(source, scale);
                if (sized.getWidth() > 256 || sized.getHeight() > 256)
                    throw new IOException("Scaled template image exceeds 256px");
                String texture = "templates/" + entry.getKey() + "_" + scale + ".png";
                output.put(PackBuilder.PREFIX + "textures/" + texture, PackBuilder.png(sized));
            }
        }
        for (var definition : definitions) {
            int rows = (definition.model().height() + 11) / 10;
            addFonts(definition, definition.background(), "background", images, output, 0);
            addFonts(definition, definition.foreground(), "foreground", images, output, (rows - 1) * 10);
        }
        if (snapshot != null) snapshot.templateAssets(dependencies);
        return Map.copyOf(output);
    }

    private static void validateLayers(TemplateConfig.Definition definition, List<TemplateConfig.Layer> layers,
            String zone, Map<String, Image> images, Map<String, Set<Integer>> variants,
            int width, int height, int baseline) throws IOException {
        for (var layer : layers) {
            Image image = images.get(layer.image());
            if (image == null) throw new IOException("Missing template image " + layer.image());
            int scale = (int) Math.round(layer.scale() * 100);
            int imageWidth = image.scaledWidth(scale), imageHeight = image.scaledHeight(scale);
            if (layer.x() < 0 || layer.y() < 0 || layer.x() + imageWidth > width || layer.y() + imageHeight > height)
                throw new IOException("Image layer exceeds the canvas in template " + definition.id());
            if (Math.abs(layer.y() - baseline) > 256)
                throw new IOException("Image layer vertical offset exceeds font limits in template " + definition.id());
            variants.computeIfAbsent(layer.image(), ignored -> new HashSet<>()).add(scale);
        }
    }

    private static void addFonts(TemplateConfig.Definition definition, List<TemplateConfig.Layer> layers,
            String zone, Map<String, Image> images, Map<String, byte[]> output, int baseline) {
        for (int index = 0; index < layers.size(); index++) {
            var layer = layers.get(index);
            Image image = images.get(layer.image());
            int scale = (int) Math.round(layer.scale() * 100);
            String texture = "templates/" + layer.image() + "_" + scale + ".png";
            String font = fontName(definition.id(), zone, index);
            var provider = map("type", "bitmap", "file", "modelcore:" + texture,
                "height", image.scaledHeight(scale), "ascent", 7 - layer.y() + baseline,
                // Use the actual private-use glyph. A literal "\\ue000" would survive JSON
                // escaping as six ordinary characters and would not map TemplateRenderer's U+E000.
                "chars", List.of(new String(Character.toChars(0xE000))));
            output.put(PackBuilder.PREFIX + "font/" + font + ".json",
                compactJson(map("providers", List.of(provider))).getBytes(StandardCharsets.UTF_8));
        }
    }

    public static String fontName(String template, String zone, int index) {
        return "template/" + template + "/" + zone + "_" + index;
    }

    public static Image image(Path project, String id) throws IOException {
        Path root = imageRoot(project);
        if (root == null) return null;
        Path file = root.resolve(id + ".png").normalize();
        if (!file.startsWith(root) || Files.isSymbolicLink(file)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        var image = read(file);
        return new Image(id, image.getWidth(), image.getHeight());
    }

    private static Path imageRoot(Path project) throws IOException {
        Path root = project.resolve("templates/images").toAbsolutePath().normalize();
        if (!root.startsWith(project.toAbsolutePath().normalize())) throw new IOException("Invalid template image directory");
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return null;
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Template image directory is not a regular directory");
        return root;
    }

    private static void validateId(String id) throws IOException {
        if (!id.matches("[a-z0-9_-]+(?:/[a-z0-9_-]+)*") || id.length() > 96)
            throw new IOException("Invalid template image name: " + id);
    }

    private static BufferedImage read(Path file) throws IOException {
        if (Files.size(file) > 4L << 20) throw new IOException("Template image exceeds 4 MiB");
        return read(Files.readAllBytes(file));
    }

    private static BufferedImage read(byte[] data) throws IOException {
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("Invalid template PNG image");
            var reader = readers.next();
            try {
                reader.setInput(input);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > 128 || height > 128)
                    throw new IOException("Template image exceeds 128px per side");
                return reader.read(0);
            } finally { reader.dispose(); }
        }
    }

    private static BufferedImage resize(BufferedImage source, int scale) {
        int width = Math.max(1, (source.getWidth() * scale + 50) / 100);
        int height = Math.max(1, (source.getHeight() * scale + 50) / 100);
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        graphics.drawImage(source, 0, 0, width, height, null);
        graphics.dispose();
        return image;
    }
}

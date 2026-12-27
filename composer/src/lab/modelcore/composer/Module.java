package lab.modelcore.composer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * ModelCore-module.zip. The renderer with its models and none of the game's files, plus the vanilla shaders of the
 * client it was built with, which serve as the base wherever a pack brings none of its own.
 */
public final class Module {
    static final int FORMAT = 1;
    static final String ROOT = "modelcore/", INFO = ROOT + "module.json", VANILLA = ROOT + "vanilla/";

    final Map<String, byte[]> assets = new TreeMap<>();
    private final Map<String, String> vanilla = new TreeMap<>();
    final Map<String, Object> info;
    final String client;
    static final String LIGHTMAP = "assets/minecraft/shaders/core/lightmap.fsh";
    final String lightmap;

    /** Shares immutable entry contents with the builder, without a ZIP round trip. */
    public static Module fromEntries(Map<String,byte[]> files) throws IOException {
        return new Module(new TreeMap<>(files));
    }

    private Module(Map<String,byte[]> files) throws IOException {
        byte[] json = files.get(INFO);
        if (json == null) throw new IOException("不是 ModelCore 模块包，缺少 " + INFO);
        info = Json.object(Json.parse(new String(json, StandardCharsets.UTF_8)), INFO);
        if (!(info.get("module") instanceof Number format) || format.intValue() != FORMAT) throw new IOException("模块包格式为 " + info.get("module") + "，这个合成器支持 " + FORMAT);
        client = String.valueOf(info.get("client"));
        byte[] patch = files.remove(LIGHTMAP);
        lightmap = patch == null ? null : new String(patch, StandardCharsets.UTF_8);
        if ((patch != null) != Boolean.TRUE.equals(info.get("lightmap_telemetry")))
            throw new IOException("lightmap telemetry declaration and patch disagree");
        for (var entry : files.entrySet()) {
            String name = entry.getKey();
            byte[] data = entry.getValue();
            if (name.contains("\\") || name.contains("//") || name.matches("(.*/)?\\.{1,2}(/.*)?"))
                throw new IOException("Invalid module path " + name);
            if (name.startsWith("assets/modelcore/") && (!name.contains("/shaders/")
                || name.matches("assets/modelcore/shaders/include/[a-z0-9_./-]+\\.glsl"))) assets.put(name, data);
            else if (name.startsWith("assets/")) throw new IOException("Forbidden module asset " + name);
            else if (name.startsWith(VANILLA)) vanilla.put(name.substring(VANILLA.length()), new String(data, StandardCharsets.UTF_8));
        }
    }

    public static Module open(Path file) throws IOException {
        if (Files.isDirectory(file)) return new Module(read(file));
        try (FileSystem zip = FileSystems.newFileSystem(file)) {
            return new Module(read(zip.getPath("/")));
        } catch (java.nio.file.ProviderNotFoundException error) {
            throw new IOException(file + " 不是 ZIP");
        }
    }

    public String client() { return client; }

    /** True for a validated deployment that intentionally carries no custom shader module. */
    public boolean nativeOnly() { return "native-only".equals(info.get("profile")); }

    /** A vanilla file such as core/text.vsh or include/fog.glsl, null when the client has none. */
    String vanilla(String name) { return vanilla.get(name); }

    static Map<String, byte[]> read(Path root) throws IOException {
        Map<String, byte[]> out = new TreeMap<>();
        if (!Files.isDirectory(root)) return out;
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                out.put(root.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
            }
        }
        return out;
    }
}

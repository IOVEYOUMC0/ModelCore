package lab.modelcore.composer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** Offline diagnostic. Never loads a client class, extracts a file or enables an adapter. */
final class ClientProbe {
    private static final String REFERENCE = "26.3";
    private static final String ROOT = "assets/minecraft/shaders/";
    private static final int MAX_ENTRY = 1 << 20;
    private static final Pattern INPUT = Pattern.compile(
        "(?m)^\\h*(?:layout\\h*\\(\\h*location\\h*=\\h*(\\d+)\\h*\\)\\h*)?in\\h+(\\w+)\\h+(\\w+)\\h*;");
    private static final Pattern MARKER = Pattern.compile(
        "\\b(IS_GUI|IS_GRAYSCALE|IS_SEE_THROUGH|AFFECTED_BY_FOG_AND_LIGHT|OIT_ALPHA_ONLY|OIT_ACCUMULATE"
        + "|ALPHA_CUTOUT|GLINT_SPECIAL"
        + "|ModelViewMat|ProjMat|GameTime|FogShape|moj_import|include)\\b");
    private static final Set<String> CLASSES = Set.of("RenderPipelines", "DefaultVertexFormat", "GuiRenderer",
        "GuiItemAtlas", "ItemFeatureRenderer", "GlDevice", "VulkanDevice", "GlslCompiler", "PipelineBuilder",
        "PipelineValidator", "GlStateManager", "TextRenderPipelineVariant");
    private static final List<String> PROGRAMS = List.of("text", "rendertype_text", "item",
        "rendertype_item_entity_translucent_cull", "entity", "rendertype_outline");
    private static final List<String> SYMBOLS = List.of("IS_GUI", "IS_SEE_THROUGH", "AFFECTED_BY_FOG_AND_LIGHT",
        "OIT_COEFF_COUNT", "OIT_WAVELET_RANK", "OIT_NUMBER_OF_DEPTH_BINS", "prepareItemAtlas",
        "submitBlitFromItemAtlas", "putBakedQuad", "org/lwjgl/util/shaderc/Shaderc", "glCompileShader",
        "WORLD_SEE_THROUGH", "affectedByFogAndLight");

    private ClientProbe() {}

    static Map<String,String> reference() throws IOException {
        var entries = new LinkedHashMap<String,String>();
        try (var input = ClientProbe.class.getResourceAsStream("/adapters/" + REFERENCE + ".sha256")) {
            if (input == null) throw new IOException("Missing client reference " + REFERENCE);
            for (String line : new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
                if (!line.matches("[0-9a-f]{64} [\\w./]+") || entries.put(line.substring(65), line.substring(0, 64)) != null)
                    throw new IOException("Invalid client reference " + REFERENCE);
            }
        }
        if (entries.isEmpty()) throw new IOException("Empty client reference " + REFERENCE);
        return entries;
    }

    private static byte[] read(ZipFile archive, String name) throws IOException {
        var entry = archive.getEntry(name);
        if (entry == null || entry.isDirectory() || entry.getSize() < 0 || entry.getSize() > MAX_ENTRY)
            throw new IOException("Missing or oversized client entry " + name);
        try (var input = archive.getInputStream(entry)) {
            byte[] bytes = input.readNBytes(MAX_ENTRY + 1);
            if (bytes.length != entry.getSize()) throw new IOException("Invalid client entry size " + name);
            return bytes;
        }
    }

    private static int number(Object value) throws IOException {
        if (value instanceof Integer n && n >= 0) return n;
        throw new IOException("Invalid client resource pack version");
    }

    private static List<Integer> format(Map<String,Object> version) throws IOException {
        var pack = Json.object(version.get("pack_version"), "pack_version");
        if (pack.containsKey("resource") && !pack.containsKey("resource_major") && !pack.containsKey("resource_minor"))
            return List.of(number(pack.get("resource")), 0);
        if (pack.containsKey("resource")) throw new IOException("Conflicting client resource pack versions");
        return List.of(number(pack.get("resource_major")), number(pack.get("resource_minor")));
    }

    /** Collect source declarations before preprocessor conditions. No implied active variant or runtime profile. */
    private static Map<String,Object> stage(byte[] bytes, boolean vertex) {
        String source = new String(bytes, StandardCharsets.UTF_8);
        var result = new LinkedHashMap<String,Object>();
        var version = Token.version(source);
        result.put("glsl", version.find() ? version.group(1) : null);
        String bare = Token.bare(source);
        if (vertex) result.put("declared_inputs", INPUT.matcher(bare).results().map(m ->
            m.group(2) + " " + m.group(3) + (m.group(1) == null ? "" : "@" + m.group(1))).toList());
        result.put("markers", MARKER.matcher(bare).results().map(m -> m.group()).distinct().sorted().toList());
        return result;
    }

    static Map<String,Object> inspect(Path jar) throws IOException {
        if (Files.size(jar) > 256L << 20) throw new IOException("Client archive exceeds 256 MiB");
        var expected = reference();
        try (var archive = new ZipFile(jar.toFile())) {
            if (archive.size() > 100_000) throw new IOException("Too many client entries");
            var seen = new HashSet<String>();
            var classes = new TreeMap<String,List<String>>();
            for (var entries = archive.entries(); entries.hasMoreElements();) {
                String name = entries.nextElement().getName();
                if (!seen.add(name)) throw new IOException("Duplicate client entry");
                if (name.endsWith(".class") && (name.startsWith("net/minecraft/client/") || name.startsWith("com/mojang/"))
                    && CLASSES.contains(name.substring(name.lastIndexOf('/') + 1, name.length() - 6))) {
                    if (classes.size() >= 32) throw new IOException("Too many matching classes");
                    // Byte-string observations only. A named symbol doesn't establish its reachability at runtime.
                    String raw = new String(read(archive, name), StandardCharsets.ISO_8859_1);
                    classes.put(name, SYMBOLS.stream().filter(raw::contains).toList());
                }
            }
            var version = Json.object(Json.parse(new String(read(archive, "version.json"), StandardCharsets.UTF_8),
                () -> {}, 4096), "version.json");
            if (!(version.get("id") instanceof String client) || !client.matches("[0-9A-Za-z._-]{1,64}"))
                throw new IOException("Invalid client version id");
            var pack = format(version);
            Adapter reference = Adapter.of(REFERENCE);
            if (reference == null) throw new IOException("Missing adapter " + REFERENCE);
            boolean adapter = Adapter.of(client) != null;
            boolean formatMatch = pack.equals(List.of(reference.major, reference.minor));
            var missing = new ArrayList<String>();
            var changed = new ArrayList<String>();
            var hashes = new TreeMap<String,String>();
            for (var item : expected.entrySet()) {
                String name = item.getKey();
                if (!seen.contains(name)) {
                    missing.add(name);
                    continue;
                }
                String sha = Injector.digest(read(archive, name));
                hashes.put(name, sha);
                if (!sha.equals(item.getValue())) changed.add(name);
            }
            var stages = new TreeMap<String,Object>();
            for (var program : PROGRAMS) for (String ext : List.of(".vsh", ".fsh")) {
                String path = "core/" + program + ext;
                if (!seen.contains(ROOT + path)) continue;
                byte[] bytes = read(archive, ROOT + path);
                stages.put(path, stage(bytes, ext.equals(".vsh")));
                hashes.put(ROOT + path, Injector.digest(bytes));
            }
            var result = new LinkedHashMap<String,Object>();
            result.put("kind", "static_client_archive");
            result.put("client", client);
            result.put("pack_format", pack);
            result.put("reference", REFERENCE);
            result.put("adapter", adapter);
            result.put("format_matches_reference", formatMatch);
            result.put("matches_reference", adapter && client.equals(REFERENCE) && formatMatch && missing.isEmpty() && changed.isEmpty());
            result.put("missing", missing);
            result.put("changed", changed);
            result.put("class_markers", classes);
            result.put("stages", stages);
            result.put("sha256", hashes);
            return result;
        }
    }
}

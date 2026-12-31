package lab.modelcore.composer;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ClientProbeTest {
    @TempDir Path folder;

    private Path archive(String version, Map<String,String> resources) throws IOException {
        Path file = Files.createTempFile(folder, "client", ".jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("version.json"));
            zip.write(version.getBytes(StandardCharsets.UTF_8));
            for (var item : resources.entrySet()) {
                zip.putNextEntry(new ZipEntry(item.getKey()));
                zip.write(item.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        return file;
    }

    @Test void referenceCoversTheShippedVanillaSources() throws IOException {
        var reference = ClientProbe.reference();
        String root = "assets/minecraft/shaders/";
        assertTrue(reference.containsKey("net/minecraft/client/renderer/RenderPipelines.class"));
        for (var program : Adapter.of("26.3").programs.keySet()) {
            for (String ext : List.of(".vsh", ".fsh")) assertTrue(reference.containsKey(root + program + ext));
        }
        // This repository's base module contains the baseline shaders and no client classes.
        try (var zip = new ZipFile("java-pack/resources/modelcore/base-module.zip")) {
            var entries = zip.stream().filter(e -> e.getName().startsWith(Module.VANILLA)).toList();
            assertEquals(reference.keySet().stream().filter(k -> k.startsWith(root)).count(), entries.size());
            for (var entry : entries) {
                try (var input = zip.getInputStream(entry)) {
                    String key = root + entry.getName().substring(Module.VANILLA.length());
                    assertEquals(reference.get(key), Injector.digest(input.readAllBytes()), key);
                }
            }
        }
    }

    @Test void detectsChangedInterfaceEvenWithMatchingIdAndFormat() throws IOException {
        String path = "assets/minecraft/shaders/core/text.vsh";
        var file = archive("""
            {"id":"26.3","pack_version":{"resource_major":97,"resource_minor":1}}
            """, Map.of(path, """
            // #version 150
            #version 330
            /* in vec3 Removed; IS_GUI */
            #ifdef AFFECTED_BY_FOG_AND_LIGHT
            layout(location = 6) in vec3 Normal;
            #endif
            """, "net/minecraft/client/renderer/pipeline/RenderPipelines.class", "OIT_NUMBER_OF_DEPTH_BINS"));
        var result = ClientProbe.inspect(file);
        assertEquals(true, result.get("adapter"));
        assertEquals(true, result.get("format_matches_reference"));
        assertEquals(false, result.get("matches_reference"));
        assertEquals(List.of(path), result.get("changed"));
        var stage = Json.object(Json.object(result.get("stages"), "stages").get("core/text.vsh"), "vertex");
        assertEquals("330", stage.get("glsl"));
        assertEquals(List.of("vec3 Normal@6"), stage.get("declared_inputs"));
        assertEquals(List.of("AFFECTED_BY_FOG_AND_LIGHT"), stage.get("markers"));
        assertTrue(Json.write(result.get("class_markers")).contains("OIT_NUMBER_OF_DEPTH_BINS"));
        assertFalse(Json.write(result).contains(file.getFileName().toString()));
    }

    @Test void olderVersionsAreDiagnosticOnly() throws IOException {
        var file = archive("""
            {"id":"1.21.5","pack_version":{"resource":55}}
            """, Map.of("assets/minecraft/shaders/core/rendertype_text.vsh", "#version 150\nin vec2 UV0;"));
        var result = ClientProbe.inspect(file);
        assertEquals(List.of(55, 0), result.get("pack_format"));
        assertEquals(false, result.get("adapter"));
        assertEquals(false, result.get("matches_reference"));
        for (String id : List.of("1.21.5", "1.21.8", "1.21.11", "26.1.2", "26.2", "26.4", "26.4.1", "./26.3")) {
            assertNull(Adapter.of(id));
            Module unknown = Module.fromEntries(Map.of(Module.INFO,
                Json.write(Map.of("module", 1, "client", id)).getBytes(StandardCharsets.UTF_8)));
            assertThrows(IllegalArgumentException.class, () -> new Composer(unknown, List.of(), null));
        }
        var original = Files.readAllBytes(file);
        assertEquals(2, Main.run("probe", "--client-jar", file.toString(), "--report", file.toString()));
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test void malformedMetadataAndOversizedEntriesFail() throws IOException {
        var conflict = archive("""
            {"id":"26.3","pack_version":{"resource":55,"resource_major":97,"resource_minor":1}}
            """, Map.of());
        var tooLarge = archive("""
            {"id":"26.3","pack_version":{"resource_major":97,"resource_minor":1}}
            """, Map.of("assets/minecraft/shaders/core/item.vsh", "x".repeat((1 << 20) + 1)));
        assertThrows(IOException.class, () -> ClientProbe.inspect(conflict));
        assertThrows(IOException.class, () -> ClientProbe.inspect(tooLarge));
    }
}

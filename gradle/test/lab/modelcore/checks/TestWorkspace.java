package lab.modelcore.checks;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/** Standalone mains also run outside Jupiter. Give each invocation its own disposable directory. */
public final class TestWorkspace implements AutoCloseable {
    /** Archived inputs retain their original paths relative to this project root. */
    public static final Path V3 = Path.of("tests/fixtures/v3");

    private final Path path;
    public TestWorkspace(String prefix) throws IOException {
        path=Files.createTempDirectory(prefix);
    }
    public Path path() { return path; }
    /** Keep the three-model regression stable when a checkout also has private models or blueprints. */
    public static Path v3Project(Path workspace) throws IOException {
        Path project=Files.createDirectory(workspace.resolve("sample-project"));
        for(String name:java.util.List.of("pack/gallery.json","pack/courier.json",
                "examples/manta.bbmodel","examples/lantern.bbmodel",
                "fashion/aurora/manifest.json","fashion/aurora/aurora.bbmodel",
                "fashion/sunwing/manifest.json","fashion/sunwing/sunwing.bbmodel")) {
            Path target=project.resolve(name);
            Files.createDirectories(target.getParent());
            Files.copy(name.startsWith("fashion/") ? Path.of(name) : V3.resolve(name),target);
        }
        return project.toAbsolutePath().normalize();
    }
    @Override public void close() throws IOException {
        try(var paths=Files.walk(path)) {
            for(Path file:paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }
}

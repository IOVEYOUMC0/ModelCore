package lab.modelcore.checks;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/** Standalone mains also run outside Jupiter. Give each invocation its own disposable directory. */
public final class TestWorkspace implements AutoCloseable {
    private final Path path;
    public TestWorkspace(String prefix) throws IOException {
        path=Files.createTempDirectory(prefix);
    }
    public Path path() { return path; }
    @Override public void close() throws IOException {
        try(var paths=Files.walk(path)) {
            for(Path file:paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }
}

package lab.modelcore.cli;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.checks.TestWorkspace.V3;
import static org.junit.jupiter.api.Assertions.*;

class ImportCommandTest {
    @Test void stagesAnIsolatedBlueprintForTheExistingCompiler(@TempDir Path root) throws Exception {
        Files.copy(V3.resolve("examples/manta.bbmodel"),root.resolve("pet.bbmodel"));
        Files.writeString(root.resolve("models.json"),"""
            [{"model_id":"mob:ray","display_name":"Stingray","key":"ray","file":"pet.bbmodel"}]
            """);
        Path policy=Files.writeString(root.resolve("policy.json"),"{\"allow\":[\"mob:ray\"]}");
        Path out=root.resolve("export");
        assertEquals(0,Main.run(new String[]{"import","--project",root.toString(),"--format","manifest",
            "--policy",policy.toString(),"--output",out.toString()}));
        assertTrue(Files.isRegularFile(out.resolve("imports.json")));
        assertEquals(0,Main.run(new String[]{"nodes","--project",out.toString(),"--model","ray"}));
        assertFalse(Files.exists(out.resolve("dist")));
        assertThrows(IllegalArgumentException.class,()->Main.run(new String[]{"import","--project",root.toString(),
            "--format","manifest","--output",out.toString()}));
        assertThrows(IllegalArgumentException.class,()->Main.run(new String[]{"import","--project",root.toString(),
            "--format","manifest","--format","maid-tales","--policy",policy.toString(),"--output",out.toString()}));
    }
}

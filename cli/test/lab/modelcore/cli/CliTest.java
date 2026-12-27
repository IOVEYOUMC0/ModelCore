package lab.modelcore.cli;

import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CliTest {
    @Test void explicitTargetFlowsThroughBuildAndCheck(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        var models=Files.createDirectory(root.resolve("models"));
        Files.copy(Path.of("examples/lantern.bbmodel"),models.resolve("lamp.bbmodel"));
        Files.writeString(models.resolve("lamp.ui.json"),"{\"backend\":\"native\",\"animation\":\"static\"}");
        String out=root.resolve("out").toString();
        assertEquals(0,Main.run(new String[]{"build","--profile","native-only","--target","26.4.1",
                "--project",root.toString(),"--output",out}));
        assertEquals(0,Main.run(new String[]{"check","--output",out,"--target","26.4.1"}));
        assertThrows(java.io.IOException.class,()->Main.run(new String[]{"check","--output",out,"--target","26.2"}));
        assertThrows(java.io.IOException.class,()->Main.run(new String[]{"check","--output",out,"--target","26.4"}));
        String legacy=root.resolve("old").toString();
        assertEquals(0,Main.run(new String[]{"build","--profile","native-only","--target","1.21.5",
                "--project",root.toString(),"--output",legacy}));
        assertEquals(0,Main.run(new String[]{"check","--output",legacy}));
        assertEquals(0,Main.run(new String[]{"native","--target","1.21.10","--project",root.toString(),
                "--output",root.resolve("standalone.zip").toString()}));
        assertThrows(IllegalArgumentException.class,()->Main.run(new String[]{"native","--target","26.2.0"}));
    }

    @Test void rejectsOverflowBeforeBuilding() {
        assertThrows(ArithmeticException.class, () ->
            Main.run(new String[]{"build","--memory-mb",Long.toString(Long.MAX_VALUE)}));
        assertThrows(IllegalArgumentException.class, () -> Main.run(new String[]{"build","--jobs","17"}));
    }

    @Test void executableJar() throws Exception {
        String exe=System.getProperty("os.name").startsWith("Windows")?"java.exe":"java";
        var process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin",exe).toString(),
            "-jar",System.getProperty("modelcore.jar"),"version").redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(30,TimeUnit.SECONDS));
            assertEquals(0,process.exitValue());
            assertEquals(lab.modelcore.pack.PackBuilder.VERSION,
                new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).strip());
        } finally { process.destroyForcibly(); }
    }
}

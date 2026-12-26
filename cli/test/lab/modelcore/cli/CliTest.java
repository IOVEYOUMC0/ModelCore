package lab.modelcore.cli;

import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CliTest {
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

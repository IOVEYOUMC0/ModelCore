package lab.modelcore.api;

import java.net.*;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApiJarTest {
    @Test void metadataLoadsFromApiJarAlone() throws Exception {
        var jar=Path.of(System.getProperty("modelcore.jar")).toUri().toURL();
        try(var loader=new URLClassLoader(new URL[]{jar},ClassLoader.getPlatformClassLoader())) {
            assertTrue(loader.loadClass("lab.modelcore.api.ModelDetails").isRecord());
            var display=loader.loadClass("lab.modelcore.api.ModelDisplay");
            assertTrue(display.isAssignableFrom(loader.loadClass("lab.modelcore.api.NativeDisplay")));
            assertTrue(display.isAssignableFrom(loader.loadClass("lab.modelcore.api.WorldDisplay")));
            assertTrue(loader.loadClass("lab.modelcore.api.EntityAttachment").isRecord());
            var bounds=loader.loadClass("lab.modelcore.api.ModelDetails$Bounds");
            assertNotNull(bounds.getConstructors()[0].newInstance(0.,0.,0.,1.,2.,3.));
            assertThrows(ClassNotFoundException.class,()->loader.loadClass("lab.modelcore.compiler.RayTile"));
            assertThrows(ClassNotFoundException.class,()->loader.loadClass("lab.modelcore.ConverterService"));
        }
    }
}

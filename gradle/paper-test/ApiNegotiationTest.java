package lab.modelcore.checks;

import java.io.DataInputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarFile;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Runs against each actual API and plugin JAR. No test-classpath API fallback. */
class ApiNegotiationTest {
    @TempDir Path root;
    private static final String SERVICE="lab.modelcore.api.ModelCoreService";
    private static final String DISPLAY="lab.modelcore.api.ModelDisplay";

    private static void compile(Path target,Path library,Path... files) throws Exception {
        Files.createDirectories(target);
        var args=new java.util.ArrayList<>(java.util.List.of("-proc:none","--release","21",
            "-classpath",library.toString(),"-d",target.toString()));
        for(var file:files) args.add(file.toString());
        assertEquals(0,ToolProvider.getSystemJavaCompiler().run(null,null,null,args.toArray(String[]::new)));
    }

    private static boolean supports(ClassLoader loader,Object service,String... features) throws Exception {
        return supports(loader,service,1,features);
    }
    private static boolean supports(ClassLoader loader,Object service,int revision,String... features) throws Exception {
        return (boolean) loader.loadClass("example.ModelCoreProbe")
            .getMethod("supports",loader.loadClass(SERVICE),int.class,String[].class)
            .invoke(null,service,revision,features);
    }

    @Test void legacyClientsAndLateAdapterBinding() throws Exception {
        var jar=Path.of(System.getProperty("modelcore.jar"));
        boolean plugin=jar.getFileName().toString().equals("ModelCore.jar");
        boolean java21="1.21.11".equals(System.getProperty("modelcore.paperBaseline"));
        assertEquals(java21,jar.getParent().getParent().endsWith("paper-1.21.11"));
        assertEquals(java21,Path.of(System.getProperty("modelcore.tests"))
            .endsWith("paper-1.21.11/classes/java/test"));
        try(var zip=new JarFile(jar.toFile());
            var bytes=new DataInputStream(zip.getInputStream(zip.getJarEntry(SERVICE.replace('.','/')+".class")))) {
            assertEquals(0xcafebabe,bytes.readInt());
            bytes.readUnsignedShort();
            assertEquals(java21?65:69,bytes.readUnsignedShort());
            assertEquals(plugin,zip.getEntry("lab/modelcore/composer/Module.class")!=null);
            assertTrue(zip.stream().noneMatch(e->e.getName().startsWith("net/momirealms/")));
        }

        var early=root.resolve("early");
        var client=root.resolve("client");
        var oldApi=Files.writeString(root.resolve("ModelCoreService.java"),"""
            package lab.modelcore.api;
            public interface ModelCoreService { int apiVersion(); }
            """);
        var caller=Files.writeString(root.resolve("Legacy.java"),"""
            package example;
            import lab.modelcore.api.ModelCoreService;
            public final class Legacy implements ModelCoreService {
                public int apiVersion() { return 2; }
                public static int major(ModelCoreService s) { return s.apiVersion(); }
            }
            """);
        compile(early,early,oldApi);
        compile(client,early,caller);
        // Compile against the minimal revision-one descriptor only. Neither of these source
        // interfaces is on the runtime class path in the current-jar half of the test.
        var previous=root.resolve("revision-one");
        Files.createDirectories(previous);
        var oldService=Files.writeString(previous.resolve("ModelCoreService.java"),"""
            package lab.modelcore.api;
            public interface ModelCoreService {
                enum Feature { MODEL_DISPLAY, ENTITY_ATTACHMENT }
                int apiVersion();
                int apiRevision();
                java.util.Set<Feature> features();
            }
            """);
        var oldDisplay=Files.writeString(previous.resolve("ModelDisplay.java"),"""
            package lab.modelcore.api;
            public interface ModelDisplay { String modelId(); boolean isAlive(); }
            """);
        var adapter=Files.writeString(root.resolve("RevisionOne.java"),"""
            package example;
            import lab.modelcore.api.*;
            public final class RevisionOne implements ModelCoreService, ModelDisplay {
                public int apiVersion() { return 2; }
                public int apiRevision() { return 1; }
                public java.util.Set<Feature> features() { return java.util.Set.of(Feature.MODEL_DISPLAY); }
                public String modelId() { return "demo"; }
                public boolean isAlive() { return true; }
                public static String read(ModelCoreService api, ModelDisplay display) {
                    return api.features().contains(Feature.MODEL_DISPLAY) && display.isAlive()
                        ? display.modelId() : "unavailable";
                }
            }
            """);
        compile(previous,previous,oldService,oldDisplay);
        compile(client,previous,adapter);
        compile(client,jar,Path.of("examples/integration/ModelCoreProbe.java"));

        try(var loader=new URLClassLoader(new URL[]{early.toUri().toURL(),client.toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            var service=loader.loadClass("example.Legacy").getConstructor().newInstance();
            assertThrows(ClassNotFoundException.class,()->loader.loadClass(DISPLAY));
            assertFalse(supports(loader,service,"MODEL_DISPLAY","ENTITY_ATTACHMENT"));
        }
        try(var loader=new URLClassLoader(new URL[]{jar.toUri().toURL(),client.toUri().toURL()},getClass().getClassLoader()){
            @Override protected Class<?> loadClass(String name,boolean resolve) throws ClassNotFoundException {
                if(!name.startsWith("lab.modelcore.") && !name.startsWith("example.")) return super.loadClass(name,resolve);
                var type=findLoadedClass(name);
                if(type==null) type=findClass(name);
                if(resolve) resolveClass(type);
                return type;
            }
        }) {
            var old=loader.loadClass("example.Legacy");
            var legacy=old.getConstructor().newInstance();
            assertEquals(6,loader.loadClass(SERVICE).getField("API_REVISION").getInt(null));
            var features=loader.loadClass(SERVICE+"$Feature");
            for(var id:java.util.List.of("MODEL_DISPLAY","ENTITY_ATTACHMENT","NATIVE_BONE_CONTROL","GEOMETRY_LOD",
                    "RUNTIME_ANIMATION","ENTITY_BINDING","ENTITY_REPLACEMENT","PERSISTENT_BINDING",
                    "MODEL_ROLES","PART_INTERACTIONS","MENU_PREVIEW","COMPONENT_SELECTION","PLUGIN_RESOURCES"))
                assertNotNull(features.getField(id).get(null));
            assertFalse(supports(loader,legacy,"MODEL_DISPLAY"),"old providers do not inherit new capabilities");
            assertFalse(supports(loader,legacy,"PLUGIN_RESOURCES"));
            assertFalse(supports(loader,legacy,"ENTITY_BINDING","RUNTIME_ANIMATION"));
            var prior=loader.loadClass("example.RevisionOne");
            var revisionOne=prior.getConstructor().newInstance();
            assertTrue(supports(loader,revisionOne,1,"MODEL_DISPLAY"));
            assertFalse(supports(loader,revisionOne,2,"MODEL_DISPLAY"));
            var read=prior.getMethod("read",loader.loadClass(SERVICE),loader.loadClass(DISPLAY));
            assertEquals("demo",read.invoke(null,revisionOne,revisionOne));
            var unsupported=assertThrows(java.lang.reflect.InvocationTargetException.class,()->
                loader.loadClass(DISPLAY).getMethod("controller").invoke(revisionOne));
            assertInstanceOf(UnsupportedOperationException.class,unsupported.getCause());
            assertTrue(loader.loadClass("lab.modelcore.api.ModelBinding").isInterface());
            assertTrue(loader.loadClass("lab.modelcore.api.BindingOptions").isRecord());
            var major=old.getMethod("major",loader.loadClass(SERVICE));
            assertEquals(2,major.invoke(null,legacy));
            assertTrue(loader.loadClass(DISPLAY).isInterface());
            if(plugin) {
                var catalog=loader.loadClass("lab.modelcore.Catalog");
                var defaults=catalog.getDeclaredMethod("defaults");
                defaults.setAccessible(true);
                var ctor=loader.loadClass("lab.modelcore.ModelCoreServiceImpl").getDeclaredConstructor(catalog,
                    loader.loadClass("lab.modelcore.PreviewSessions"),loader.loadClass("lab.modelcore.ExternalDisplays"));
                ctor.setAccessible(true);
                var service=ctor.newInstance(defaults.invoke(null),null,null);
                assertEquals(2,major.invoke(null,service));
                assertEquals("demo",read.invoke(null,service,revisionOne));
                assertTrue(supports(loader,service,2,"MODEL_DISPLAY","ENTITY_ATTACHMENT",
                    "NATIVE_BONE_CONTROL","GEOMETRY_LOD","RUNTIME_ANIMATION","ENTITY_BINDING",
                    "ENTITY_REPLACEMENT","PERSISTENT_BINDING"));
                assertTrue(supports(loader,service,3,"BONE_POINTS","BONE_SPRINGS","DYNAMIC_ATTACHMENTS",
                    "CHANNEL_MASKS","VIEWER_APPEARANCE","HOSTED_MODELS","ANIMATION_SYNC"));
                assertFalse(supports(loader,service,"FOLIA"));
            }
        }
    }
}

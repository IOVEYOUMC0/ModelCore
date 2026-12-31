package lab.modelcore;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.Logger;
import lab.modelcore.api.ModelImage;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;

import static lab.modelcore.PacketDisplaysTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

/** Simulate absent symbols at the plugin JAR boundary. Real server tests still own version claims. */
class PreviewCompatibilityTest {
    @Test void absentDialogsCannotBreakNativeLifecycleOrCommands() throws Exception {
        check("Paper Dialog", "io.papermc.paper.dialog.", "io.papermc.paper.event.player.PlayerCustomClickEvent",
            "io.papermc.paper.connection.PlayerGameConnection", "net.kyori.adventure.text.object.");
    }

    @Test void dialogsWithoutSpritesKeepPlainCraftEngineText() throws Exception {
        check("Adventure 图像组件", "net.kyori.adventure.text.object.");
    }

    @Test void absentPlayerHeadsDoNotDisableIndependentSprites() throws Exception {
        check("Adventure 玩家头像", "net.kyori.adventure.text.object.PlayerHeadObjectContents");
    }

    private void check(String expected, String... missing) throws Exception {
        URL[] paths = {Path.of(System.getProperty("modelcore.jar")).toUri().toURL(),
            Path.of(System.getProperty("modelcore.tests")).toUri().toURL()};
        try (var loader = new URLClassLoader(paths, getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                for (String prefix : missing) if (name.startsWith(prefix)) throw new ClassNotFoundException(name);
                if (!name.startsWith("lab.modelcore.")) return super.loadClass(name, resolve);
                if (Set.of("lab.modelcore.PreviewEvents", "lab.modelcore.PreviewViews",
                        "lab.modelcore.PreviewCamera", "lab.modelcore.Wardrobe").contains(name))
                    throw new AssertionError("Unexpected GUI dependency: " + name);
                Class<?> type = findLoadedClass(name);
                if (type == null) type = findClass(name);
                if (resolve) resolveClass(type);
                return type;
            }
        }) {
            loader.loadClass(Probe.class.getName()).getMethod("run", String.class).invoke(null, expected);
        }
    }

    public static final class Probe {
        public static void run(String expected) {
            assertEquals(expected, PreviewSessions.MISSING_API);
            var listeners = new ArrayList<String>();
            var manager = proxy(PluginManager.class, (p, m, args) -> {
                if (!m.getName().equals("registerEvents")) throw new AssertionError(m);
                args[0].getClass().getDeclaredMethods(); // Bukkit inspects the event parameter types.
                listeners.add(args[0].getClass().getSimpleName());
                return null;
            });
            var task = proxy(BukkitTask.class, (p, m, args) -> {
                if (!m.getName().equals("cancel")) throw new AssertionError(m);
                return null;
            });
            var scheduler = proxy(BukkitScheduler.class, (p, m, args) -> {
                if (!m.getName().equals("runTaskTimer")) throw new AssertionError(m);
                return task;
            });
            var server = proxy(Server.class, (p, m, args) -> switch (m.getName()) {
                case "getPluginManager" -> manager;
                case "getScheduler" -> scheduler;
                case "getOnlinePlayers" -> List.of();
                default -> throw new AssertionError(m);
            });
            var config = new YamlConfiguration();
            config.set("display-transport", "bukkit");
            var dataFolder = Path.of(System.getProperty("java.io.tmpdir"),
                "modelcore-preview-compat").toFile();
            var plugin = proxy(Plugin.class, (p, m, args) -> switch (m.getName()) {
                case "getServer" -> server;
                case "getConfig" -> config;
                case "getDataFolder" -> dataFolder;
                case "getResource" -> Probe.class.getClassLoader().getResourceAsStream((String) args[0]);
                case "getLogger" -> Logger.getAnonymousLogger();
                case "getName" -> "ModelCore";
                case "namespace" -> "modelcore";
                default -> throw new AssertionError(m);
            });
            var messages = new ArrayList<String>();
            var sender = proxy(CommandSender.class, (p, m, args) -> switch (m.getName()) {
                case "hasPermission" -> true;
                case "sendMessage" -> {
                    if (args[0] instanceof TextComponent text) messages.add(text.content());
                    yield null;
                }
                default -> throw new AssertionError(m);
            });
            var catalog = Catalog.defaults();
            var runtime = new ModelCoreRuntime(plugin);
            runtime.start(catalog,null);
            try {
                runtime.sessions().prepareUi();
                runtime.reload(ArtifactStore.Build.local(catalog), null);
                assertEquals(List.of("PackPublisher", "WorldPreview", "ExternalDisplays"), listeners);
                var router = new ModelCoreCommand(new PreviewCommand(runtime), new WorldCommand(runtime),
                    null, new ItemCommand(runtime));
                var commands = router.complete(sender, new String[]{""});
                assertTrue(commands.containsAll(List.of("world", "catalog")));
                assertFalse(commands.contains("preview"));
                assertTrue(router.execute(sender, new String[]{"preview", "camera"}));
                assertTrue(messages.getLast().contains(expected));
                assertTrue(router.execute(sender, new String[]{"help"}));
                assertTrue(router.execute(sender, new String[]{"catalog", "list"}));
                assertTrue(router.execute(sender, new String[]{"world", "place", "clear", "all"}));
                assertTrue(messages.getLast().contains("只能由玩家放置"));
                assertTrue(router.complete(sender, new String[]{"world", "place", "clear", ""}).isEmpty());
                assertEquals(List.of("all"), router.complete(sender, new String[]{"world", "clear", ""}));
                assertTrue(router.execute(sender, new String[]{"world", "clear", "all"}));
                assertTrue(messages.getLast().contains("已移除 0"));
                verifyReload(runtime,catalog);
                String id = catalog.get(0).id();
                var image = runtime.api().image(id).orElseThrow();
                // No Dialog, player head, or object classes are needed to emit a static fallback.
                var fallback = net.kyori.adventure.text.Component.text("icon");
                var options = lab.modelcore.api.ModelPreviewOptions.builder(id).build();
                var packState = lab.modelcore.api.PackState.LOADED;
                var plain = runtime.api().tooltip(options, packState, fallback);
                assertFalse(plain.rendered());
                assertEquals(List.of(fallback), plain.lore());
                assertEquals(fallback, plain.component().compact());
                assertEquals(fallback, plain.hoverEvent().value().compact());
                var details = new lab.modelcore.api.ModelDetails("ray", Set.of("gui","text_image","model_tooltip"),
                    null,"hash","1.0",5,List.of());
                var build = new ArtifactStore.Build(catalog,null,null,Map.of(id,details),Map.of(),Map.of(),Map.of());
                var service = new ModelCoreServiceImpl(build,null,null,null);
                var tooltip = service.tooltip(options,packState,fallback);
                if (ModelImage.supported()) assertTrue(tooltip.rendered());
                else assertEquals(lab.modelcore.api.ModelTooltip.Status.UNSUPPORTED_CLIENT,tooltip.status());
                assertTrue(router.execute(sender, new String[]{"item", "image", id}));
                assertTrue(messages.contains(image.placeholder()));
                assertTrue(messages.contains(image.craftEngineDefinition()));
                if ("Adventure 玩家头像".equals(expected)) {
                    assertTrue(ModelImage.supported());
                    assertNotNull(image.component());
                } else {
                    assertFalse(ModelImage.supported());
                    assertThrows(UnsupportedOperationException.class, image::component);
                    assertTrue(messages.stream().anyMatch(s -> s.contains("缺少 Adventure 图像组件")));
                }
            } finally {
                runtime.stop();
            }
        }

        private static void verifyReload(ModelCoreRuntime runtime, Catalog catalog) {
            var pack = new PackPublisher.Published("b".repeat(40));
            var first = new ArtifactStore.Build(catalog,pack,null,Map.of(),Map.of(),Map.of(),Map.of(),Map.of(),"first");
            var second = new ArtifactStore.Build(catalog,pack,null,Map.of(),Map.of(),Map.of(),Map.of(),Map.of(),"second");
            runtime.reload(first,PackPublisher.prepare(pack,"","",false));
            var snapshot = runtime.api().current();
            runtime.reload(first,PackPublisher.prepare(pack,"","",false));
            assertSame(snapshot,runtime.api().current(),"same artifacts and policy retain the live session");
            runtime.reload(second,PackPublisher.prepare(pack,"","",false));
            assertNotSame(snapshot,runtime.api().current(),"server-only change must publish");
            snapshot = runtime.api().current();
            runtime.reload(second,PackPublisher.prepare(pack,"https://example.org/new.zip","",false));
            assertNotSame(snapshot,runtime.api().current(),"managed delivery cannot be skipped");
        }
    }
}

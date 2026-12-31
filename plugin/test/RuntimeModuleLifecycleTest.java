package lab.modelcore;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import lab.modelcore.RuntimeModules.Key;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.ModelCoreService;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.*;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import static lab.modelcore.PacketDisplaysTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the same runtime and Bukkit handler cleanup as a switch reload, with no CE classes present. */
@Isolated
final class RuntimeModuleLifecycleTest {
    @TempDir Path dir;
    private final YamlConfiguration config=new YamlConfiguration();
    private final AtomicInteger ticking=new AtomicInteger();
    private final HandlerList events=new HandlerList();
    private boolean reject;
    private Plugin plugin;
    private final PluginManager manager=proxy(PluginManager.class,(p,m,a)->{
        if(!m.getName().equals("registerEvents")) throw new AssertionError(m);
        var listener=(Listener)a[0];
        events.register(new RegisteredListener(listener,(target,event)->{},EventPriority.NORMAL,plugin,false));
        if(reject && listener instanceof WorldPreview) throw new IllegalStateException("registration rejected");
        return null;
    });
    private final BukkitScheduler scheduler=proxy(BukkitScheduler.class,(p,m,a)->{
        if(!m.getName().equals("runTaskTimer")) throw new AssertionError(m);
        ticking.incrementAndGet();
        return proxy(BukkitTask.class,(task,method,args)->{
            if(!method.getName().equals("cancel")) throw new AssertionError(method);
            ticking.decrementAndGet();
            return null;
        });
    });
    private final World world=proxy(World.class,(p,m,a)->switch(m.getName()) {
        case "getUID" -> new UUID(0,9);
        case "getGameTime" -> 37L;
        default -> throw new AssertionError(m);
    });
    private final Server server=proxy(Server.class,(p,m,a)->switch(m.getName()) {
        case "getPluginManager" -> manager;
        case "getScheduler" -> scheduler;
        case "getOnlinePlayers" -> List.of();
        case "isPrimaryThread" -> true;
        case "getWorld" -> world;
        default -> throw new AssertionError(m);
    });
    private final List<String> replies=new ArrayList<>();
    private final CommandSender admin=proxy(CommandSender.class,(p,m,a)->switch(m.getName()) {
        case "hasPermission" -> true;
        case "sendMessage" -> { replies.add(((net.kyori.adventure.text.TextComponent)a[0]).content()); yield null; }
        default -> throw new AssertionError(m);
    });

    private void apply(ModelCoreRuntime runtime,Key... disabled) {
        var active=EnumSet.copyOf(RuntimeModules.DEFAULTS.enabled());
        active.removeAll(Arrays.asList(disabled));
        var next=new RuntimeModules(active);
        runtime.apply(next,null,()->{
            for(var key:Key.values()) config.set(key.path,next.on(key));
        });
    }

    @Test void independentLifetimesAndRegistrationRollback() throws Exception {
        var field=Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        assertNull(field.get(null));
        field.set(null,server);
        try {
            config.set("display-transport","bukkit");
            plugin=proxy(Plugin.class,(p,m,a)->switch(m.getName()) {
                case "getDataFolder" -> dir.toFile();
                case "getResource" -> getClass().getClassLoader().getResourceAsStream((String)a[0]);
                case "getConfig" -> config;
                case "getServer" -> server;
                case "getLogger" -> Logger.getAnonymousLogger();
                case "getName" -> "ModelCore";
                case "isEnabled" -> true;
                case "namespace" -> "modelcore";
                case "equals" -> p==a[0];
                case "hashCode" -> System.identityHashCode(p);
                default -> throw new AssertionError(m);
            });
            var runtime=new ModelCoreRuntime(plugin);
            runtime.start(Catalog.defaults(),null);
            try {
                var service=runtime.service();
                var toggles=EnumSet.copyOf(runtime.modules().enabled());
                toggles.add(Key.CONVERTER);
                var active=new RuntimeModules(toggles);
                var handler=new AdminCommand(plugin,runtime,null);
                var router=ModelCoreCommand.create(runtime,handler,active);
                assertTrue(router.complete(admin,new String[]{""}).contains("pack"));
                assertTrue(router.complete(admin,new String[]{"help",""}).contains("pack"));
                assertFalse(router.complete(admin,new String[]{"admin",""}).contains("compat"));
                assertTrue(router.execute(admin,new String[]{"admin","compat","AuditA","post_fox"}));
                assertEquals(runtime.message("compat.failure.transport"),replies.getLast());
                var player=proxy(org.bukkit.entity.Player.class,(p,m,a)->switch(m.getName()) {
                    case "hasPermission" -> true;
                    case "sendMessage" -> { replies.add(((net.kyori.adventure.text.TextComponent)a[0]).content()); yield null; }
                    default -> throw new AssertionError(m);
                });
                assertFalse(router.complete(player,new String[]{""}).contains("compat"));
                assertTrue(router.execute(player,new String[]{"compat","show","post_fox"}));
                assertEquals(runtime.message("compat.failure.transport"),replies.getLast());
                assertEquals(List.of("rendering"),router.complete(admin,new String[]{"admin","status","r"}));
                assertTrue(router.execute(admin,new String[]{"admin","paths"}));
                assertTrue(router.execute(admin,new String[]{"admin","status","rendering"}));
                assertTrue(router.execute(admin,new String[]{"help","pack"}));
                assertTrue(router.execute(admin,new String[]{"pack","reload"}));
                assertTrue(router.execute(admin,new String[]{"pack","build","../../destination"}));
                var visitor=proxy(CommandSender.class,(p,m,a)->switch(m.getName()) {
                    case "hasPermission" -> false;
                    case "sendMessage" -> null;
                    default -> throw new AssertionError(m);
                });
                assertTrue(router.complete(visitor,new String[]{"pack",""}).isEmpty());
                assertEquals(List.of("help"),router.complete(visitor,new String[]{""}));
                assertTrue(router.execute(visitor,new String[]{"pack","build"}));
                int total=events.getRegisteredListeners().length;
                assertTrue(total>=3);
                var id=service.models().getFirst().id();
                var playback=service.playback(id,DisplayAnimation.standard(0),world);
                apply(runtime,Key.PREVIEW);
                assertFalse(service.features().contains(ModelCoreService.Feature.ISOLATED_PREVIEW));
                assertSame(service,runtime.service());
                assertDoesNotThrow(()->playback.progress());
                apply(runtime,Key.ITEMS);
                assertThrows(IllegalStateException.class,playback::progress);
                assertThrows(UnsupportedOperationException.class,()->service.playback(id,DisplayAnimation.standard(0),world));
                assertTrue(service.features().contains(ModelCoreService.Feature.MODEL_DISPLAY));
                apply(runtime);
                assertThrows(IllegalStateException.class,playback::progress);
                for(int cycle=0;cycle<3;cycle++) {
                    var retiring=runtime.service();
                    var sync=retiring.animationSync().orElseThrow();
                    apply(runtime,Key.API,Key.PREVIEW,Key.WORLD,Key.CATALOG,Key.ITEMS);
                    assertEquals(1,events.getRegisteredListeners().length);
                    assertEquals(0,ticking.get());
                    assertThrows(IllegalStateException.class,retiring::models);
                    assertTrue(retiring.features().isEmpty());
                    assertThrows(UnsupportedOperationException.class,runtime::service);
                    assertFalse(runtime.api().models().isEmpty());
                    var routes=ModelCoreCommand.create(runtime,new AdminCommand(plugin,runtime,null),runtime.modules());
                    assertEquals(List.of("admin","help"),routes.complete(admin,new String[]{""}));
                    for(String branch:List.of("item","preview","catalog","world")) {
                        assertTrue(routes.complete(admin,new String[]{branch,""}).isEmpty());
                        assertTrue(routes.execute(admin,new String[]{branch}));
                    }
                    assertFalse(routes.complete(admin,new String[]{"admin",""}).contains("convert"));
                    assertTrue(routes.execute(admin,new String[]{"admin","compat","AuditA","post_fox"}));
                    assertEquals(runtime.message("compat.failure.module-disabled"),replies.getLast());
                    assertTrue(routes.complete(admin,new String[]{"pack",""}).isEmpty());
                    reject=true;
                    assertThrows(IllegalStateException.class,()->apply(runtime));
                    assertEquals(1,events.getRegisteredListeners().length);
                    assertFalse(runtime.modules().on(Key.API));
                    reject=false;
                    apply(runtime);
                    apply(runtime);
                    assertNotSame(retiring,runtime.service());
                    assertNotSame(sync,runtime.service().animationSync().orElseThrow());
                    assertEquals(total,events.getRegisteredListeners().length);
                    assertEquals(1,ticking.get());
                }
            } finally { runtime.stop(); }
            assertEquals(0,events.getRegisteredListeners().length);
            assertEquals(0,ticking.get());
        } finally { field.set(null,null); }
    }
}

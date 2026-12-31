package lab.modelcore.api;

import example.RuntimePilot;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Particle;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the external caller with a service registry and a controllable Paper scheduler. */
@Isolated
final class RuntimePilotTest {
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
    private static final List<BoneNode> NODES = List.of(
        new BoneNode("bone:head", "head", "head", -1, true, false),
        new BoneNode("bone:arm", "arm", "arm", -1, true, false),
        new BoneNode("locator:hand_tip", "hand_tip", "hand_tip", 1, false, true));
    private int revision, created, poses, clears, closed, cancelled, particles;
    private boolean active, virtual = true, reject;
    private PackState state = PackState.LOADED;
    private Runnable marker;
    private Consumer<NativeDisplay.Reason> retired;
    private final List<Integer> levels = new ArrayList<>();
    private final World world = proxy(World.class, (p, m, a) -> { throw new AssertionError(m); });
    private final Player viewer = proxy(Player.class, (p, m, a) -> switch (m.getName()) {
        case "isOnline" -> true;
        case "getWorld" -> world;
        case "spawnParticle" -> {
            assertEquals(Particle.END_ROD, a[0]);
            assertEquals(List.of(10d, 20d, 30d), List.of(a[1], a[2], a[3]));
            particles++;
            yield null;
        }
        default -> throw new AssertionError(m);
    });

    @SuppressWarnings("unchecked")
    private NativeDisplay attach(Object[] args) {
        assertSame(viewer, args[1]);
        assertEquals("pilot.native", args[2]);
        assertEquals(ModelDisplay.Renderer.NATIVE, args[3]);
        assertEquals(DisplayAnimation.looping(1), args[4]);
        assertFalse(active);
        created++;
        active = true;
        return proxy(NativeDisplay.class, (p, m, a) -> switch (m.getName()) {
            case "virtual" -> virtual;
            case "geometry" -> new ModelDisplay.Geometry(-1, 3, -1, 0, -1, ModelDisplay.Geometry.Reason.NOT_TRACKED);
            case "geometryLevel" -> { levels.add((int) a[0]); yield null; }
            case "onRetire" -> { retired = (Consumer<NativeDisplay.Reason>) a[0]; yield null; }
            case "setBoneOverrides" -> {
                var edits = (Map<String, BoneOverride>) a[0];
                assertEquals(Set.of("bone:head", "bone:arm"), edits.keySet());
                assertEquals(Math.sin(Math.PI / 12), edits.get("bone:head").rotation().y(), 1e-9);
                assertEquals(Math.sqrt(.5), edits.get("bone:arm").rotation().z(), 1e-9);
                poses++;
                yield null;
            }
            case "clearBoneOverrides" -> { clears++; yield null; }
            case "bonePose" -> {
                assertEquals("locator:hand_tip", a[0]);
                var matrix = List.of(1d, 0d, 0d, 10d, 0d, 1d, 0d, 20d, 0d, 0d, 1d, 30d);
                yield new BonePose(NODES.getLast(), 1, .5, matrix, matrix, matrix);
            }
            case "isAlive" -> active;
            case "close" -> {
                assertTrue(active);
                active = false;
                closed++;
                retired.accept(NativeDisplay.Reason.REMOVED);
                yield null;
            }
            default -> throw new AssertionError(m);
        });
    }

    private Server server() {
        var api = proxy(ModelCoreService.class, (p, m, a) -> switch (m.getName()) {
            case "apiVersion" -> 2;
            case "apiRevision" -> revision;
            case "features" -> EnumSet.allOf(ModelCoreService.Feature.class);
            case "packState" -> state;
            case "modelForBackend" -> Optional.of(new ModelInfo("pilot.native", "Pilot", "modelcore:pilot",
                List.of("walk", "idle"), 1));
            case "nativeSampler" -> Optional.of(proxy(NativeSampler.class, (s, method, args) -> {
                assertEquals("boneNodes", method.getName());
                return NODES;
            }));
            case "attach" -> attach(a);
            default -> throw new AssertionError(m);
        });
        var services = proxy(ServicesManager.class, (p, m, a) -> {
            assertEquals("load", m.getName());
            assertSame(ModelCoreService.class, a[0]);
            return api;
        });
        var scheduler = proxy(BukkitScheduler.class, (p, m, a) -> {
            assertEquals("runTaskTimer", m.getName());
            if (reject) throw new IllegalStateException("scheduler rejected marker");
            marker = (Runnable) a[1];
            return proxy(BukkitTask.class, (task, method, args) -> {
                assertEquals("cancel", method.getName());
                cancelled++;
                return null;
            });
        });
        return proxy(Server.class, (p, m, a) -> switch (m.getName()) {
            case "isPrimaryThread" -> true;
            case "getServicesManager" -> services;
            case "getScheduler" -> scheduler;
            default -> throw new AssertionError(m);
        });
    }

    @Test void packagedCallerNegotiatesAndReleasesItsOwnMarkerAndDisplay() throws Exception {
        var server = server();
        var owner = proxy(Plugin.class, (p, m, a) -> {
            assertEquals("getServer", m.getName());
            return server;
        });
        var field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        assertNull(field.get(null));
        field.set(null, server);
        try {
            assertTrue(RuntimePilot.start(owner, viewer).isEmpty());
            revision = 1;
            state = PackState.WAITING;
            assertTrue(RuntimePilot.start(owner, viewer).isEmpty());
            assertEquals(0, created);
            state = PackState.LOADED;
            try (var session = RuntimePilot.start(owner, viewer).orElseThrow()) {
                assertEquals(1, poses);
                marker.run();
                assertEquals(1, particles);
                session.restorePose();
                assertEquals(1, clears);
                session.pose();
                assertEquals(2, poses);
                for (int level : List.of(0, 1, 2, -1)) assertTrue(session.geometryLevel(level));
                assertEquals(List.of(0, 1, 2, -1), levels);
                state = PackState.FAILED;
                marker.run();
                assertEquals(1, particles);
                assertFalse(active);
            }
            assertEquals(1, closed);
            assertEquals(1, cancelled);
            state = PackState.LOADED;
            virtual = false;
            try (var shared = RuntimePilot.start(owner, viewer).orElseThrow()) {
                assertFalse(shared.geometryLevel(1));
                active = false;
                retired.accept(NativeDisplay.Reason.RESOURCE_CHANGED);
            }
            assertEquals(1, closed);
            assertEquals(2, cancelled);
            reject = true;
            var failure = assertThrows(IllegalStateException.class, () -> RuntimePilot.start(owner, viewer));
            assertEquals("scheduler rejected marker", failure.getMessage());
            assertEquals(2, closed);
            assertFalse(active);
        } finally {
            field.set(null, null);
        }
    }
}

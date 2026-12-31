package lab.modelcore;

import java.lang.reflect.Field;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.pack.PackBuilder;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

import static lab.modelcore.PacketDisplaysTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

/** Compile a real rig and exercise the public API and Bukkit handlers against two packet recipients. */
@Isolated
final class PartInteractionsTest {
    private static ArtifactStore.Build build;

    @BeforeAll static void compile(@TempDir Path root) throws Exception {
        var pack = Files.createDirectory(root.resolve("pack"));
        for (String name : List.of("pilot.geo.json", "pilot.animation.json", "pilot.png", "gallery.json"))
            Files.copy(Path.of("examples/runtime/pack", name), pack.resolve(name));
        var output = root.resolve("out");
        PackBuilder.build(root, output, new PackBuilder.Options(1, 900, Duration.ofMinutes(1), 256L << 20,
            root.resolve("cache"), PackBuilder.Profile.MIXED), null);
        build = ArtifactStore.validate(output);
    }

    private static final class Resource extends ItemStack {
        @Override public ItemStack clone() { return new Resource(); }
    }
    private final List<Player> audience = new ArrayList<>();
    private final List<PartHit> hits = new ArrayList<>();
    private long time;
    private int nearby;
    private boolean loaded = true, wall, valid = true;
    private final UUID hostId = UUID.randomUUID();
    private final World world = proxy(World.class, (p, m, a) -> switch (m.getName()) {
        case "getUID" -> new UUID(1, 1);
        case "getName" -> "part-world";
        case "getGameTime" -> time;
        case "getPlayersSeeingChunk" -> audience;
        case "isChunkLoaded" -> loaded;
        case "getNearbyEntities" -> { nearby++; yield List.of(this.host); }
        case "rayTraceBlocks" -> wall ? new RayTraceResult(this.eye.toVector().add(new Vector(0, 0, .5))) : null;
        case "hashCode" -> 11;
        case "equals" -> p == a[0];
        default -> throw new AssertionError(m);
    });
    private final Location at = new Location(world, 0, 0, 0);
    private Location eye = new Location(world, 0, 0, -2);
    private final Entity host = proxy(Entity.class, (p, m, a) -> switch (m.getName()) {
        case "getUniqueId" -> hostId;
        case "getWorld" -> world;
        case "getLocation" -> at.clone();
        case "isValid" -> valid;
        case "isDead" -> false;
        case "hashCode" -> hostId.hashCode();
        case "equals" -> p == a[0];
        default -> throw new AssertionError(m);
    });
    private Player viewer(int id) {
        return proxy(Player.class, (p, m, a) -> switch (m.getName()) {
            case "getUniqueId" -> new UUID(0, id);
            case "isOnline", "isValid", "isChunkSent" -> true;
            case "getWorld" -> world;
            case "getEyeLocation" -> eye.clone();
            case "getLocation" -> a == null ? eye.clone() : ((Location) a[0]).set(eye.getX(), eye.getY(), eye.getZ());
            case "hashCode" -> id;
            case "equals" -> p == a[0];
            default -> throw new AssertionError(m);
        });
    }
    private final Player viewer = viewer(1), second = viewer(2);
    private final YamlConfiguration config = new YamlConfiguration();
    private final Plugin plugin = proxy(Plugin.class, (p, m, a) -> switch (m.getName()) {
        case "getConfig" -> config;
        case "getName", "namespace" -> "parts";
        case "isEnabled" -> true;
        case "getLogger" -> java.util.logging.Logger.getAnonymousLogger();
        case "getServer" -> Bukkit.getServer();
        default -> throw new AssertionError(m);
    });
    private final PacketDisplaysTest.Wire wire = new PacketDisplaysTest().new Wire();
    private Field server;
    private ExternalDisplays displays;
    private ModelCoreService api;
    private PartInteractions parts;
    private PartRuntime listener;
    private PackPublisher packs;

    @BeforeEach void install() throws Exception {
        var manager = proxy(PluginManager.class, (p, m, a) -> {
            if (!m.getName().equals("registerEvents")) throw new AssertionError(m);
            if (a[0] instanceof PartRuntime runtime) listener = runtime;
            return null;
        });
        var field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        assertNull(field.get(null));
        field.set(null, proxy(Server.class, (p, m, a) -> switch (m.getName()) {
            case "isPrimaryThread" -> true;
            case "getPluginManager" -> manager;
            case "getMinecraftVersion" -> "26.3";
            case "getPlayer" -> audience.stream().filter(v -> v.getUniqueId().equals(a[0])).findFirst().orElse(null);
            case "getWorld" -> world;
            default -> throw new AssertionError(m);
        }));
        server = field;
        audience.addAll(List.of(viewer, second));
        packs = new PackPublisher(plugin, wire, ref -> new Resource(), (model, tag) -> new Resource());
        packs.metadata(build);
        displays = new ExternalDisplays(plugin, 64, packs);
        displays.migrate(build.catalog(), build.rigs().keySet());
        api = new ModelCoreServiceImpl(build, null, displays, packs);
        parts = api.partInteractions().orElseThrow();
    }
    @AfterEach void restore() throws Exception {
        try { if (displays != null) displays.clearAll(); }
        finally { if (server != null) server.set(null, null); }
    }
    private void tick() { time++; ModelCoreRuntime.tick(displays, null, packs.virtual); }
    private boolean click(Player player) { return parts.rightClick(player, host, EquipmentSlot.HAND); }

    @Test void movingLidRevealsContentsWithOneDeliveryPerConnectionAndTick() {
        var display = api.placeNative(plugin, at, "pilot", DisplayAnimation.paused(0, 0), 1);
        assertTrue(display.runtimeSupport(ModelCoreService.Feature.PART_INTERACTIONS).supported());
        var pivot = display.bonePose("head");
        eye = new Location(world, pivot.x(), pivot.y(), pivot.z() - 2);
        var lid = PartRegion.box("lid", "head", new BoneBox(-2, -2, -1, 2, 2, 1));
        var contents = PartRegion.sphere("contents", "", pivot.x(), pivot.y(), pivot.z() + .4, .15);
        var binding = parts.bind(plugin, host, display, List.of(contents, lid), 3, (p, id) -> true, hits::add);
        assertFalse(click(viewer)); // Not yet delivered to this connection.
        tick();
        int carriers = wire.next;
        assertTrue(binding.active());
        assertEquals(0, nearby);
        listener.entity(new PlayerInteractEntityEvent(viewer, host, EquipmentSlot.HAND));
        assertFalse(parts.rightClick(viewer, host, EquipmentSlot.OFF_HAND));
        assertTrue(click(second));
        assertEquals(2, hits.size());
        var hit = hits.getFirst();
        assertSame(viewer, hit.player());
        assertSame(display, hit.display());
        assertEquals(hostId, hit.host());
        assertEquals(EquipmentSlot.HAND, hit.hand());
        assertEquals("lid", hit.partId());
        assertEquals(-1, hit.localHit().getZ(), 1e-6);
        assertEquals(hit.worldHit().distance(eye), hit.distance(), 1e-8);
        display.setBoneOverride("head", new BoneOverride(BoneOverride.Mode.ADD,
            new BoneOverride.Translation(12, 0, 0), null, null));
        tick();
        listener.airOrBlock(new PlayerInteractEvent(viewer, Action.RIGHT_CLICK_AIR, null, null,
            org.bukkit.block.BlockFace.SELF, EquipmentSlot.OFF_HAND));
        assertEquals(1, nearby);
        assertEquals(3, hits.size());
        assertEquals("contents", hits.getLast().partId());
        assertEquals(EquipmentSlot.OFF_HAND, hits.getLast().hand());
        assertEquals(2.25, hits.getLast().distance(), 1e-6);
        assertEquals(carriers, wire.next);
        display.remove();
        assertFalse(binding.active());
        assertFalse(click(second));
    }

    @Test void backpackAccessWallRangeViewerAndHostLifetimeAreEnforced() {
        var display = api.placeNative(plugin, at, "pilot", DisplayAnimation.paused(0, 0), 1);
        var pivot = display.bonePose("arm");
        eye = new Location(world, pivot.x(), pivot.y(), pivot.z() - 2);
        var region = PartRegion.sphere("backpack", "arm", 0, 0, 0, 1);
        var binding = parts.bind(plugin, host, display, List.of(region), 3, (p, id) -> p == viewer, hits::add);
        tick();
        assertFalse(click(second));
        wall = true;
        assertFalse(click(viewer));
        wall = false;
        eye.subtract(0, 0, 6);
        assertFalse(click(viewer));
        eye.add(0, 0, 6);
        display.visible(viewer, false);
        assertFalse(click(viewer));
        display.visible(viewer, true);
        tick();
        assertTrue(click(viewer));
        assertEquals("backpack", hits.getFirst().partId());
        assertEquals(-1, hits.getFirst().localHit().getZ(), 1e-6);
        time++;
        loaded = false;
        assertFalse(click(viewer));
        loaded = true;
        assertFalse(binding.active());
        var replacement = parts.bind(plugin, host, display, List.of(region), 3, (p, id) -> true, hits::add);
        binding.close();
        assertTrue(replacement.active());
        valid = false;
        assertFalse(click(viewer));
        assertFalse(replacement.active());
        assertEquals(1, hits.size());
    }

    @Test void singleRayCarrierAcceptsOnlyExplicitFixedRegionsAndApiWithdrawalRetiresThem() {
        var display = api.place(plugin, at, "pilot", DisplayAnimation.paused(0, 0), 2);
        var bad = PartRegion.sphere("head", "head", 0, 0, 0, 1);
        assertThrows(UnsupportedOperationException.class, () ->
            parts.bind(plugin, host, display, List.of(bad), 3, (p, id) -> true, hits::add));
        var fixed = PartRegion.sphere("body", "", 0, 0, 0, .25);
        var binding = parts.bind(plugin, host, display, List.of(fixed), 3, (p, id) -> true, hits::add);
        tick();
        assertTrue(click(viewer));
        assertEquals(1.5, hits.getFirst().distance(), 1e-6);
        var flags = EnumSet.copyOf(displays.modules().enabled());
        flags.remove(RuntimeModules.Key.API);
        displays.modules(new RuntimeModules(flags));
        assertFalse(binding.active());
        assertTrue(api.partInteractions().isEmpty());
        assertFalse(click(second));
        displays.modules(RuntimeModules.DEFAULTS);
        assertNotSame(parts, api.partInteractions().orElseThrow());
    }

    @Test void craftEngineListenerMatchesTheOptionalRuntimeEvent() throws Exception {
        var event = Class.forName("net.momirealms.craftengine.bukkit.api.event.FurnitureInteractEvent");
        var method = CraftPartClicks.class.getMethod("clicked", event);
        assertTrue(method.getAnnotation(org.bukkit.event.EventHandler.class).ignoreCancelled());
    }
}

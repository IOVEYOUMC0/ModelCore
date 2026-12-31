package lab.modelcore;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import lab.modelcore.CompatibilityTrials.Failure;
import lab.modelcore.api.ModelDetails;
import lab.modelcore.api.RenderPlan;
import lab.modelcore.compiler.NativeRig;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import static lab.modelcore.PacketDisplaysTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise private trials through the real display ticker and an instrumented synchronous packet transport. */
@Isolated
final class CompatibilityTrialsTest {
    private record ResourcePath(String path) {}
    private static final class Item extends ItemStack {
        final ResourcePath resource;
        Item(String path) { resource = new ResourcePath(path); }
        @Override public boolean equals(Object other) { return other instanceof Item item && resource.equals(item.resource); }
        @Override public int hashCode() { return resource.hashCode(); }
    }

    @TempDir Path folder;
    private final PacketDisplaysTest.Wire wire = new PacketDisplaysTest().new Wire();
    private final List<Player> online = new ArrayList<>();
    private final Map<Player, World> worlds = new IdentityHashMap<>();
    private final Map<Player, Boolean> canShow = new IdentityHashMap<>();
    private final YamlConfiguration config = new YamlConfiguration();
    private final PackPublisher.Published current = new PackPublisher.Published("a".repeat(40));
    private long time;
    private boolean adminAllowed = true, chunkLoaded = true, chunkSent = true;
    private final World world = world(1);
    private final Player a = addPlayer(1), b = addPlayer(2);
    private final CommandSender admin = proxy(CommandSender.class, (p, m, args) -> switch (m.getName()) {
        case "hasPermission" -> ModelCorePermissions.RELOAD.equals(args[0]) && adminAllowed;
        default -> throw new AssertionError(m);
    });
    private final Server server = proxy(Server.class, (p, m, args) -> switch (m.getName()) {
        case "isPrimaryThread" -> true;
        case "getOnlinePlayers" -> online;
        case "getPlayer" -> online.stream().filter(player -> player.getUniqueId().equals(args[0])).findFirst().orElse(null);
        default -> throw new AssertionError(m);
    });
    private final Plugin plugin = proxy(Plugin.class, (p, m, args) -> switch (m.getName()) {
        case "getServer" -> server;
        case "getConfig" -> config;
        case "getLogger" -> Logger.getAnonymousLogger();
        case "getName", "namespace" -> "modelcore";
        case "isEnabled" -> true;
        default -> throw new AssertionError(m);
    });
    private Field bukkit;
    private ArtifactStore.Build build;
    private PackPublisher packs;
    private ExternalDisplays displays;
    private CompatibilityTrials trials;
    private ModelCoreServiceImpl api;

    @BeforeEach void start() throws Exception {
        bukkit = Bukkit.class.getDeclaredField("server");
        bukkit.setAccessible(true);
        assertNull(bukkit.get(null));
        bukkit.set(null, server);
        var catalog = Catalog.strict(Files.writeString(folder.resolve("models.tsv"), """
            pet\tPet\tmodelcore:item/pet\twalk,ray_only\t2\t1,1\tloop,loop
            pet.native\tPet\tmodelcore:item/pet.native\tidle,walk\t2\t1,1\tloop,loop
            prop\tProp\tmodelcore:item/prop\tstatic\t1\t0\tloop
            shader\tShader\tmodelcore:item/shader\tidle\t1\t0\tloop
            """));
        build = new ArtifactStore.Build(catalog, current, null, Map.of(
            "pet", details("ray", "world", "native_variant"),
            "pet.native", details("native", "world", "vanilla_world", "native_motion"),
            "prop", details("native", "world", "vanilla_world"),
            "shader", details("ray", "world")), Map.of(), Map.of("pet.native", rig()), Map.of());
        install(wire);
    }

    @AfterEach void stop() throws Exception {
        try {
            if (trials != null) trials.close();
            if (packs != null) packs.close();
        } finally {
            if (bukkit != null) bukkit.set(null, null);
        }
    }

    private void install(DisplayPackets transport) {
        packs = new PackPublisher(plugin, transport, Item::new, (model, tag) -> new Item(model.id()));
        packs.metadata(build);
        displays = new ExternalDisplays(plugin, 64, packs);
        api = new ModelCoreServiceImpl(build, null, displays, packs);
        trials = new CompatibilityTrials(plugin, packs, displays, () -> api);
        packs.deploy(PackPublisher.prepare(current, null, null, false));
        assertTrue(packs.confirm(a, current.hash()));
        assertTrue(packs.confirm(b, current.hash()));
    }

    private Player addPlayer(int number) {
        var id = new UUID(0, number);
        var player = proxy(Player.class, (p, m, args) -> switch (m.getName()) {
            case "getUniqueId" -> id;
            case "isOnline" -> true; // Also simulates a stale wrapper that still reports online during a reconnect.
            case "getWorld" -> worlds.get(p);
            case "getLocation" -> new Location(worlds.get(p), 0, 10, 0);
            case "isChunkSent" -> chunkSent;
            case "hasPermission" -> args[0].equals(ModelCorePermissions.WORLD) && canShow.get(p);
            case "hashCode" -> id.hashCode();
            case "equals" -> args[0] instanceof Player other && id.equals(other.getUniqueId());
            default -> throw new AssertionError(m);
        });
        online.add(player);
        worlds.put(player, world);
        canShow.put(player, true);
        return player;
    }

    private World world(int number) {
        return proxy(World.class, (p, m, args) -> switch (m.getName()) {
            case "getGameTime" -> time;
            case "getUID" -> new UUID(number, 0);
            case "getName" -> "world" + number;
            case "isChunkLoaded" -> chunkLoaded;
            case "getPlayersSeeingChunk" -> online.stream().filter(player -> worlds.get(player) == p).toList();
            case "equals" -> p == args[0];
            case "hashCode" -> number;
            default -> throw new AssertionError(m);
        });
    }

    private static ModelDetails details(String backend, String... capabilities) {
        return new ModelDetails(backend, Set.of(capabilities), new ModelDetails.Bounds(-1, 0, -1, 1, 2, 1),
            "test", "test", 0, List.of());
    }

    private static NativeRig rig() {
        var bytes = ByteBuffer.allocate(3 * (8 + 28));
        for (double phase : new double[]{0, .5, 1}) {
            bytes.putDouble(phase).putFloat(phase == .5 ? 1 : 0);
            for (int i = 0; i < 5; i++) bytes.putFloat(0);
            bytes.putFloat(1);
        }
        String moving = Base64.getEncoder().encodeToString(bytes.array());
        bytes.putFloat(8 + 28 + 8, 0);
        String idle = Base64.getEncoder().encodeToString(bytes.array());
        return NativeRig.read(Map.of("input_cubes", 1, "animations", List.of("idle", "walk"), "native_motion",
            Map.of("version", NativeRig.VERSION, "parts", List.of(List.of(0)), "tracks", List.of(idle, moving))));
    }

    private void tick() {
        time++;
        trials.tick();
        ModelCoreRuntime.tick(displays, null, packs.virtual);
    }

    private void reject(Failure failure, Runnable call) {
        assertEquals(failure, assertThrows(CompatibilityTrials.Rejected.class, call::run).failure);
    }

    @Test void withdrawalIsScopedToTheSourceAndOwnerEvenForUnmanagedRayCarriers() {
        Plugin consumer=proxy(Plugin.class,(p,m,args)->switch(m.getName()) {
            case "isEnabled" -> true;
            case "getName" -> "Plugin";
            default -> throw new AssertionError(m);
        });
        var mine=api.previewPrivately(consumer,a,"pet","walk");
        var separate=api.previewPrivately(plugin,b,"shader","idle");
        trials.reset(a);
        tick();
        assertTrue(mine.active());
        trials.withdraw(Set.of("pet","pet.native"));
        assertFalse(mine.active());
        assertTrue(separate.active());
        var second=api.previewPrivately(consumer,a,"pet","walk");
        mine.close();
        assertTrue(second.active());
        trials.disabled(new org.bukkit.event.server.PluginDisableEvent(consumer));
        assertFalse(second.active());
        var third=api.previewPrivately(consumer,a,"pet","walk");
        trials.withdrawApi();
        assertFalse(third.active());
        assertTrue(separate.active());
        canShow.put(b,false);
        assertFalse(api.renderPlan(b,"shader",lab.modelcore.api.SceneCapabilities.Target.WORLD,
            lab.modelcore.api.Components.Style.NONE).available());
        tick();
        assertFalse(separate.active());
        assertFalse(RenderPlan.resolve(api,RenderPlan.Mode.QUALITY,lab.modelcore.api.SceneCapabilities.Target.WORLD,
            "pet",lab.modelcore.api.PackState.UNMANAGED,lab.modelcore.api.Components.Style.NONE,true).available());
    }

    @Test void modeChangesArePrivateAndPreserveThePriorPreviewOnFailure() {
        var original=trials.preview(plugin,a,"pet","walk",null);
        assertEquals(RenderPlan.Backend.RAY,original.plan().actual());
        for(int i=0;i<7;i++) tick();
        assertEquals(.35,original.progress(),1e-7);
        assertFalse(wire.read(a).isEmpty());
        assertTrue(wire.read(b).isEmpty());
        var switched=trials.change(a,RenderPlan.Mode.PERFORMANCE);
        assertEquals(RenderPlan.Backend.NATIVE,switched.plan().actual());
        assertEquals(.35,switched.progress(),1e-7);
        assertFalse(original.active());
        original.close();
        tick();
        assertTrue(switched.active());
        assertEquals(.4,switched.progress(),1e-7);
        assertEquals(RenderPlan.Mode.QUALITY,packs.preferences.mode(b));
        assertTrue(wire.read(b).isEmpty());
        assertFalse(trials.preferred(a));
        var quality=trials.change(a,RenderPlan.Mode.QUALITY);
        assertEquals(.4,quality.progress(),1e-7);
        assertEquals(0,displays.nativeDisplays.size());
        var only=trials.preview(plugin,a,"shader","idle",null);
        assertThrows(UnsupportedOperationException.class,()->trials.change(a,RenderPlan.Mode.COMPATIBILITY));
        assertTrue(only.active());
        assertEquals(RenderPlan.Mode.QUALITY,packs.preferences.mode(a));
        assertEquals(1,packs.virtual.size());
        assertTrue(wire.read(b).isEmpty());
        only.close();
        only.close();
        assertEquals(0,packs.virtual.size());
        trials.change(a,RenderPlan.Mode.COMPATIBILITY);
        packs.preferences.settings(new RenderPreferences.Settings(RenderPlan.Mode.PERFORMANCE,false));
        reject(Failure.AUTHORITY,()->trials.change(a,RenderPlan.Mode.QUALITY));
        assertEquals(RenderPlan.Mode.PERFORMANCE,packs.preferences.mode(a));
        packs.preferences.settings(new RenderPreferences.Settings(RenderPlan.Mode.QUALITY,true));
        assertEquals(RenderPlan.Mode.QUALITY,packs.preferences.mode(a));
    }

    @Test void privateAnimatedTrialRequiresConsentAndPreferenceCanPlayAnotherNativeModel() {
        reject(Failure.PREFERENCE, () -> trials.show(a, "pet", "walk"));
        var invite = trials.offer(admin, a, "pet", "0");
        assertEquals("walk", invite.action());
        reject(Failure.STALE, () -> trials.accept(b, invite.token()));
        assertEquals(0, packs.virtual.size());
        var started = trials.accept(a, invite.token());
        assertEquals("pet.native", started.model());
        assertEquals("walk", started.action());
        assertFalse(trials.preferred(a));
        reject(Failure.NOT_DELIVERED, () -> trials.confirm(a, started.token()));
        tick();
        var messages = wire.read(a);
        var add = messages.stream().filter(PacketDisplaysTest.Add.class::isInstance).map(PacketDisplaysTest.Add.class::cast)
            .findFirst().orElseThrow();
        assertTrue(messages.stream().filter(PacketDisplaysTest.Data.class::isInstance).map(PacketDisplaysTest.Data.class::cast)
            .anyMatch(data -> data.id() == add.id() && data.state().item().equals(new Item(NativeRig.path("pet.native", 0)))));
        for (int i = 0; i < 15; i++) tick();
        assertTrue(wire.read(a).stream().filter(PacketDisplaysTest.Data.class::isInstance).map(PacketDisplaysTest.Data.class::cast)
            .anyMatch(data -> data.id() == add.id() && data.state().transform().getTranslation().x > .1f));
        assertTrue(wire.read(b).isEmpty());
        reject(Failure.STALE, () -> trials.confirm(b, started.token()));
        trials.confirm(a, started.token());
        assertTrue(trials.preferred(a));
        assertFalse(trials.preferred(b));
        assertEquals(0, displays.nativeDisplays.size());
        assertTrue(wire.read(a).stream().anyMatch(PacketDisplaysTest.Remove.class::isInstance));

        var shown = trials.show(a, "prop", "static");
        assertNull(shown.token());
        tick();
        assertTrue(wire.read(a).stream().filter(PacketDisplaysTest.Data.class::isInstance).map(PacketDisplaysTest.Data.class::cast)
            .anyMatch(data -> data.state().item().equals(new Item("prop"))));
        assertTrue(wire.read(b).isEmpty());
        trials.reset(a);
        assertTrue(wire.read(a).stream().anyMatch(PacketDisplaysTest.Remove.class::isInstance));
        reject(Failure.PREFERENCE, () -> trials.show(a, "prop", "static"));
    }

    @Test void preflightRejectsAnUnavailableActionPackModuleAndNonPrivateTransport() {
        reject(Failure.ACTION, () -> trials.offer(admin, a, "pet", "ray_only"));
        reject(Failure.ACTION, () -> trials.offer(admin, a, "prop", "walk"));
        reject(Failure.NATIVE, () -> trials.offer(admin, a, "shader", null));
        var invite = trials.offer(admin, a, "pet", null);
        chunkSent = false;
        reject(Failure.CHUNK, () -> trials.accept(a, invite.token()));
        chunkSent = true;
        chunkLoaded = false;
        reject(Failure.CHUNK, () -> trials.accept(a, invite.token()));
        chunkLoaded = true;
        packs.deploy(PackPublisher.prepare(new PackPublisher.Published("b".repeat(40)), null, null, false));
        reject(Failure.PACK, () -> trials.accept(a, invite.token()));
        assertEquals(0, packs.virtual.size());
        var active = EnumSet.copyOf(RuntimeModules.DEFAULTS.enabled());
        active.remove(RuntimeModules.Key.WORLD);
        displays.modules(new RuntimeModules(active));
        reject(Failure.MODULE_DISABLED, () -> trials.offer(admin, a, "pet", null));
        trials.close();
        packs.close();
        install(null);
        reject(Failure.TRANSPORT, () -> trials.offer(admin, a, "pet", null));
        assertTrue(wire.read(a).isEmpty());
        assertTrue(wire.read(b).isEmpty());
    }

    @Test void staleAuthorityAndConnectionsCannotConfirmOrContinuePrivateDisplays() {
        var invitation = trials.offer(admin, a, "pet", "walk");
        adminAllowed = false;
        reject(Failure.AUTHORITY, () -> trials.accept(a, invitation.token()));
        adminAllowed = true;
        var started = trials.accept(a, invitation.token());
        tick();
        assertFalse(wire.read(a).isEmpty());
        adminAllowed = false;
        reject(Failure.AUTHORITY, () -> trials.confirm(a, started.token()));
        tick();
        assertEquals(0, packs.virtual.size());
        assertTrue(wire.read(a).stream().anyMatch(PacketDisplaysTest.Remove.class::isInstance));
        adminAllowed = true;
        var retry = trials.offer(admin, a, "prop", null);
        var second = trials.accept(a, retry.token());
        tick();
        trials.confirm(a, second.token());
        wire.read(a);
        trials.show(a, "prop", null);
        tick();
        wire.read(a);
        canShow.put(a, false);
        tick();
        assertTrue(wire.read(a).stream().anyMatch(PacketDisplaysTest.Remove.class::isInstance));
        reject(Failure.AUTHORITY, () -> trials.show(a, "prop", null));
        canShow.put(a, true);

        var reconnectOffer = trials.offer(admin, a, "prop", null);
        online.remove(a);
        Player reconnect = addPlayer(1);
        reject(Failure.STALE, () -> trials.accept(reconnect, reconnectOffer.token()));
        assertFalse(trials.preferred(reconnect));
        reject(Failure.PREFERENCE, () -> trials.show(reconnect, "prop", null));
        tick();
        assertEquals(0, packs.virtual.size());
        assertTrue(wire.read(reconnect).isEmpty());
        assertTrue(wire.read(b).isEmpty());
    }

    @Test void expiredReplacedUndeliveredAndCrossWorldTrialsCannotBeConfirmed() {
        var expired = trials.offer(admin, a, "prop", null);
        for (int i = 0; i < CompatibilityTrials.INVITATION_TICKS; i++) trials.tick();
        reject(Failure.STALE, () -> trials.accept(a, expired.token()));
        var old = trials.accept(a, trials.offer(admin, a, "prop", null).token());
        var current = trials.accept(a, trials.offer(admin, a, "prop", null).token());
        reject(Failure.STALE, () -> trials.confirm(a, old.token()));
        wire.reject = a;
        tick();
        reject(Failure.NOT_DELIVERED, () -> trials.confirm(a, current.token()));
        wire.reject = null;
        assertTrue(wire.read(b).isEmpty());
        for (int i = 0; i < CompatibilityTrials.TRIAL_TICKS; i++) trials.tick();
        assertEquals(0, packs.virtual.size());
        reject(Failure.STALE, () -> trials.confirm(a, current.token()));

        var crossing = trials.accept(a, trials.offer(admin, a, "prop", null).token());
        tick();
        worlds.put(a, world(2));
        trials.changedWorld(new PlayerChangedWorldEvent(a, world));
        assertEquals(0, packs.virtual.size());
        reject(Failure.STALE, () -> trials.confirm(a, crossing.token()));
        assertFalse(trials.preferred(a));
    }
}

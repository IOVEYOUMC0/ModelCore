package lab.modelcore;

import java.util.logging.Level;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/** Persistent entity owners with generation-specific catalogs and GUI listeners. */
final class ModelCoreRuntime {
    private final Plugin plugin;
    private final PackPublisher packs;
    private final WorldPreview world;
    private final ExternalDisplays external;
    private volatile ModelCoreServiceImpl api;
    private BukkitTask ticker;

    ModelCoreRuntime(Plugin plugin) {
        this.plugin = plugin;
        packs = new PackPublisher(plugin,DisplayPackets.open(plugin));
        external = new ExternalDisplays(plugin, plugin.getConfig().getInt("api.max-displays-per-plugin", 256), packs);
        world = new WorldPreview(plugin, packs, external.nativeDisplays);
    }

    void start(Catalog catalog) {
        var manager = plugin.getServer().getPluginManager();
        var sessions = new PreviewSessions(plugin, catalog, packs);
        if (PreviewSessions.MISSING_API != null) plugin.getLogger().info(sessions.unavailable());
        api = new ModelCoreServiceImpl(ArtifactStore.Build.local(catalog), sessions, external, packs);
        manager.registerEvents(packs, plugin);
        sessions.register();
        manager.registerEvents(world, plugin);
        manager.registerEvents(external, plugin);
        external.migrate(catalog);
        ticker = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> tick(external, world, packs.virtual), 1, 1);
    }

    static void tick(ExternalDisplays external, WorldPreview world, PacketDisplays packets) {
        // Resolve host movement before checking chunk visibility and choosing an animation LOD.
        // The previously occupied chunk can already be unloaded when the host teleports.
        external.updateAttachments();
        try {
            if (packets != null) packets.begin();
            external.tick();
            world.tick();
        } finally {
            if (packets != null) packets.flush();
        }
    }

    void reload(ArtifactStore.Build build, PackPublisher.Delivery delivery) {
        var previous=api.current().build();
        // The disk install still runs, so a rebuild repairs damaged published files.
        // Avoid retiring open previews and playback sessions on an identical deployment.
        if (build.sameArtifacts(previous) && packs.unchanged(delivery)) return;
        var old = sessions();
        var sessions = new PreviewSessions(plugin, build.catalog().previews(build.details()), packs,
            build.module() == null || !build.module().nativeOnly());
        var snapshot = ModelCoreServiceImpl.snapshot(build, sessions, external, packs);
        sessions.register();
        api.publish(snapshot);
        packs.metadata(build);
        // Past the commit point. Cleanup and individual network failures cannot roll back a visible generation.
        retire(() -> packs.deploy(delivery));
        retire(old::unregister);
        retire(() -> world.clear(null));
        retire(() -> external.nativeDisplays.migrate(previous,build));
        retire(() -> external.migrate(build.catalog(),build.rigs().keySet()));
    }

    private void retire(Runnable action) {
        try { action.run(); }
        catch (RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.SEVERE, "ModelCore post-commit cleanup or delivery failed", e);
        }
    }

    void stop() {
        if (ticker != null) ticker.cancel();
        if (api != null) {
            var old = sessions();
            api.close();
            retire(old::unregister);
        }
        retire(external::clearAll);
        retire(() -> world.clear(null));
        retire(packs::close);
        HandlerList.unregisterAll(external);
        HandlerList.unregisterAll(world);
        HandlerList.unregisterAll(packs);
    }

    void waiting() { packs.waiting(); }
    Catalog catalog() { return api.current().build().catalog(); }
    PreviewSessions sessions() { return api.current().sessions(); }
    WorldPreview world() { return world; }
    ModelCoreServiceImpl api() { return api; }
}

package lab.modelcore;

import java.util.logging.Level;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import lab.modelcore.RuntimeDiagnosis.Fact;
import lab.modelcore.api.ModelDisplay;
import lab.modelcore.api.NativeDisplay.Representation;
import lab.modelcore.api.RuntimeSupport;
import lab.modelcore.render.packet.DeliveryPolicy;
import org.bukkit.entity.Player;
import lab.modelcore.RuntimeModules.Key;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;

/** Persistent entity owners with generation-specific catalogs and GUI listeners. */
final class ModelCoreRuntime {
    private final Plugin plugin;
    private final PackPublisher packs;
    private final WorldPreview world;
    private final CompatibilityTrials compatibility;
    private final ExternalDisplays external;
    private final TemplateRegistry templates;
    private volatile ConverterService converter;
    private volatile ModelCoreServiceImpl api;
    private ModelCoreServiceImpl exported;
    private final boolean furniture;
    private RegionalRuntime regions;
    private Runnable stopTicker;

    ModelCoreRuntime(Plugin plugin) { this(plugin,false); }

    ModelCoreRuntime(Plugin plugin,boolean furniture) {
        this.plugin = plugin;
        this.furniture=furniture;
        packs = new PackPublisher(plugin,DisplayPackets.open(plugin),DeliveryPolicy.read(plugin.getConfig()),
            plugin.getConfig().getDouble("api.max-culling-extent",128));
        packs.trace=plugin.getConfig().getBoolean("converter.resource-pack.trace",false);
        external = new ExternalDisplays(plugin, plugin.getConfig().getInt("api.max-displays-per-plugin", 256), packs);
        world = new WorldPreview(plugin, packs, external.nativeDisplays);
        templates = new TemplateRegistry(plugin);
        compatibility = new CompatibilityTrials(plugin, packs, external, () -> api);
    }

    void start(Catalog catalog,ConverterService converter) {
        this.converter = converter;
        var manager = plugin.getServer().getPluginManager();
        var sessions = new PreviewSessions(plugin,catalog,packs,modules().on(Key.PREVIEW) && !RuntimeThreads.REGIONS,
            () -> message("diagnosis.menu"));
        if (PreviewSessions.MISSING_API != null) plugin.getLogger().info(sessions.unavailable());
        try {
            templates.reload();
        } catch (IOException | RuntimeException | LinkageError | AssertionError error) {
            plugin.getLogger().log(Level.WARNING, "模板配置未能载入，已保留空模板状态。", error);
        }
        api = new ModelCoreServiceImpl(ModelCoreServiceImpl.snapshot(ArtifactStore.Build.local(catalog),sessions,
            external,packs),converter,templates,true);
        manager.registerEvents(packs, plugin);
        if(RuntimeThreads.REGIONS) {
            regions=new RegionalRuntime(plugin,packs,api,VanillaPackets::new);
            manager.registerEvents(regions,plugin);
            for(var player:plugin.getServer().getOnlinePlayers())
                RuntimeThreads.later(plugin,player,()->packs.virtual.joined(player));
            stopTicker=RuntimeThreads.ticker(plugin,regions::sweep);
            return;
        }
        sessions.register();
        if(modules().on(Key.WORLD)) registerWorldListeners();
        external.migrate(catalog);
        updateTicker(modules());
    }

    private void registerWorldListeners() {
        var manager = plugin.getServer().getPluginManager();
        manager.registerEvents(world, plugin);
        if (packs.virtual != null) manager.registerEvents(compatibility, plugin);
    }

    private void unregisterWorldListeners() {
        HandlerList.unregisterAll(world);
        HandlerList.unregisterAll(compatibility);
    }

    RuntimeModules modules() { return external.modules(); }

    private void updateTicker(RuntimeModules flags) {
        boolean needed=furniture || flags.on(Key.WORLD) || flags.sync();
        if(needed && stopTicker==null) {
            plugin.getServer().getPluginManager().registerEvents(external,plugin);
            try {
                stopTicker=RuntimeThreads.ticker(plugin,()->{
                    if(packs.costs.active()) packs.costs.beginTick();
                    compatibility.tick();
                    if(packs.costs.active() && sessions().menus()!=null) sessions().menus().sampleCosts(packs.costs);
                    tick(external,modules().on(Key.WORLD)?world:null,packs.virtual);
                });
            } catch(RuntimeException | Error error) { HandlerList.unregisterAll(external); throw error; }
        } else if(!needed && stopTicker!=null) {
            stopTicker.run();
            stopTicker=null;
            HandlerList.unregisterAll(external);
        }
    }

    SceneCosts costs() { return packs.costs; }
    RenderPreferences renderPreferences() { return packs.preferences; }
    DeliveryPolicy deliveryPolicy() { return packs.policy; }
    RenderProfiles profiles() { return packs.virtual==null?RenderProfiles.EMPTY:packs.virtual.profiles(); }
    void validateProfiles(RenderProfiles value) {
        if(packs.virtual==null) return;
        if(RuntimeThreads.REGIONS && !profiles().equals(value))
            throw new IllegalArgumentException("Restart to update render-profiles on a regional server");
        packs.virtual.validateProfiles(value);
    }
    void profiles(RenderProfiles value) { if(packs.virtual!=null) packs.virtual.profiles(value); }
    boolean packetDisplays() { return packs.virtual!=null; }
    String moduleStatus() {
        var delivery=packs.virtual==null?"Bukkit":packs.virtual.craftEngineActive()?"CraftEngine":"Paper";
        return message("modules.status",Map.of("disabled",modules().disabled(),"transport",delivery));
    }

    void apply(RuntimeModules next,TemplateRegistry.State definitions,Runnable commit) {
        ExternalDisplays.requireMain();
        var previous=modules();
        if(previous.equals(next)) return;
        if(RuntimeThreads.REGIONS) throw new IllegalStateException(message("modules.regions"));
        var before=api.current();
        var old=before.sessions();
        var build=before.build();
        PreviewSessions replacement=null;
        if(previous.on(Key.PREVIEW)!=next.on(Key.PREVIEW))
            replacement=new PreviewSessions(plugin,old.catalog(),packs,next.on(Key.PREVIEW) &&
                (build.module()==null || !build.module().nativeOnly()), () -> message("diagnosis.menu"));
        boolean registerWorld=!previous.on(Key.WORLD) && next.on(Key.WORLD);
        try {
            if(replacement!=null) replacement.register();
            if(registerWorld) registerWorldListeners();
            updateTicker(next);
        } catch(RuntimeException | LinkageError error) {
            if(replacement!=null) replacement.unregister();
            if(registerWorld) unregisterWorldListeners();
            throw error;
        }
        // Publish all gates before dispatching lifecycle callbacks. Unrelated sessions retain
        // their snapshot, playback generation, transport IDs and controller state.
        if(replacement!=null) {
            var updated=new ModelCoreServiceImpl.Snapshot(build,replacement,external,packs,before.models());
            api.preview(updated);
            if(exported!=null) exported.preview(updated);
        }
        if(previous.on(Key.TEMPLATES)!=next.on(Key.TEMPLATES)) templates.install(definitions);
        if(previous.on(Key.PACKETS)!=next.on(Key.PACKETS) && packs.virtual!=null) packs.virtual.craftEngine(next.on(Key.PACKETS));
        if(!next.on(Key.API) && exported!=null) { exported.close(); exported=null; }
        commit.run();
        external.modules(next,()->{
            if(previous.on(Key.WORLD) && !next.on(Key.WORLD)) {
                unregisterWorldListeners();
                retire(compatibility::clear);
                retire(()->world.clear(null));
            }
        });
        if(replacement!=null) retire(old::unregister);
        else if(previous.on(Key.API) && !next.on(Key.API) && old.standalone()!=null) retire(old.standalone()::withdraw);
        if(previous.on(Key.API) && !next.on(Key.API)) {
            retire(compatibility::withdrawApi);
            if(old.menus()!=null) retire(old.menus()::withdraw);
        }
        if(!previous.on(Key.CONVERTER) && next.on(Key.CONVERTER)) converter.enableSources();
    }

    static void tick(ExternalDisplays external, WorldPreview world, PacketDisplays packets) {
        // Resolve host movement before checking chunk visibility and choosing an animation LOD.
        // The previously occupied chunk can already be unloaded when the host teleports.
        external.updateAttachments();
        external.nativeDisplays.moveChildren();
        try {
            if (packets != null) packets.begin();
            if(external.modules().sync()) external.animationSync.tick();
            external.tick();
            if(world!=null) world.tick();
        } finally {
            if (packets != null) packets.flush();
            external.afterFlush();
            external.finishCosts();
        }
    }

    void reload(ArtifactStore.Build build, PackPublisher.Delivery delivery) {
        if(RuntimeThreads.REGIONS && !org.bukkit.Bukkit.isGlobalTickThread())
            throw new IllegalStateException("Publish a Folia deployment on the global region scheduler");
        publish(build, delivery);
    }

    private void publish(ArtifactStore.Build build, PackPublisher.Delivery delivery) {
        var previous=api.current().build();
        // The worker hashes unchanged deployments. A fresh install repairs damaged published files.
        // Avoid retiring open previews and playback sessions on an identical deployment.
        if (!previous.catalog().filtered() && build.sameArtifacts(previous) && packs.unchanged(delivery)) {
            if(external.furniture!=null) external.furniture.published();
            return;
        }
        var old = sessions();
        var sessions = new PreviewSessions(plugin, build.catalog().previews(build.details()), packs,
            modules().on(Key.PREVIEW) && regions==null && (build.module() == null || !build.module().nativeOnly()),
            () -> message("diagnosis.menu"));
        var snapshot = ModelCoreServiceImpl.snapshot(build, sessions, external, packs);
        if(regions!=null) {
            regions.publish(()->{
                api.publish(snapshot);
                packs.metadata(build);
                retire(()->packs.deploy(delivery));
            });
            return;
        }
        sessions.register();
        api.publish(snapshot);
        if(exported!=null) exported.publish(snapshot);
        packs.metadata(build);
        // Past the commit point. Cleanup and individual network failures cannot roll back a visible generation.
        retire(compatibility::invalidate);
        retire(() -> packs.deploy(delivery));
        retire(old::unregister);
        retire(() -> world.clear(null));
        retire(() -> external.nativeDisplays.migrate(previous,build));
        retire(() -> external.migrate(build.catalog(),build.rigs().keySet()));
        if(external.furniture!=null) retire(external.furniture::published);
    }

    private void retire(Runnable action) {
        try { action.run(); }
        catch (RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.SEVERE, "ModelCore post-commit cleanup or delivery failed", e);
        }
    }

    void withdrawResources(Set<String> keys) {
        var snapshot=api.current();
        var ids=new LinkedHashSet<String>();
        for(var key:keys) {
            String id=Catalog.physical(key);
            ids.add(id);
            ids.add(id+".native");
            ids.addAll(snapshot.build().libraries().getOrDefault(id,List.of()));
        }
        snapshot.build().catalog().withdraw(ids);
        snapshot.sessions().catalog().withdraw(ids);
        retire(()->snapshot.sessions().withdraw(ids));
        retire(()->compatibility.withdraw(ids));
        retire(()->external.withdraw(ids));
        retire(()->world.withdraw(ids));
    }

    void stop() {
        if (stopTicker != null) stopTicker.run();
        if(regions!=null) retire(regions::close);
        if (api != null) {
            var old = sessions();
            if(exported!=null) { exported.close(); exported=null; }
            api.close();
            retire(old::unregister);
        }
        retire(compatibility::close);
        retire(external::clearAll);
        retire(() -> world.clear(null));
        retire(packs::close);
        HandlerList.unregisterAll(external);
        unregisterWorldListeners();
        HandlerList.unregisterAll(packs);
    }

    void waiting() { packs.waiting(); }
    void catalogFailed() {
        if(external.furniture!=null) external.furniture.unavailable();
    }
    void reloadTemplates() throws IOException { templates.reload(); }
    CompletionStage<Void> reloadTemplatesAsync() {
        var worker = converter;
        if (worker == null) return CompletableFuture.failedFuture(new IllegalStateException("ModelCore converter is unavailable"));
        return worker.prepare(() -> {
            templates.reload();
            return null;
        }).thenApply(ignored -> null);
    }
    TemplateRegistry templates() { return templates; }
    java.util.List<String> animationStatus(org.bukkit.entity.Player viewer) {
        ExternalDisplays.requireMain();
        return external.nativeDisplays.diagnostics(viewer,templates);
    }
    private Set<String> diagnosisModels(ModelCoreServiceImpl.Snapshot snapshot, int index) {
        if (index < 0) return Set.of();
        String id = snapshot.models().get(index).id();
        var models = new LinkedHashSet<>(packs.actionPages(id));
        int vanilla = snapshot.nativeIndex(id);
        if (vanilla >= 0) models.addAll(packs.actionPages(snapshot.models().get(vanilla).id()));
        return models;
    }

    List<String> diagnosisIds(String modelId) {
        ExternalDisplays.requireMain();
        var snapshot = api.current();
        var models = diagnosisModels(snapshot, snapshot.index(modelId));
        if (models.isEmpty()) return List.of();
        var ids = new ArrayList<String>();
        external.diagnosisIds(models, ids, 30);
        world.diagnosisIds(models, ids, 30);
        return List.copyOf(ids);
    }

    List<String> diagnosisClips(String modelId) {
        var snapshot = api.current();
        int index = snapshot.index(modelId);
        if (index < 0) return List.of();
        return packs.actionPages(snapshot.models().get(index).id()).stream()
            .map(snapshot.build().catalog()::find).filter(i -> i >= 0)
            .flatMap(i -> snapshot.build().catalog().get(i).clips().stream()).distinct().toList();
    }

    RuntimeDiagnosis diagnose(Player viewer, String modelId, String selector, String clip, Representation requestedView) {
        ExternalDisplays.requireMain();
        if (viewer != null && !RuntimeThreads.connected(plugin, viewer)) viewer = null;
        var snapshot = api.current();
        var build = snapshot.build();
        int index = snapshot.index(modelId);
        var model = index < 0 ? null : build.catalog().get(index);
        var detail = model == null ? null : build.details().get(model.id());
        var support = model == null ? RuntimeSupport.unsupported("Model unavailable")
            : api.runtimeSupport(model.id(), ModelDisplay.Renderer.CATALOG, RuntimeDiagnosis.PREFLIGHT);
        var action = new RuntimeDiagnosis.Action(Fact.UNKNOWN, null);
        if (model != null && clip != null) {
            try {
                var match = packs.action(model, clip);
                action = new RuntimeDiagnosis.Action(Fact.YES, match.model().clips().get(match.choice().animation()));
            } catch (IllegalArgumentException missingOrAmbiguous) {
                action = new RuntimeDiagnosis.Action(Fact.NO, null);
            }
        }
        RuntimeDiagnosis.Instance live = null;
        if (model != null && selector != null) {
            var models = diagnosisModels(snapshot, index);
            live = external.diagnose(viewer, models, selector);
            if (live == null) live = world.diagnose(viewer, models, selector);
        }
        var view = new RuntimeDiagnosis.View(requestedView, requestedView == null || live == null ? Fact.UNKNOWN
            : Fact.of(live.available().contains(requestedView)));
        return new RuntimeDiagnosis(viewer != null, model == null ? null : model.id(), detail == null ? null : detail.backend(),
            detail == null ? Fact.UNKNOWN : Fact.of(detail.supportsWorld()), diagnosisClips(modelId).size(), action,
            modules(), packs.observe(viewer, build.pack()), support, selector != null, live, view);
    }

    String status() {
        if(regions!=null) return templates.message("folia.status",regions.status());
        ExternalDisplays.requireMain();
        var nativeViews=external.nativeDisplays;
        return templates.message("admin.status",Map.of("bindings",external.bindings.activeCount(),
            "instances",nativeViews.instances(),"parts",nativeViews.size(),"controllers",nativeViews.controllers()));
    }
    String message(String key, Object... arguments) { return templates.message(key, arguments); }
    String message(String key, Map<String, ?> arguments) { return templates.message(key, arguments); }
    Plugin plugin() { return plugin; }
    CompatibilityTrials compatibility() { return compatibility; }
    Catalog catalog() { return api.current().build().catalog(); }
    PreviewSessions sessions() { return api.current().sessions(); }
    WorldPreview world() { return world; }
    ModelCoreServiceImpl api() { return api; }
    lab.modelcore.api.ModelCoreService service() {
        modules().require(Key.API);
        if(regions!=null) return regions.service;
        if(exported==null) exported=api.export();
        return exported;
    }
}

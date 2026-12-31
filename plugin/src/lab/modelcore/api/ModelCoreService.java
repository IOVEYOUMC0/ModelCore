package lab.modelcore.api;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * Public runtime service registered in Bukkit's {@code ServicesManager}.
 *
 * <p>Catalog queries are immutable and may run on any thread. Methods that open a player interface, create game
 * entities, or touch their state require the server's primary thread. The service operates only on models already
 * compiled into the active resource pack and catalog. Resource registrations enter that catalog
 * after a successful combined build and publication.
 */
public interface ModelCoreService {
    int API_VERSION = 2;
    int API_REVISION = 6;

    int apiVersion();

    /**
     * Thread-safe. Early API 2 runtimes lack this symbol. Probe it by name before
     * loading an adapter compiled against this revision. Older service providers
     * running with the current interface opt in by overriding this method.
     */
    default int apiRevision() { return 0; }

    /** Feature discovery is independent of the API major version. */
    enum Feature {
        CPU_MOLANG, CPU_LAYERS, CPU_BONE_CONTROL, ANIMATION_TIMELINE, CLIP_PAGES,
        ISOLATED_PREVIEW, GUI_SLOT, FOLIA, CPU_TRANSITION, IMPORT_STATISTICS, MODEL_TOOLTIP,
        MODEL_DISPLAY, ENTITY_ATTACHMENT, NATIVE_BONE_CONTROL, GEOMETRY_LOD,
        RUNTIME_ANIMATION, ENTITY_BINDING, ENTITY_REPLACEMENT, PERSISTENT_BINDING,
        ANIMATION_SYNC, BONE_POINTS, CHANNEL_MASKS, BONE_SPRINGS, DYNAMIC_ATTACHMENTS, VIEWER_APPEARANCE, HOSTED_MODELS,
        MODEL_ROLES, PART_INTERACTIONS, MENU_PREVIEW, COMPONENT_SELECTION, PLUGIN_RESOURCES, PRIVATE_PREVIEW
    }
    default java.util.Set<Feature> features() { return java.util.Set.of(); }

    /** Paper only, with the converter enabled. No extraction into the owner's data directory. */
    default ModelResources registerResources(Plugin owner, ModelResources.Source source) {
        throw new UnsupportedOperationException("Plugin resource registration unavailable");
    }

    enum MenuAvailability { READY, DISABLED, OFFLINE, DENIED, MISSING_MODEL, PACK_REQUIRED, UNSUPPORTED }

    /** Main-thread preflight for the requested portrait. The open operation rechecks access for all cards. */
    default MenuAvailability menuAvailability(Player viewer,String model,ModelAccessProvider access) {
        if(!features().contains(Feature.MENU_PREVIEW)) return MenuAvailability.DISABLED;
        if(!viewer.isOnline()) return MenuAvailability.OFFLINE;
        if(!viewer.hasPermission("modelcore.preview")) return MenuAvailability.DENIED;
        var entry=model(model);
        if(entry.isEmpty()) return MenuAvailability.MISSING_MODEL;
        if(!access.allowed(viewer,entry.get().id())) return MenuAvailability.DENIED;
        var state=packState(viewer);
        if(state!=PackState.LOADED && state!=PackState.UNMANAGED) return MenuAvailability.PACK_REQUIRED;
        return details(model).filter(info->info.capabilities().contains("menu_thumbnail") ||
            info.supportsRay() && info.supportsGui() && info.capabilities().contains("text_image") && ModelImage.supported())
            .isPresent()?MenuAvailability.READY:MenuAvailability.UNSUPPORTED;
    }

    /** Paper primary thread. Explicit per-connection opt-in. OFF resets the automatic route. */
    default void viewerBudget(Player player,ViewerBudget policy) { throw new UnsupportedOperationException("Requires Paper packets"); }
    default Optional<ViewerBudget.Report> viewerBudget(Player player) { return Optional.empty(); }

    /** Owner thread. Read the mode selected by the server or this connection. */
    default RenderPlan.Mode renderMode(Player viewer) { return RenderPlan.Mode.QUALITY; }

    /** Preflight a private preview, not a general world spawn. An explicit renderer remains authoritative. */
    default RenderPlan renderPlan(Player viewer,String id,SceneCapabilities.Target target,Components.Style requested) {
        return RenderPlan.resolve(this,renderMode(viewer),target,id,packState(viewer),requested,false);
    }

    /**
     * Paper owner thread. Requires a current pack receipt, modelcore.world and private packet transport.
     * One preview per player, expires after 30 seconds. Never falls back to a public entity.
     */
    default PrivatePreview previewPrivately(Plugin owner,Player viewer,String id,String action) {
        throw new UnsupportedOperationException("Private packet previews unavailable");
    }

    /** Immutable capability decision. Supply actual pack state on the owning thread. */
    default SceneCapabilities sceneCapabilities(String id,SceneCapabilities.Target target,PackState state,
                                                 boolean compatible,Components.Style requested) {
        return SceneCapabilities.inspect(details(id).orElseThrow(),features(),target,state,compatible,requested);
    }

    /** Preflight one Native runtime extension against the current catalog. Does not
     * switch an explicit renderer. Use animationSync().inspect for a specific clip. */
    default RuntimeSupport runtimeSupport(String model,ModelDisplay.Renderer renderer,Feature feature) {
        return RuntimeSupport.unsupported("Runtime extension discovery unavailable");
    }

    /** Paper primary thread. A snapshot of live adapter-owned displays at this
     * host UUID, keyed by element ID ("blueprint" for whole-host models).
     * No adapter or platform host is exposed. Closing a display never removes its host.
     * Requery after a variant change, resource replacement or host unload. */
    default Map<String,NativeDisplay> hostedModels(java.util.UUID host) { return Map.of(); }

    /** Snapshot for the deployed physical rig. Missing requirements only disable this role. */
    default Optional<ModelRole> role(String model) { return Optional.empty(); }
    /** Evaluate one caller-supplied mapping using the exact same resolver as templates.yml. */
    default Optional<ModelRole> role(String model, Map<String,?> mapping) { return Optional.empty(); }
    default Optional<PartInteractions> partInteractions() { return Optional.empty(); }
    /** Main thread, one connection and one caller-owned menu. */
    default Optional<MenuPreview> openMenuPreview(Plugin owner, Player viewer, MenuPreview.Page page,
            ModelAccessProvider access, MenuPreview.Factory factory) { return Optional.empty(); }
    /** Guard the inventory and defer button callbacks. On release, closed runs exactly once. */
    default Optional<ReadOnlyMenu> openReadOnlyMenu(Plugin owner,Player viewer,MenuPreview.Page page,
            ModelAccessProvider access,MenuPreview.Factory factory,ReadOnlyMenu.Layout layout,
            ReadOnlyMenu.Button buttons,Runnable closed) { return Optional.empty(); }

    /** Submit to the display owner. The operation can be rejected after retirement or during shutdown. */
    default java.util.concurrent.CompletionStage<Void> submit(ModelDisplay display,
            java.util.function.Consumer<ModelDisplay> task) {
        return java.util.concurrent.CompletableFuture.failedFuture(
            new UnsupportedOperationException("Display owner scheduling unavailable"));
    }

    /** One binding per ordinary non-player living host. Duplicates are rejected. */
    default ModelBinding bindEntity(Plugin owner, org.bukkit.entity.LivingEntity host, String model, BindingOptions options) {
        throw new UnsupportedOperationException("Managed entity bindings unavailable");
    }
    /** Only returns a binding held by this plugin instance on the exact host instance. */
    default Optional<ModelBinding> binding(Plugin owner, org.bukkit.entity.LivingEntity host) {
        return Optional.empty();
    }
    /** Explicitly reclaim a persistent declaration. Missing models leave the declaration intact. */
    default Optional<ModelBinding> restoreBinding(Plugin owner, org.bukkit.entity.LivingEntity host) {
        return restoreBinding(owner,host,null);
    }
    /** Policies are never serialized. Supply one again if the earlier binding used a policy. */
    default Optional<ModelBinding> restoreBinding(Plugin owner, org.bukkit.entity.LivingEntity host,
                                                  BindingOptions.ViewerPolicy policy) {
        throw new UnsupportedOperationException("Persistent entity bindings unavailable");
    }
    /** Remove a live binding or a dormant declaration owned by this plugin. */
    default boolean clearBinding(Plugin owner, org.bukkit.entity.LivingEntity host) {
        throw new UnsupportedOperationException("Managed entity bindings unavailable");
    }

    /** Pure snapshot operation. The caller must verify LOADED for the current pack on this client.
     * Pass a different state for an unsupported client or a stale installation. */
    default ModelTooltip tooltip(ModelPreviewOptions options, PackState state,
            net.kyori.adventure.text.Component fallback) {
        return ModelTooltip.fallback(ModelTooltip.Status.UNAVAILABLE, fallback);
    }

    /**
     * Pure operation for proxies and external pack managers. Pass the Minecraft release reported
     * for the recipient and the ModelCore resourceVersion confirmed on that connection. Unknown
     * or stale versions use the fallback. The service never probes client mods or shader settings.
     */
    default ModelTooltip tooltip(ModelPreviewOptions options, String clientVersion, String loadedResourceVersion,
            net.kyori.adventure.text.Component fallback) {
        return ModelTooltip.fallback(ModelTooltip.Status.UNAVAILABLE, fallback);
    }

    /** Read the managed pack state on the viewer scheduler. Does not send anything to the viewer. */
    default ModelTooltip tooltip(Player viewer, ModelPreviewOptions options,
            net.kyori.adventure.text.Component fallback) {
        return ModelTooltip.fallback(ModelTooltip.Status.UNAVAILABLE, fallback);
    }
    default ModelTooltip renderTemplate(ModelTemplate template, PackState state,
            net.kyori.adventure.text.Component fallback) {
        return ModelTooltip.fallback(ModelTooltip.Status.UNAVAILABLE, fallback);
    }
    default ModelTooltip renderTemplate(Player viewer, ModelTemplate template,
            net.kyori.adventure.text.Component fallback) {
        return ModelTooltip.fallback(ModelTooltip.Status.UNAVAILABLE, fallback);
    }

    /** Thread-safe snapshot of the currently loaded YAML templates. */
    default List<String> templateIds() { return List.of(); }

    /** Resolves a YAML template with the supplied string variables. */
    default Optional<ModelTemplate> template(String id, Map<String, String> variables) { return Optional.empty(); }

    /** Resolves and renders a YAML template through the same TooltipRenderer pipeline as the Java API. */
    default ModelTooltip renderTemplate(String id, Map<String, String> variables, PackState state,
            net.kyori.adventure.text.Component fallback) {
        return template(id, variables).map(value -> renderTemplate(value, state, fallback))
            .orElseGet(() -> ModelTooltip.fallback(ModelTooltip.Status.UNAVAILABLE, fallback));
    }

    /** Viewer-aware YAML template rendering. The viewer's loaded resource-pack state is sampled on its scheduler. */
    default ModelTooltip renderTemplate(Player viewer, String id, Map<String, String> variables,
            net.kyori.adventure.text.Component fallback) {
        return template(id, variables).map(value -> renderTemplate(viewer, value, fallback))
            .orElseGet(() -> ModelTooltip.fallback(ModelTooltip.Status.UNAVAILABLE, fallback));
    }

    default boolean supportsFolia() { return features().contains(Feature.FOLIA); }

    /** Public shared animation clocks for Native world displays. */
    default Optional<AnimationSync> animationSync() { return Optional.empty(); }

    /** Each entry identifies a physical carrier and its page-local wire slot. */
    record Action(String modelId,AnimationInfo clip) {}
    default List<Action> actions(String library) {
        return model(library).stream().flatMap(m->m.animationInfo().stream().map(a->new Action(m.id(),a))).toList();
    }

    /** Thread-safe. Empty for legacy catalogs without a validated report. */
    default Optional<ModelDetails> details(String id) { return Optional.empty(); }

    /**
     * Thread-safe compiler snapshot of a physical catalog entry. Resolve a specific backend with
     * {@link #modelForBackend(String, String)} first if needed. Empty for unknown IDs and manual catalogs.
     */
    default Optional<ModelAnalysis> inspect(String id) { return Optional.empty(); }

    /**
     * Returns a text-image view when a direct sprite exists. Generated catalogs advertise
     * this via text_image. Manual catalogs assume that the external pack supplies it. The
     * placeholder and CE definition are static texture helpers and do not encode a moving animation clock.
     */
    default Optional<ModelImage> image(String id) {
        return model(id).map(ModelImage::new);
    }

    /** Immutable update estimate for one grouped Native display. Zero ticks means suspended. */
    record NativeMotionInfo(int entities,int movingEntities,int nearTicks,int farTicks,double distance) {
        public NativeMotionInfo {
            if(entities<=0 || movingEntities<0 || movingEntities>entities || nearTicks<=0 ||
                farTicks<nearTicks || !(distance>0) || !Double.isFinite(distance))
                throw new IllegalArgumentException("invalid Native display budget");
        }
        public int interval(double blocks) {
            if(!Double.isFinite(blocks) || blocks<0) throw new IllegalArgumentException("invalid distance");
            return blocks>distance?0:blocks>distance/2?farTicks:nearTicks;
        }
        public double updatesPerSecond(double blocks) {
            int ticks=interval(blocks);
            return ticks==0?0:20.0*movingEntities/ticks;
        }
    }
    /** Thread-safe. Only present for a validated, explicitly compiled Native motion rig. */
    default Optional<NativeMotionInfo> nativeMotion(String id) { return Optional.empty(); }
    /** Immutable snapshot, safe to sample off-thread. Reacquire after a resource reload. */
    default Optional<NativeSampler> nativeSampler(String id) { return Optional.empty(); }

    /**
     * Primary thread. Resolve 1..128 named bones or locators of a physical catalog entry on the converter
     * worker. Requires converter.enabled and the matching project used to generate the active report.
     * Prepare once and reuse. Completion may run on the converter or plugin disable thread.
     * Keep callbacks nonblocking and schedule game access on the primary thread.
     * Edited inputs, ambiguous names, a retired model or a full queue fail explicitly.
     */
    default java.util.concurrent.CompletionStage<BoneSampler> prepareBones(String id,List<String> nodes) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Bone sampling unavailable"));
    }

    /** Find candidates such as "vanilla_world", "native_motion", "gui" or "animated" in the active catalog. */
    default List<ModelInfo> modelsWith(String capability) {
        return models().stream().filter(m->details(m.id()).map(d->d.capabilities().contains(capability))
            .orElse(false)).toList();
    }
    /** Primary thread. Each client-visible part counts against the owner's display quota, even in packet mode. */
    default NativeDisplay placeNative(Plugin owner,Location at,String id,DisplayAnimation animation,float scale) {
        throw new UnsupportedOperationException("Native motion unavailable");
    }

    /** Select a physical resource explicitly. No client shader detection. */
    default Optional<ModelInfo> modelForBackend(String id,String backend) {
        return model(id).flatMap(m->details(m.id()).flatMap(d->{
            if(d.backend().equals(backend)) return Optional.of(m);
            if("native".equals(backend) && d.capabilities().contains("native_variant")) return model(m.id()+".native");
            return Optional.empty();
        }));
    }

    /** Thread-safe. Both values come from one successful transaction. */
    record ShaderModule(String resourceVersion, lab.modelcore.composer.Module module) {}
    default Optional<ShaderModule> shaderModule() { return Optional.empty(); }

    /** Thread-safe version token to match against a completed external pack-manager request. */
    default Optional<String> resourceVersion() { return Optional.empty(); }

    /** Primary thread. Check before sending items or virtual display packets. */
    default PackState packState(Player player) { return PackState.UNMANAGED; }

    /** Primary thread. External managers call only after successful loading of this resource version. */
    default boolean confirmPack(Player player, String resourceVersion) { return false; }

    /** A snapshot of the compiled catalog in gallery order. */
    List<ModelInfo> models();

    /** Finds a compiled model by its catalog ID, ignoring ASCII case. */
    Optional<ModelInfo> model(String id);

    /** Resolve the physical resource before spawning. An explicit renderer never silently falls back. */
    default Optional<ModelInfo> worldModel(String id, ModelDisplay.Renderer renderer) {
        return switch (renderer) {
            case CATALOG -> model(id);
            case NATIVE -> modelForBackend(id, "native");
            case RAY -> modelForBackend(id, "ray");
            case MESH -> modelForBackend(id, "mesh");
        };
    }

    /** Choose a single item or a grouped rig from the compiled metadata. Primary thread. */
    default ModelDisplay display(Plugin owner, Location at, String id, ModelDisplay.Renderer renderer,
                                 DisplayAnimation animation, float scale) {
        var physical = worldModel(id, renderer).orElseThrow(() ->
            new IllegalArgumentException("Model " + id + " has no " + renderer + " resource"));
        if (details(physical.id()).map(d -> d.capabilities().contains("native_motion")).orElse(false))
            return placeNative(owner, at, physical.id(), animation, scale);
        return place(owner, at, physical.id(), animation, scale);
    }

    /** Follow a live Bukkit entity without mounting, hiding or changing it. ModelCore owns the update task.
     * The returned display is retired on source loss. Moving an attached display directly is not supported. */
    default ModelDisplay attach(Plugin owner, org.bukkit.entity.Entity source, String id, ModelDisplay.Renderer renderer,
                                DisplayAnimation animation, float scale, EntityAttachment attachment) {
        throw new UnsupportedOperationException("Entity attachments unavailable");
    }

    /** Follow a host and switch automatically between two named looping actions as it moves or stops.
     * An explicit one-shot can temporarily interrupt locomotion. Both actions must exist at placement. */
    default ModelDisplay attach(Plugin owner, org.bukkit.entity.Entity source, String id, ModelDisplay.Renderer renderer,
                                Locomotion motion,float scale,EntityAttachment attachment) {
        throw new UnsupportedOperationException("Automatic locomotion unavailable");
    }

    /**
     * Opens ModelCore's single-model dialog for an online player at the selected animation.
     *
     * @return false for world-only models, or when the player is offline, lacks
     *         {@code modelcore.preview}, or has not loaded the managed pack
     */
    boolean openPreview(Player player, String modelId, int animation);

    /** Server and active catalog availability. Per-player permission and pack checks apply separately. */
    default boolean supportsStandalonePreview() { return false; }

    /**
     * Open a restricted preview with no catalog navigation. Empty means no session was opened.
     * The result runs at most once on the player's thread. A managed pack must be loaded.
     * A manually installed (UNMANAGED) pack cannot be detected. Check it in the access provider.
     * Callers that disable, or a scheduler that rejects delivery during shutdown, receive no callback.
     */
    default Optional<PreviewSession> openPreview(Plugin owner, Player viewer, PreviewOptions options,
            ModelAccessProvider access, java.util.function.Consumer<PreviewResult> result) {
        return Optional.empty();
    }

    /**
     * A bare 90x90 GUI text sprite. Reserve vertical space in the host GUI. No click handler is added.
     * An unconfirmed managed pack or a denied selection returns the supplied fallback.
     */
    default net.kyori.adventure.text.Component guiComponent(Player viewer, PreviewOptions options,
            ModelAccessProvider access, net.kyori.adventure.text.Component fallback) {
        return fallback;
    }

    enum GuiSlotResult { MODEL, FALLBACK, STALE }

    /**
     * Update one reserved slot in the viewer's private, currently open chest. A null fallback clears the slot.
     * The host owns the actual item and controls click/drag permissions. The visual and hit area use one slot.
     * STALE leaves a closed, shared or replaced inventory untouched.
     */
    default GuiSlotResult setGuiSlot(Player viewer, org.bukkit.inventory.Inventory chest, int slot,
            String id, DisplayAnimation animation, ModelAccessProvider access, ItemStack fallback) {
        return GuiSlotResult.STALE;
    }

    /**
     * Primary thread. Creates a vanilla carrier stack suitable for an ItemDisplay, item frame, hand, or other item-rendering context.
     * Moving playback is timed from {@code world}'s current game time.
     */
    ItemStack createItem(String modelId, DisplayAnimation animation, World world);

    /** Primary thread. Builds a complete carrier snapshot for chat, packet adapters, or external inventories. */
    default RenderItem renderItem(String modelId, DisplayAnimation animation, World world) {
        AnimationPlayback playback = playback(modelId, animation, world);
        return new RenderItem(playback.model(), animation, playback.carrier(), playback.itemStack());
    }

    /**
     * Primary thread. Creates a reusable logical playback session. Packet-driven displays can send {@link AnimationPlayback#itemStack()}
     * as virtual ItemDisplay metadata and query the same session for predicted progress.
     */
    AnimationPlayback playback(String modelId, DisplayAnimation animation, World world);

    /**
     * Creates a managed display facing the supplied yaw. Packet displays require an already loaded chunk.
     * The owner plugin is charged against the configured API display limit and owns cleanup.
     */
    WorldDisplay place(Plugin owner, Location location, String modelId, DisplayAnimation animation, float scale);

    /** Removes every live API display owned by {@code owner}. Returns the number of
     * carriers, including Native parts, item attachments and auxiliary representations.
     * Clock groups and layers on someone else's display do not count as carriers. */
    int clear(Plugin owner);
}

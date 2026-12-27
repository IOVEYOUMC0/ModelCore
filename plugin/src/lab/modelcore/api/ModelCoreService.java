package lab.modelcore.api;

import java.util.List;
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
 * compiled into the active resource pack and catalog. It does not compile or install model resources at runtime.
 */
public interface ModelCoreService {
    int API_VERSION = 2;

    int apiVersion();

    /** Thread-safe. Empty for legacy catalogs without a validated report. */
    default Optional<ModelDetails> details(String id) { return Optional.empty(); }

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

    /**
     * Opens ModelCore's single-model dialog for an online player at the selected animation.
     *
     * @return false for world-only models, or when the player is offline, lacks
     *         {@code modelcore.preview}, or has not loaded the managed pack
     */
    boolean openPreview(Player player, String modelId, int animation);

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

    /** Removes every live API display owned by {@code owner} and returns the removed count. */
    int clear(Plugin owner);
}

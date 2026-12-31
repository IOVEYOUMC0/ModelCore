package lab.modelcore;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lab.modelcore.api.ModelCoreService.Feature;
import lab.modelcore.api.NativeDisplay.Representation;
import lab.modelcore.api.PackState;
import lab.modelcore.api.RuntimeSupport;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/** Read-only evidence from the current catalog, resource delivery and one explicitly selected display. */
record RuntimeDiagnosis(boolean online, String model, String catalogBackend, Fact worldResource, int actions,
                        Action action, RuntimeModules modules, Pack pack, RuntimeSupport support,
                        boolean instanceRequested, Instance instance, View view) {
    enum Fact {
        YES, NO, UNKNOWN;
        static Fact of(boolean value) { return value ? YES : NO; }
    }
    enum Source { UNMANAGED, PENDING, MODELCORE, EXTERNAL }
    enum Scope { WORLD, API, CE_PROVIDER, CE_ELEMENTS }
    enum Transport { BUKKIT, PAPER_PACKETS, CRAFTENGINE_PACKETS }
    enum Isolation { PUBLIC, PACKET, BUKKIT }
    enum Fallback { NONE, APPEARANCE, DYNAMIC, SYNC, CLIP }
    enum Blocker {
        NONE, CATALOG_PENDING, MODEL_MISSING, ACTION_MISSING, WORLD_RESOURCE_MISSING,
        WORLD_DISABLED, API_DISABLED, CE_PROVIDER_DISABLED, CE_ELEMENTS_DISABLED,
        OFFLINE, PACK_VERSION_MISMATCH, PACK_WAITING, PACK_IN_PROGRESS, PACK_DECLINED, PACK_FAILED,
        INSTANCE_MISSING, DIFFERENT_WORLD, CHUNK_UNLOADED, CHUNK_NOT_SENT, OUT_OF_RANGE,
        AUDIENCE_DENIED, NOT_DELIVERED, UNSUPPORTED_DISPLAY
    }
    record Action(Fact exists, String name) {}
    record View(Representation requested, Fact available) {}
    record Pack(Source source, String expected, String deployed, PackState state, Fact loaded, Blocker blocker) {}
    record Audience(Fact tracking, Fact permission) {
        static final Audience UNKNOWN = new Audience(Fact.UNKNOWN, Fact.UNKNOWN);
    }
    record Instance(String physicalModel, String backend, String action, Scope scope, Transport transport,
                    Representation preferred, Representation representation, Fallback fallback,
                    Isolation isolation, Fact sameWorld, Fact chunkLoaded, Fact chunkSent, Fact tracking,
                    Fact permission, Fact delivered, RuntimeSupport support, Set<Representation> available) {
        Blocker blocker() {
            if (sameWorld == Fact.NO) return Blocker.DIFFERENT_WORLD;
            if (chunkLoaded == Fact.NO) return Blocker.CHUNK_UNLOADED;
            if (chunkSent == Fact.NO) return Blocker.CHUNK_NOT_SENT;
            if (permission == Fact.NO) return Blocker.AUDIENCE_DENIED;
            if (tracking == Fact.NO) return Blocker.OUT_OF_RANGE;
            if (delivered == Fact.NO) return Blocker.NOT_DELIVERED;
            return Blocker.NONE;
        }
    }

    static final Feature PREFLIGHT = Feature.RUNTIME_ANIMATION;

    Blocker blocker() {
        if (pack.source == Source.PENDING) return Blocker.CATALOG_PENDING;
        if (model == null) return Blocker.MODEL_MISSING;
        if (action.exists == Fact.NO) return Blocker.ACTION_MISSING;
        if (instance == null && worldResource == Fact.NO && !instanceRequested) return Blocker.WORLD_RESOURCE_MISSING;
        Scope scope = instance == null ? Scope.WORLD : instance.scope;
        if ((scope == Scope.WORLD || scope == Scope.API) && !modules.on(RuntimeModules.Key.WORLD))
            return Blocker.WORLD_DISABLED;
        if (scope == Scope.API && !modules.on(RuntimeModules.Key.API)) return Blocker.API_DISABLED;
        if (scope == Scope.CE_PROVIDER && !modules.on(RuntimeModules.Key.PROVIDER)) return Blocker.CE_PROVIDER_DISABLED;
        if (scope == Scope.CE_ELEMENTS && !modules.on(RuntimeModules.Key.ELEMENTS)) return Blocker.CE_ELEMENTS_DISABLED;
        if (!online) return Blocker.OFFLINE;
        if (pack.blocker != Blocker.NONE) return pack.blocker;
        if (!instanceRequested) return Blocker.NONE;
        if (instance == null) return Blocker.INSTANCE_MISSING;
        var visibility = instance.blocker();
        if (visibility != Blocker.NONE) return visibility;
        return view.available == Fact.NO ? Blocker.UNSUPPORTED_DISPLAY : Blocker.NONE;
    }

    static String selector(UUID id) {
        return "d-" + id.toString().substring(24);
    }

    static boolean selects(UUID id, String query) {
        return selector(id).equalsIgnoreCase(query) || id.toString().equalsIgnoreCase(query);
    }

    static boolean validSelector(String value) {
        return value.toLowerCase(Locale.ROOT).matches("d-[a-f0-9]{12}|[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    }

    /** The read is equivalent to the delivery checks but never reroutes or reserves a viewer. */
    static Instance inspect(Player viewer, String model, String backend, String action, Scope scope,
                            Location at, PacketDisplays.Group packet, List<DisplayPart> parts, PackPublisher packs,
                            Isolation isolation, Audience source, Representation preferred, Representation effective,
                            Fallback fallback, RuntimeSupport support, Set<Representation> available) {
        Transport transport = packet == null ? Transport.BUKKIT : packs.virtual.craftEngineActive()
            ? Transport.CRAFTENGINE_PACKETS : Transport.PAPER_PACKETS;
        var world = at.getWorld();
        int x = at.getBlockX() >> 4, z = at.getBlockZ() >> 4;
        Fact loaded = Fact.of(world != null && world.isChunkLoaded(x, z));
        if (viewer == null) return new Instance(model, backend, action, scope, transport, preferred, effective, fallback,
            isolation, Fact.UNKNOWN, loaded, Fact.UNKNOWN, Fact.UNKNOWN, Fact.UNKNOWN, Fact.UNKNOWN, support, available);
        boolean sameWorld = world == viewer.getWorld();
        boolean sent = sameWorld && viewer.isChunkSent(PacketDisplays.chunk(at));
        Fact tracking, permission = source.permission, delivered;
        if (packet != null) {
            tracking = !sameWorld || loaded == Fact.NO || !packet.inRange(viewer) ? Fact.NO : source.tracking != Fact.UNKNOWN ? source.tracking
                : Fact.of(world.getPlayersSeeingChunk(x, z).stream().anyMatch(player -> player == viewer));
            if (permission == Fact.UNKNOWN && packet.permitted(viewer)) permission = Fact.YES;
            if (isolation == Isolation.PUBLIC && permission == Fact.UNKNOWN) permission = Fact.of(packet.permitted(viewer));
            delivered = Fact.of(packet.delivered(viewer));
        } else {
            boolean visible = parts.stream().allMatch(part -> viewer.canSee(part.real));
            boolean tracked = sameWorld && parts.stream().allMatch(part -> part.real.isTrackedBy(viewer));
            // Bukkit tracking can itself depend on visibility. Lack of both alone
            // cannot tell us whether distance or another visibility rule was responsible.
            tracking = source.tracking != Fact.UNKNOWN ? source.tracking
                : visible || tracked ? Fact.of(tracked) : Fact.UNKNOWN;
            if (parts.stream().anyMatch(part -> packs.excluded(part, viewer))) permission = Fact.NO;
            if (visible && permission == Fact.UNKNOWN) permission = Fact.YES;
            delivered = Fact.of(visible && tracked);
        }
        return new Instance(model, backend, action, scope, transport, preferred, effective, fallback, isolation,
            Fact.of(sameWorld), loaded, Fact.of(sent), tracking, permission, delivered, support, available);
    }
}

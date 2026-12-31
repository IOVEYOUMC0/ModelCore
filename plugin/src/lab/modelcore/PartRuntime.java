package lab.modelcore;

import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import lab.modelcore.api.*;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;

/** Host-indexed and input driven. Identity keys distinguish respawns and reconnects. */
final class PartRuntime implements PartInteractions, Listener {
    private static final double MAX_REACH = 8;
    private final Plugin plugin;
    private final ExternalDisplays displays;
    private final PackPublisher packs;
    private final Map<Entity, List<Entry>> hosts = new IdentityHashMap<>();
    private final Map<ModelDisplay, Entry> bound = new IdentityHashMap<>();
    private final Map<Player, Long> last = new IdentityHashMap<>();
    private final Set<Player> dispatching = Collections.newSetFromMap(new IdentityHashMap<>());
    private Listener craft;
    private boolean stopped, listening;

    PartRuntime(Plugin plugin, ExternalDisplays displays, PackPublisher packs) {
        this.plugin = plugin;
        this.displays = displays;
        this.packs = packs;
    }

    private void listen() {
        if (listening) return;
        var manager = plugin.getServer().getPluginManager();
        manager.registerEvents(this, plugin);
        listening = true;
        if (displays.furniture != null) try {
            craft = new CraftPartClicks(this);
            manager.registerEvents(craft, plugin);
        } catch (RuntimeException | LinkageError unavailable) {
            if (craft != null) HandlerList.unregisterAll(craft);
            craft = null;
            plugin.getLogger().warning("CraftEngine furniture click adapter unavailable: " + unavailable);
        }
    }

    @Override public Binding bind(Plugin owner, Entity host, ModelDisplay display, List<PartRegion> regions,
            double reach, BiPredicate<Player, String> access, Consumer<PartHit> listener) {
        ExternalDisplays.requireMain();
        if (stopped || !plugin.isEnabled() || !owner.isEnabled())
            throw new IllegalStateException("Inactive interaction service or owner");
        if (regions.isEmpty() || regions.size() > 128 || !(reach > 0 && reach <= MAX_REACH))
            throw new IllegalArgumentException("Expected 1..128 regions and 0 < reach <= 8");
        if (bound.containsKey(display)) throw new IllegalStateException("Display already has an interaction binding");
        var single = displays.interactionTarget(owner, host, display);
        var entry = new Entry(owner, host, display, single, List.copyOf(regions), reach,
            Objects.requireNonNull(access), Objects.requireNonNull(listener));
        if (!entry.live()) throw new IllegalArgumentException("Host and display must be live in the same loaded world");
        listen();
        bound.put(display, entry);
        hosts.computeIfAbsent(host, k -> new ArrayList<>()).add(entry);
        return entry;
    }

    void shutdown() {
        stopped = true;
        if (listening) HandlerList.unregisterAll(this);
        if (craft != null) HandlerList.unregisterAll(craft);
        craft = null;
        hosts.clear();
        bound.clear();
        last.clear();
    }
    void retirePoints() {
        for (var e : List.copyOf(bound.values())) if (!e.points.isEmpty()) e.close();
    }
    void retired(ModelDisplay display) {
        var e = bound.get(display);
        if (e != null) e.close();
    }
    void clear(String name, Plugin source) {
        for (var e : List.copyOf(bound.values()))
            if (source != null ? e.owner == source : e.owner.getName().equals(name)) e.close();
    }
    private void removed(Entity host) {
        var entries = hosts.remove(host);
        if (entries != null) for (var entry : entries) bound.remove(entry.display);
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        last.remove(event.getPlayer());
        removed(event.getPlayer());
    }
    @EventHandler public void removed(EntityRemoveEvent event) { removed(event.getEntity()); }
    @EventHandler public void unload(EntitiesUnloadEvent event) {
        if (!hosts.isEmpty()) for (var host : event.getEntities()) removed(host);
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void unload(WorldUnloadEvent event) {
        for (var e : List.copyOf(bound.values())) if (e.world == event.getWorld()) e.close();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void entity(PlayerInteractEntityEvent event) {
        if (!hosts.isEmpty()) input(event.getPlayer(), event.getRightClicked(), event.getHand(), false);
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void entityAt(PlayerInteractAtEntityEvent event) { entity(event); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void airOrBlock(PlayerInteractEvent event) {
        // Bukkit can pre-deny block use for an air click. Respect a denied item
        // use there, and a denied block interaction when a block was targeted.
        if (hosts.isEmpty()) return;
        if (event.getAction() == Action.RIGHT_CLICK_AIR && event.useItemInHand() != Event.Result.DENY ||
                event.getAction() == Action.RIGHT_CLICK_BLOCK && event.useInteractedBlock() != Event.Result.DENY)
            input(event.getPlayer(), null, event.getHand(), false);
    }

    @Override public boolean rightClick(Player player, Entity host, EquipmentSlot hand) {
        ExternalDisplays.requireMain();
        return input(player, Objects.requireNonNull(host), hand, true);
    }

    private boolean input(Player player, Entity host, EquipmentSlot hand, boolean captured) {
        if (hosts.isEmpty() || host != null && !hosts.containsKey(host) ||
                hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND ||
                !player.isOnline() || !packs.ready(player) || !dispatching.add(player)) return false;
        try {
            var world = player.getWorld();
            long tick = world.getGameTime();
            if (Objects.equals(last.get(player), tick)) return false;
            var ray = new PartRay(player.getEyeLocation());
            var candidates = new ArrayList<Entry>();
            if (host != null) candidates.addAll(hosts.get(host));
            else {
                // Bukkit's spatial index restricts this to nearby real hosts. An
                // explicit adapter click can also target a large off-centre model.
                double radius = MAX_REACH + 2;
                for (var nearby : world.getNearbyEntities(ray.eye, radius, radius, radius, hosts::containsKey))
                    candidates.addAll(hosts.get(nearby));
            }
            Pick best = null;
            for (var e : candidates) {
                if (e.world != world || !e.active() || !e.visible(player)) continue;
                // Never bypass a rejected CraftEngine event with a Bukkit duplicate.
                if (!captured && craft != null && e.group != null && e.group.hosted) continue;
                best = e.pick(player, ray, best);
            }
            if (best == null || !best.entry.active() || !best.entry.visible(player) || !player.isOnline()
                    || player.getWorld() != world || !packs.ready(player)) return false;
            var hit = ray.eye.clone().add(ray.direction.clone().multiply(best.distance));
            if (!PacketDisplays.loaded(hit)) return false;
            if (best.distance > 0) {
                var block = world.rayTraceBlocks(ray.eye, ray.direction, best.distance, FluidCollisionMode.NEVER, true);
                if (block != null && block.getHitPosition().distance(ray.eye.toVector()) + 1e-6 < best.distance)
                    return false;
            }
            var e = best.entry;
            last.put(player, tick);
            try {
                e.listener.accept(new PartHit(player, e.host.getUniqueId(), e.display, best.region.id(), hand,
                    hit, best.local, best.distance));
            } catch (RuntimeException | LinkageError failure) {
                plugin.getLogger().warning("Part listener from " + e.owner.getName() + " failed: " + failure);
            }
            return true;
        } finally { dispatching.remove(player); }
    }

    private record Pick(Entry entry, PartRegion region, double distance, Vector local) {}

    private final class Entry implements Binding {
        final Plugin owner;
        final Entity host;
        final ModelDisplay display;
        final DisplayPart single;
        final NativeDisplays.Group group;
        final World world;
        final List<PartRegion> regions;
        final Map<String, BonePoint> points = new HashMap<>();
        final double reach;
        final BiPredicate<Player, String> access;
        final Consumer<PartHit> listener;

        Entry(Plugin owner, Entity host, ModelDisplay display, DisplayPart single, List<PartRegion> regions,
                double reach, BiPredicate<Player, String> access, Consumer<PartHit> listener) {
            this.owner = owner;
            this.host = host;
            this.display = display;
            this.single = single;
            this.group = single == null ? (NativeDisplays.Group) display : null;
            this.world = host.getWorld();
            this.regions = regions;
            this.reach = reach;
            this.access = access;
            this.listener = listener;
            for (var region : regions) if (!region.node().isEmpty()) {
                if (group == null) throw new UnsupportedOperationException("Single carriers require explicit fixed regions");
                points.computeIfAbsent(region.node(), group::point);
            }
        }
        Location anchor() {
            if (group != null) return group.at;
            return single.real == null ? single.group.at : single.real.getLocation();
        }
        boolean live() {
            if (!owner.isEnabled() || !host.isValid() || host.isDead() || host.getWorld() != world ||
                    !display.isAlive() || !PacketDisplays.loaded(host.getLocation())) return false;
            var at = anchor();
            return at.getWorld() == world && PacketDisplays.loaded(at) && (group == null || !group.hosted ||
                displays.furniture != null && displays.furniture.interactionTarget(host, group));
        }
        @Override public boolean active() {
            ExternalDisplays.requireMain();
            if (bound.get(display) != this) return false;
            if (live()) return true;
            close();
            return false;
        }
        @Override public void close() {
            ExternalDisplays.requireMain();
            if (!bound.remove(display, this)) return;
            var entries = hosts.get(host);
            entries.remove(this);
            if (entries.isEmpty()) hosts.remove(host);
        }
        boolean visible(Player viewer) {
            if (single != null) return single.real != null
                ? viewer.canSee(single.real) && single.real.isTrackedBy(viewer)
                : single.group.permitted(viewer) && single.group.delivered(viewer);
            if (group.packet == null) return group.delivered(viewer);
            if (!group.accepts(viewer)) return false;
            var visual = group.visual(viewer);
            var packet = group.representation(viewer) == NativeDisplay.Representation.PARTS
                ? visual.packet : group.views.inspect(viewer).packet();
            return packet != null && packet.permitted(viewer) && packet.delivered(viewer);
        }
        Pick pick(Player viewer, PartRay ray, Pick best) {
            for (var region : regions) {
                if (!pose(viewer, region, ray)) continue;
                double distance = ray.intersect(region, best == null ? reach : Math.min(best.distance, reach));
                if (!Double.isFinite(distance) || best != null && distance >= best.distance) continue;
                try {
                    if (access.test(viewer, region.id())) best = new Pick(this, region, distance, ray.local(distance));
                } catch (RuntimeException | LinkageError failure) {
                    plugin.getLogger().warning("Part access from " + owner.getName() + " failed: " + failure);
                }
                if (bound.get(display) != this) break;
            }
            return best;
        }
        boolean pose(Player viewer, PartRegion region, PartRay ray) {
            if (single != null) {
                var t = single.getTransformation();
                NativeBonePose.root(ray.root, anchor(), t.getTranslation(), t.getLeftRotation(), 1)
                    .scale(t.getScale().x, t.getScale().y, t.getScale().z).rotate(t.getRightRotation());
                ray.fixed();
                return true;
            }
            var view = group.visual(viewer);
            if (region.node().isEmpty()) {
                if (view != group) group.looks.prepareTransform(viewer);
                if (view.mount != null) view.mount.queryRoot(ray.root);
                else NativeBonePose.root(ray.root, view.at, view.offset, view.parent, view.scale);
                ray.fixed();
                return true;
            }
            var point = points.get(region.node());
            if (!point.visible()) return false;
            if (view == group) point.matrix(BonePoint.Space.WORLD, ray.pose, 0);
            else {
                // A different skin may lack this node or hide it for this viewer.
                if (view.bonePose == null) return false;
                try {
                    var pose = group.bonePose(viewer, region.node());
                    if (group.looks.state(viewer).hiddenNodes().contains(pose.node().key())) return false;
                    for (int i = 0; i < 12; i++) ray.pose[i] = pose.world().get(i);
                } catch (IllegalArgumentException absent) { return false; }
            }
            return true;
        }
    }
}

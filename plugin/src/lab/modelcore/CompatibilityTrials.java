package lab.modelcore;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Set;
import java.util.function.Predicate;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import java.util.function.Supplier;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.Components;
import lab.modelcore.api.PrivatePreview;
import lab.modelcore.api.RenderPlan;
import lab.modelcore.api.SceneCapabilities;
import lab.modelcore.api.ModelDisplay.Renderer;
import lab.modelcore.compiler.NativeRig;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Owns opt-in Native trials and policy-driven private previews on the Paper display ticker. */
final class CompatibilityTrials implements Listener {
    record Invitation(UUID token, String model, String action) {}
    record Started(UUID token, String model, String action, boolean preferred) {}
    enum Failure { UNAVAILABLE, MODULE_DISABLED, TRANSPORT, AUTHORITY, PLAYER, PACK, NATIVE, ACTION, CHUNK, STALE, NOT_DELIVERED, LIMIT, PREFERENCE }
    static final class Rejected extends IllegalStateException {
        final Failure failure;
        Rejected(Failure failure) { super(failure.name()); this.failure = failure; }
    }

    static final int INVITATION_TICKS = 20 * 60;
    static final int TRIAL_TICKS = 20 * 30;
    private static final int MAX_SESSIONS = 64;
    private static final String OWNER = "compatibility-trials";
    private record Selection(Catalog.Model model, NativeRig rig, DisplayAnimation animation, String action) {}
    private record Offer(CommandSender issuer, Player viewer, World world, ArtifactStore.Build build,
                         UUID token, String model, String action, long expires) {}
    private record Request(Plugin owner,String id,Selection selection,RenderPlan plan,long start) {}
    private record Trial(CommandSender issuer, Player viewer, World world, ArtifactStore.Build build,
                         UUID token, Location at, PacketDisplays.Group packet, Runnable remove, long expires,Request request,String model) {}

    private final Plugin plugin;
    private final PackPublisher packs;
    private final ExternalDisplays displays;
    private final Supplier<ModelCoreServiceImpl> service;
    private final Map<UUID, Offer> offers = new HashMap<>();
    private final Map<UUID, Trial> trials = new HashMap<>();
    private final Map<UUID, Player> preferences = new HashMap<>();
    private boolean closed;
    private long tick;

    CompatibilityTrials(Plugin plugin, PackPublisher packs, ExternalDisplays displays,
                        Supplier<ModelCoreServiceImpl> service) {
        this.plugin = Objects.requireNonNull(plugin);
        this.packs = Objects.requireNonNull(packs);
        this.displays = Objects.requireNonNull(displays);
        this.service = Objects.requireNonNull(service);
        packs.privateViews=this;
    }

    Invitation offer(CommandSender issuer, Player viewer, String model, String action) {
        ExternalDisplays.requireMain();
        checkAvailable();
        checkAuthority(issuer);
        checkViewer(viewer);
        var api = service.get();
        var build = api.current().build();
        checkPack(viewer, build);
        var selected = select(api, model, action);
        UUID id = viewer.getUniqueId();
        if (!offers.containsKey(id) && offers.size() >= MAX_SESSIONS) throw new Rejected(Failure.LIMIT);
        var token = UUID.randomUUID();
        offers.put(id, new Offer(issuer, viewer, viewer.getWorld(), build, token, model, action, tick + INVITATION_TICKS));
        return new Invitation(token, selected.model.id(), selected.action);
    }

    Started accept(Player viewer, UUID token) {
        ExternalDisplays.requireMain();
        checkAvailable();
        checkViewer(viewer);
        UUID id = viewer.getUniqueId();
        var offer = offers.get(id);
        if (offer == null || offer.viewer != viewer || !offer.token.equals(token) || offer.expires <= tick)
            throw new Rejected(Failure.STALE);
        var api = service.get();
        var build = api.current().build();
        if (offer.world != viewer.getWorld() || build != offer.build) throw new Rejected(Failure.STALE);
        checkAuthority(offer.issuer);
        checkPack(viewer, build);
        var selected = select(api, offer.model, offer.action);
        var at = position(viewer, selected.model);
        if (!inView(viewer, at)) throw new Rejected(Failure.CHUNK);
        if (!trials.containsKey(id) && trials.size() >= MAX_SESSIONS) throw new Rejected(Failure.LIMIT);
        // A replacement can use the same quota. The prior trial is also invalidated by its token.
        removeTrial(id, trials.get(id));
        var confirmation = UUID.randomUUID();
        var trial = place(viewer, offer.issuer, offer.world, build, selected, at, confirmation,null);
        offers.remove(id, offer);
        trials.put(id, trial);
        return new Started(confirmation, selected.model.id(), selected.action, preferred(viewer));
    }

    Started show(Player viewer, String model, String action) {
        ExternalDisplays.requireMain();
        checkAvailable();
        checkViewer(viewer);
        if (!viewer.hasPermission(ModelCorePermissions.WORLD)) throw new Rejected(Failure.AUTHORITY);
        if (!preferred(viewer)) throw new Rejected(Failure.PREFERENCE);
        var api = service.get();
        var build = api.current().build();
        checkPack(viewer, build);
        var selected = select(api, model, action);
        var at = position(viewer, selected.model);
        if (!inView(viewer, at)) throw new Rejected(Failure.CHUNK);
        UUID id = viewer.getUniqueId();
        if (!trials.containsKey(id) && trials.size() >= MAX_SESSIONS) throw new Rejected(Failure.LIMIT);
        removeTrial(id, trials.get(id));
        offers.remove(id);
        var trial = place(viewer, null, viewer.getWorld(), build, selected, at, null,null);
        trials.put(id, trial);
        return new Started(null, selected.model.id(), selected.action, true);
    }

    private final class Handle implements PrivatePreview {
        private final UUID id;
        private final Trial trial;
        Handle(UUID id,Trial trial) { this.id=id; this.trial=trial; }
        @Override public RenderPlan plan() { return trial.request.plan; }
        @Override public boolean active() {
            ExternalDisplays.requireMain();
            return !closed && trials.get(id)==trial && !trial.packet.closed && trial.request.owner.isEnabled();
        }
        @Override public double progress() {
            if(!active()) throw new IllegalStateException("Preview retired");
            return phase(trial.request,trial.world.getGameTime());
        }
        @Override public void close() {
            ExternalDisplays.requireMain();
            if(trials.get(id)==trial) removeTrial(id,trial);
        }
    }

    private static double phase(Request request,long now) {
        var s=request.selection;
        return PlaybackMath.progress(ApiBridge.animationInfo(s.model,s.animation.animation()),s.animation,request.start,now);
    }

    /** Stage the new transport while the previous private instance remains usable. */
    PrivatePreview preview(Plugin owner,Player viewer,String model,String action,RenderPlan.Mode change) {
        ExternalDisplays.requireMain();
        checkAvailable();
        checkViewer(viewer);
        if(!owner.isEnabled() || !viewer.hasPermission(ModelCorePermissions.WORLD)) throw new Rejected(Failure.AUTHORITY);
        var api=service.get();
        var build=api.current().build();
        checkPack(viewer,build);
        var id=viewer.getUniqueId();
        var old=trials.get(id);
        if(old==null && trials.size()>=MAX_SESSIONS) throw new Rejected(Failure.LIMIT);
        var mode=change==null?packs.preferences.mode(viewer):change;
        var plan=RenderPlan.resolve(api,mode,SceneCapabilities.Target.WORLD,model,packs.state(viewer),Components.Style.NONE,true);
        if(!plan.available()) throw new UnsupportedOperationException(plan.reasons()+" "+plan.recovery());
        var selection=select(api,model,action,plan.actual()==RenderPlan.Backend.NATIVE?Renderer.NATIVE:Renderer.RAY);
        boolean restoring=change!=null && old!=null && old.viewer==viewer && old.request!=null && old.world==viewer.getWorld()
            && old.build==build && old.request.id.equals(model);
        var at=restoring?old.at:position(viewer,selection.model);
        if(!inView(viewer,at)) throw new Rejected(Failure.CHUNK);
        long now=at.getWorld().getGameTime(),start=now;
        if(restoring) {
            var clip=ApiBridge.animationInfo(selection.model,selection.animation.animation());
            start=now-Math.round(phase(old.request,now)*clip.seconds()*20);
        }
        var request=new Request(owner,model,selection,plan,start);
        var trial=place(viewer,null,viewer.getWorld(),build,selection,at,null,request);
        if(old!=null) removeTrial(id,old);
        trials.put(id,trial);
        return new Handle(id,trial);
    }

    PrivatePreview change(Player viewer,RenderPlan.Mode mode) {
        ExternalDisplays.requireMain();
        checkViewer(viewer);
        var prefs=packs.preferences;
        if(mode!=null && !prefs.settings().allowPlayer()) throw new Rejected(Failure.AUTHORITY);
        var trial=trials.get(viewer.getUniqueId());
        PrivatePreview replaced=null;
        var effective=mode==null?prefs.settings().mode():mode;
        if(trial!=null && trial.viewer==viewer && trial.request!=null && effective!=trial.request.plan.requested()) {
            var r=trial.request;
            replaced=preview(r.owner,viewer,r.id,r.selection.action,effective);
        }
        prefs.select(viewer,mode);
        return replaced;
    }

    void stopPreview(Player viewer) {
        var id=viewer.getUniqueId();
        var trial=trials.get(id);
        if(trial!=null && trial.viewer==viewer && trial.request!=null) removeTrial(id,trial);
    }

    void confirm(Player viewer, UUID token) {
        ExternalDisplays.requireMain();
        checkAvailable();
        checkViewer(viewer);
        UUID id = viewer.getUniqueId();
        var trial = trials.get(id);
        if (trial == null || trial.viewer != viewer || trial.token == null || !trial.token.equals(token) || trial.expires <= tick)
            throw new Rejected(Failure.STALE);
        if (trial.world != viewer.getWorld() || service.get().current().build() != trial.build || trial.packet.closed)
            throw new Rejected(Failure.STALE);
        checkAuthority(trial.issuer);
        checkPack(viewer, trial.build);
        if (!inView(viewer, trial.at) || !trial.packet.delivered(viewer)) throw new Rejected(Failure.NOT_DELIVERED);
        preferences.put(id, viewer);
        removeTrial(id, trial);
    }

    void reset(Player viewer) {
        ExternalDisplays.requireMain();
        var id=viewer.getUniqueId();
        if(preferences.get(id)==viewer) preferences.remove(id);
        var offer=offers.get(id);
        if(offer!=null && offer.viewer==viewer) offers.remove(id);
        var current=trials.get(id);
        if(current!=null && current.viewer==viewer && current.request==null) removeTrial(id,current);
    }

    boolean preferred(Player viewer) {
        return preferences.get(viewer.getUniqueId()) == viewer;
    }

    void tick() {
        tick++;
        if (offers.isEmpty() && trials.isEmpty()) return;
        if (!available()) { invalidate(); return; }
        var build = service.get().current().build();
        offers.values().removeIf(offer -> offer.build != build || offer.expires <= tick ||
            !valid(offer.issuer, offer.viewer, offer.world, offer.build));
        for (var iterator = trials.values().iterator(); iterator.hasNext();) {
            var trial = iterator.next();
            if (trial.build == build && trial.expires > tick && !trial.packet.closed &&
                    valid(trial.issuer, trial.viewer, trial.world, trial.build,trial.request) && inView(trial.viewer, trial.at)) continue;
            iterator.remove();
            trial.remove.run();
        }
    }

    /** Called before replacing the pack/catalog and when removing the world module. */
    void invalidate() {
        offers.clear();
        for (var iterator = trials.values().iterator(); iterator.hasNext();) {
            var trial = iterator.next();
            iterator.remove();
            trial.remove.run();
        }
    }

    private void retireIf(Predicate<Trial> predicate) {
        for(var iterator=trials.values().iterator(); iterator.hasNext();) {
            var trial=iterator.next();
            if(!predicate.test(trial)) continue;
            iterator.remove();
            trial.remove.run();
        }
    }

    void withdraw(Set<String> ids) {
        offers.values().removeIf(offer->ids.contains(Catalog.physical(offer.model.strip())));
        retireIf(t->ids.contains(t.model) || t.request!=null && ids.contains(Catalog.physical(t.request.id.strip())));
    }

    void withdrawApi() {
        retireIf(t->t.request!=null && t.request.owner!=plugin);
    }

    @EventHandler public void disabled(PluginDisableEvent event) {
        retireIf(t->t.request!=null && t.request.owner==event.getPlugin());
    }

    @EventHandler public void died(PlayerDeathEvent event) { forget(event.getEntity(),false); }

    void clear() {
        preferences.clear();
        invalidate();
    }

    void close() {
        closed = true;
        if(packs.privateViews==this) packs.privateViews=null;
        clear();
    }

    @EventHandler public void quit(PlayerQuitEvent event) { forget(event.getPlayer(), true); }
    @EventHandler public void changedWorld(PlayerChangedWorldEvent event) { forget(event.getPlayer(), false); }
    @EventHandler public void respawn(PlayerRespawnEvent event) { forget(event.getPlayer(), false); }

    private void forget(Player viewer, boolean clearPreference) {
        var id = viewer.getUniqueId();
        if (clearPreference && preferences.get(id) == viewer) preferences.remove(id);
        var offer = offers.get(id);
        if (offer != null && offer.viewer == viewer) offers.remove(id, offer);
        var trial = trials.get(id);
        if (trial != null && trial.viewer == viewer) removeTrial(id, trial);
    }

    private void removeTrial(UUID id, Trial trial) {
        if (trial != null && trials.remove(id, trial)) trial.remove.run();
    }

    private boolean available() {
        return !closed && !RuntimeThreads.REGIONS && plugin.isEnabled() && packs.virtual != null &&
            displays.modules().on(RuntimeModules.Key.WORLD);
    }

    private void checkAvailable() {
        if (closed || RuntimeThreads.REGIONS || !plugin.isEnabled()) throw new Rejected(Failure.UNAVAILABLE);
        if (!displays.modules().on(RuntimeModules.Key.WORLD)) throw new Rejected(Failure.MODULE_DISABLED);
        if (packs.virtual == null) throw new Rejected(Failure.TRANSPORT);
    }

    private boolean connected(Player viewer) {
        return viewer.isOnline() && plugin.getServer().getPlayer(viewer.getUniqueId()) == viewer;
    }

    private void checkViewer(Player viewer) {
        if (!connected(viewer)) throw new Rejected(Failure.PLAYER);
    }

    private boolean authority(CommandSender issuer) {
        return (!(issuer instanceof Player player) || connected(player)) && issuer.hasPermission(ModelCorePermissions.RELOAD);
    }

    private void checkAuthority(CommandSender issuer) {
        if (!authority(issuer)) throw new Rejected(Failure.AUTHORITY);
    }

    private void checkPack(Player viewer, ArtifactStore.Build build) {
        if (!packs.loaded(viewer, build.pack())) throw new Rejected(Failure.PACK);
    }

    private boolean valid(CommandSender issuer, Player viewer, World world, ArtifactStore.Build build) {
        return valid(issuer,viewer,world,build,null);
    }

    private boolean valid(CommandSender issuer, Player viewer, World world, ArtifactStore.Build build,Request request) {
        return connected(viewer) && viewer.getWorld() == world && packs.loaded(viewer, build.pack()) &&
            (issuer == null ? (request==null?preferred(viewer):request.owner.isEnabled()) &&
                viewer.hasPermission(ModelCorePermissions.WORLD) : authority(issuer));
    }

    private Selection select(ModelCoreServiceImpl api, String id, String requested) {
        return select(api,id,requested,Renderer.NATIVE);
    }
    private Selection select(ModelCoreServiceImpl api, String id, String requested,Renderer renderer) {
        var info = api.worldModel(id, renderer).orElseThrow(() -> new Rejected(Failure.NATIVE));
        var snapshot = api.current();
        var model = snapshot.find(info.id());
        String name = requested == null ? "" : requested.strip();
        // When an index was supplied, translate it through the logical model's name.
        // Ray and Native can have different physical clip ordering and page layout.
        if (name.matches("[0-9]{1,2}")) {
            var logical = snapshot.find(id);
            if (!logical.clips().contains(name)) {
                int index = Integer.parseInt(name);
                if (index >= logical.clips().size()) throw new Rejected(Failure.ACTION);
                name = logical.clips().get(index);
            }
        }
        DisplayAnimation choice;
        if (name.isEmpty()) {
            if (model.clips().isEmpty()) throw new Rejected(Failure.ACTION);
            choice = DisplayAnimation.standard(0);
        } else {
            try {
                var result = packs.action(model, name);
                model = result.model();
                choice = result.choice();
            } catch (IllegalArgumentException invalid) {
                throw new Rejected(Failure.ACTION);
            }
        }
        var details = snapshot.build().details().get(model.id());
        var rig = snapshot.build().rigs().get(model.id());
        if(details==null || !details.supportsWorld() || !details.backend().equalsIgnoreCase(renderer.name()) ||
                renderer==Renderer.NATIVE && (details.requiresCoreShader()
                    || (details.supportsAnimation() || !model.id().equals(info.id())) && rig==null))
            throw new Rejected(Failure.NATIVE);
        return new Selection(model, rig, choice, model.clips().get(choice.animation()));
    }

    private Trial place(Player viewer, CommandSender issuer, World world, ArtifactStore.Build build,
                        Selection selected, Location at, UUID token,Request request) {
        PacketDisplays.Group packet;
        Runnable remove;
        long now=at.getWorld().getGameTime();
        long start=request==null?now:request.start;
        if (selected.rig != null) {
            NativeDisplays.Group group;
            try {
                group = displays.nativeDisplays.resumeManaged(OWNER,plugin,at,selected.model,selected.rig,
                    selected.animation,now-start);
            } catch (IllegalStateException refused) {
                throw new Rejected(Failure.LIMIT);
            }
            packet = Objects.requireNonNull(group.packet);
            remove = group::remove;
        } else {
            // A static Native variant or a Ray portrait uses one carrier. Install the private
            // allow-list before registering it with the packet ticker.
            packet = packs.virtual.create(at, (group, reason) -> {}, null);
            remove = packet::close;
        }
        try {
            packet.filter(player -> player == viewer && available() && service.get().current().build() == build &&
                valid(issuer, player, world, build,request));
            if (selected.rig == null) {
                packet.privateConnections();
                var transform = new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(1), new Quaternionf());
                var part = packet.add(packs.carriers.apply(selected.model,
                    ApiBridge.tag(selected.animation, start)), transform);
                packs.bounds(part, selected.model, 1);
                packet.track();
            }
            packet.visible(viewer, true);
            return new Trial(issuer, viewer, world, build, token, at, packet, remove, tick + TRIAL_TICKS,request,selected.model.id());
        } catch (RuntimeException | Error failure) {
            remove.run();
            throw failure;
        }
    }

    private static Location position(Player viewer, Catalog.Model model) {
        var at = viewer.getLocation();
        float yaw = at.getYaw();
        double turn = Math.toRadians(yaw);
        double distance = 2 + Math.min(12, Math.max(1, model.blocks()));
        at.add(-Math.sin(turn) * distance, 0, Math.cos(turn) * distance);
        at.setRotation(Location.normalizeYaw(yaw + 180), 0);
        return at;
    }

    private static boolean inView(Player viewer, Location at) {
        int x = at.getBlockX() >> 4, z = at.getBlockZ() >> 4;
        return viewer.getWorld() == at.getWorld() && PacketDisplays.loaded(at) && viewer.isChunkSent(PacketDisplays.chunk(at)) &&
            at.getWorld().getPlayersSeeingChunk(x, z).stream().anyMatch(player -> player == viewer);
    }
}

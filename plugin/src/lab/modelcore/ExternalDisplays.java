package lab.modelcore;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import lab.modelcore.api.*;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Vector3f;

/** Entity identity, quota and owner indexes are updated in one display transaction. */
final class ExternalDisplays implements Listener {
    private final int limit, total;
    private final PackPublisher packs;
    private final Plugin plugin;
    private final Map<String, Set<UUID>> owned = new HashMap<>();
    private final Map<UUID, Handle> handles = new HashMap<>();
    private final List<EntityBinding> followers = new ArrayList<>();
    private Catalog catalog;
    // The same verified catalog can be published more than once, including A -> B -> A.
    private Object publication = new Object();
    private Set<String> grouped=Set.of();
    final NativeDisplays nativeDisplays;
    volatile AnimationSyncImpl animationSync;
    volatile Object itemGeneration=new Object();
    volatile Object boneGeneration=new Object();
    final BoundEntities bindings;
    volatile PartRuntime parts;
    FurnitureRuntime furniture;
    private final Set<CompletableFuture<Void>> pending=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile boolean stopped;
    private final boolean isolated;

    ExternalDisplays(Plugin plugin, int limit, PackPublisher packs) {
        this(plugin,limit,packs,false);
    }

    ExternalDisplays(Plugin plugin, int limit, PackPublisher packs, boolean isolated) {
        this.isolated=isolated;
        this.plugin = plugin;
        this.packs = packs;
        total = plugin.getConfig().getInt("api.max-displays-total", 1024);
        if (limit < 1 || total < 1) throw new IllegalArgumentException("display limits must be positive");
        this.limit = limit;
        nativeDisplays=new NativeDisplays(plugin,packs,this);
        animationSync=new AnimationSyncImpl(nativeDisplays);
        if(!nativeDisplays.modules.sync()) animationSync.shutdown();
        bindings=RuntimeThreads.REGIONS?null:new BoundEntities(plugin,packs,nativeDisplays);
        if(bindings!=null) packs.revoke=bindings::forget;
        if(modules().supports(ModelCoreService.Feature.PART_INTERACTIONS))
            parts=new PartRuntime(plugin,this,packs);
    }

    void finishCosts() {
        if(!packs.costs.active()) return;
        nativeDisplays.sampleReal(packs.costs);
        for(var h:handles.values()) if(h.entity.group==null)
            packs.costs.sample(new SceneCosts.Key(h.owner,h.model.id(),packs.backend(h.model.id()),"world"),0,1);
        packs.costs.finishTick();
    }
    RuntimeModules modules() { return nativeDisplays.modules; }
    void modules(RuntimeModules next) { modules(next,()->{}); }
    void modules(RuntimeModules next,Runnable committed) {
        var previous=modules();
        if(previous.equals(next)) return;
        nativeDisplays.modules=next;
        if(!next.on(RuntimeModules.Key.API) || !next.on(RuntimeModules.Key.WORLD)) {
            if(packs.virtual!=null) packs.virtual.clearBudgets();
            packs.costs.clear();
        }
        if(!next.supports(ModelCoreService.Feature.PART_INTERACTIONS)) {
            if(parts!=null) parts.shutdown();
            parts=null;
        } else if(parts==null) parts=new PartRuntime(plugin,this,packs);
        else if(!next.on(RuntimeModules.Key.POINTS)) parts.retirePoints();
        if(!next.on(RuntimeModules.Key.ITEMS)) itemGeneration=new Object();
        if(!next.on(RuntimeModules.Key.POINTS) || !next.on(RuntimeModules.Key.CONVERTER)) boneGeneration=new Object();
        if(!next.sync()) animationSync.shutdown();
        else if(!previous.sync()) animationSync=new AnimationSyncImpl(nativeDisplays);
        committed.run();
        boolean withdraw=previous.on(RuntimeModules.Key.API) && !next.on(RuntimeModules.Key.API);
        if(withdraw || previous.on(RuntimeModules.Key.WORLD) && !next.on(RuntimeModules.Key.WORLD)) {
            if(withdraw) for(var job:pending) job.completeExceptionally(new IllegalStateException("ModelCore API disabled"));
            if(bindings!=null) bindings.retireAll();
            nativeDisplays.retirePublic(withdraw);
            for(var handle:List.copyOf(handles.values())) if(handle.source!=plugin || handle.exported) handle.remove();
            followers.removeIf(binding->{
                if(binding.display.isAlive()) return false;
                binding.close();
                return true;
            });
        }
        nativeDisplays.extensions(previous);
    }
    void diagnosisIds(Set<String> models, List<String> ids, int limit) {
        nativeDisplays.diagnosisIds(models, ids, limit);
        for (var handle : handles.values()) {
            if (ids.size() >= limit) return;
            if (models.contains(handle.model.id()) && handle.isAlive()) ids.add(RuntimeDiagnosis.selector(handle.id));
        }
    }

    RuntimeDiagnosis.Instance diagnose(Player viewer, Set<String> models, String instance) {
        for (var handle : handles.values()) {
            if (!models.contains(handle.model.id()) || !RuntimeDiagnosis.selects(handle.id, instance) || !handle.isAlive())
                continue;
            var scope = handle.exported || handle.source != plugin ? RuntimeDiagnosis.Scope.API : RuntimeDiagnosis.Scope.WORLD;
            return packs.inspectSingle(viewer, handle.model, handle.entity, handle.playback.animation().name(), scope);
        }
        return nativeDisplays.diagnose(viewer, models, instance);
    }

    void exported(ModelDisplay display) {
        if(display instanceof Handle handle) handle.exported=true;
        else if(display instanceof NativeDisplays.Group group) group.exported=true;
    }
    CompletableFuture<Void> submit(ModelDisplay display,java.util.function.Consumer<ModelDisplay> task) {
        var result=new CompletableFuture<Void>();
        pending.add(result);
        result.whenComplete((ignored,error)->pending.remove(result));
        try {
            if(stopped || !plugin.isEnabled()) throw new IllegalStateException("ModelCore stopped");
            RuntimeThreads.global(plugin,()->{
                if(result.isDone()) return;
                try {
                    boolean owned=display instanceof Handle handle?
                        handles.get(handle.id)==handle && handle.source.isEnabled():nativeDisplays.owns(display);
                    if(stopped || !plugin.isEnabled() || !owned || !display.isAlive())
                        throw new IllegalStateException("ModelCore display retired");
                    task.accept(display);
                    result.complete(null);
                } catch(RuntimeException | LinkageError | AssertionError error) { result.completeExceptionally(error); }
            });
        } catch(RuntimeException | LinkageError error) { result.completeExceptionally(error); }
        return result;
    }

    void checkCapacity(String owner,int count) {
        if(handles.size()+nativeDisplays.size()+count>total ||
            owned.getOrDefault(owner,Set.of()).size()+nativeDisplays.size(owner)+count>limit)
            throw new IllegalStateException("ModelCore display budget exhausted");
    }

    WorldDisplay place(Plugin owner, Location location, Catalog.Model model, AnimationPlaybackImpl playback, float scale) {
        if (!owner.isEnabled()) throw new IllegalStateException("owner disabled");
        String name = owner.getName();
        checkCapacity(name,1);
        var entity=packs.single(location,playback.itemStack(packs.carriers),scale,this::forget,display->{});
        try {
            if(!plugin.isEnabled() || !owner.isEnabled()) throw new IllegalStateException("Owner disabled");
            Handle handle = new Handle(owner, model, entity, playback);
            handles.put(handle.id, handle);
            owned.computeIfAbsent(name, ignored -> new HashSet<>()).add(handle.id);
            packs.bounds(entity, model, scale);
            if(entity.group!=null) {
                entity.group.cost=new SceneCosts.Key(name,model.id(),packs.backend(model.id()),"world");
                entity.group.model(model.id());
                entity.group.items(packs.selector(model.id(),()->handle.forcedLevel));
            }
            packs.track(entity);
            return handle;
        } catch(RuntimeException | Error e) {
            forget(entity.getUniqueId());
            entity.remove();
            throw e;
        }
    }

    private void forget(UUID id) {
        Handle handle = handles.remove(id);
        if (handle == null) return;
        if(parts!=null) parts.retired(handle);
        packs.forget(id);
        var ids = owned.get(handle.owner);
        ids.remove(id);
        if (ids.isEmpty()) owned.remove(handle.owner);
    }

    int clear(String owner) {
        if(owner!=null) for(var plugin:List.copyOf(animationSync.owners()))
            if(plugin.getName().equals(owner)) animationSync.clear(plugin);
        return clear(owner,null,NativeDisplay.Reason.REMOVED);
    }
    int clear(Plugin source) {
        return clear(source.getName(),source,NativeDisplay.Reason.REMOVED);
    }
    private int clear(String owner,Plugin source,NativeDisplay.Reason reason) {
        if(parts!=null) parts.clear(owner,source);
        var ids = List.copyOf(owned.getOrDefault(owner, Set.of()));
        int count=0;
        for (UUID id : ids) {
            Handle handle = handles.get(id);
            if (handle != null && (source==null || handle.source==source)) {
                handle.remove();
                count++;
            }
        }
        if(source!=null) animationSync.clear(source);
        count+=nativeDisplays.clear(owner,reason,source);
        if(source!=null) nativeDisplays.revokeLayers(source);
        return count;
    }

    int clearAll() {
        stopped=true;
        if(parts!=null) parts.shutdown();
        for(var job:pending) job.completeExceptionally(new IllegalStateException("ModelCore stopped"));
        for (var binding : followers) binding.close();
        followers.clear();
        int count = handles.size()+nativeDisplays.size();
        if(furniture!=null) furniture.close();
        if(bindings!=null) bindings.shutdown();
        animationSync.shutdown();
        nativeDisplays.clear(null,NativeDisplay.Reason.SHUTDOWN);
        for (String owner : List.copyOf(owned.keySet())) clear(owner);
        nativeDisplays.clear(null);
        return count;
    }

    void follow(EntityBinding binding) {
        if (RuntimeThreads.REGIONS) {
            if(!isolated) throw new IllegalStateException("Folia attachments require the owning regional instance");
            var packet = binding.display instanceof NativeDisplays.Group group
                ? group.packet : ((Handle) binding.display).entity.group;
            packet.following = true;
        }
        if(binding.display instanceof NativeDisplays.Group group) group.hostBound=true;
        followers.add(binding);
    }

    /** Validate an exact owner and host lifetime. Null denotes a grouped Native display. */
    DisplayPart interactionTarget(Plugin owner,Entity host,ModelDisplay display) {
        for(var binding:followers) if(binding.display==display && !binding.follows(host))
            throw new IllegalArgumentException("Another entity owns this attachment");
        if(display instanceof Handle h && h.source==owner && handles.get(h.id)==h)
            return h.display();
        if(display instanceof NativeDisplays.Group group && nativeDisplays.owns(group)) {
            if(group.hosted) {
                if(furniture!=null && furniture.interactionTarget(host,group)) return null;
            } else if(group.source==owner && (!group.managed || host instanceof LivingEntity living &&
                bindings.find(owner,living).map(ModelBinding::display).orElse(null)==group)) return null;
        }
        throw new IllegalArgumentException("Expected a live display owned by this plugin or a matching hosted model");
    }

    void updateAttachments() {
        if(furniture!=null) furniture.tick();
        if(bindings!=null) bindings.beforeTick();
        // Callbacks can add new bindings during a move or retirement. Visit those next tick.
        for (int i = followers.size() - 1; i >= 0; --i) {
            var binding = followers.get(i);
            try {
                if (binding.update()) continue;
            } catch (RuntimeException | LinkageError error) {
                plugin.getLogger().warning("Cannot follow entity: " + error);
            }
            int last = followers.size() - 1;
            if (last < i) break; // disabled by a callback
            if (i != last) followers.set(i, followers.get(last));
            followers.remove(last);
            binding.close();
            try { binding.display.remove(); }
            catch (RuntimeException | LinkageError error) {
                plugin.getLogger().warning("Cannot remove attached display: " + error);
            }
        }
    }

    void afterFlush() {
        if(bindings!=null) bindings.afterFlush();
    }

    void tick() {
        nativeDisplays.tick();
        for (Handle h : handles.values()) {
            if (h.next == Long.MAX_VALUE || !h.entity.isValid() || h.entity.getWorld().getGameTime() < h.next) continue;
            try {
                h.apply(h.playback);
            } catch (RuntimeException error) {
                h.next = Long.MAX_VALUE;
                plugin.getLogger().warning("Cannot update " + h.id + ": " + error);
            }
        }
    }

    void migrate(Catalog next) { migrate(next,Set.of()); }
    void withdraw(Set<String> models) {
        for(var h:List.copyOf(handles.values())) if(models.contains(h.model.id())) h.remove();
        nativeDisplays.withdraw(models);
    }
    void migrate(Catalog next,Set<String> grouped) {
        catalog = next;
        publication = new Object();
        this.grouped=Set.copyOf(grouped);
        for (Handle h : List.copyOf(handles.values())) {
            try {
                int index = next.find(h.model.id());
                if (index < 0) throw new IllegalStateException("model removed");
                Catalog.Model model = next.get(index);
                var old = h.playback;
                int slot = remap(model, old.animation());
                if (slot < 0) throw new IllegalStateException("animation removed or ambiguous");
                h.set(model, remap(old.state(), slot), old.startedAt());
                if (h.resume != null) h.resume = remap(h.resume, slot);
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Retiring display " + h.id + " (" + h.owner + "): " + e);
                h.remove();
            }
        }
    }

    static int remap(Catalog.Model model, AnimationInfo old) {
        if (old.name().isEmpty()) return model.clips().isEmpty() ? old.index() : -1;
        int slot = -1;
        for (int i = 0; i < model.clips().size(); i++) {
            if (!model.clips().get(i).equalsIgnoreCase(old.name())) continue;
            if (slot >= 0) return -1;
            slot = i;
        }
        return slot;
    }

    static DisplayAnimation remap(DisplayAnimation old, int slot) {
        return new DisplayAnimation(slot, old.speed(), old.playback(), old.phase());
    }

    static ModelInfo playbackInfo(Catalog.Model current, ModelInfo info, Catalog.Model target) {
        // Idle/walk switches and pause/resume only change the clock. A new catalog
        // can reuse the same ID with different clip slots, timings or defaults.
        return current == target ? info : ApiBridge.info(target);
    }

    @EventHandler public void pluginDisabled(PluginDisableEvent event) {
        String name=event.getPlugin().getName();
        if(furniture!=null && name.equals("CraftEngine")) furniture.close();
        if(packs.virtual!=null && name.equals("CraftEngine")) packs.virtual.craftEngineDisabled();
        clear(name,event.getPlugin(),NativeDisplay.Reason.OWNER_DISABLED);
    }
    @EventHandler public void playerQuit(PlayerQuitEvent event) {
        if(furniture!=null) furniture.quit(event.getPlayer());
        if(bindings!=null) bindings.disconnected(event.getPlayer());
        nativeDisplays.forgetViewer(event.getPlayer());
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void unloaded(org.bukkit.event.world.WorldUnloadEvent event) {
        if(packs.virtual!=null) packs.virtual.unload(event.getWorld());
        nativeDisplays.unload(event.getWorld());
    }
    @EventHandler public void unloaded(org.bukkit.event.world.EntitiesUnloadEvent event) {
        if(furniture!=null) for(var e:event.getEntities()) furniture.removed(e);
        if(bindings!=null && !bindings.empty()) for(var e:event.getEntities()) bindings.removed(e,true);
        if(packs.virtual!=null || nativeDisplays.size()==0) return;
        for(var entity:event.getEntities()) if(entity instanceof ItemDisplay) nativeDisplays.removed(entity.getUniqueId());
    }
    @EventHandler public void removed(EntityRemoveEvent event) {
        if(furniture!=null) furniture.removed(event.getEntity());
        if(bindings!=null) bindings.removed(event.getEntity(),event.getCause()==EntityRemoveEvent.Cause.UNLOAD);
        if (packs.virtual!=null || !(event.getEntity() instanceof ItemDisplay display)) return;
        nativeDisplays.removed(display.getUniqueId());
        Handle h = handles.get(display.getUniqueId());
        if (h != null && !h.teleporting) forget(h.id);
    }

    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void died(org.bukkit.event.entity.EntityDeathEvent event) {
        if(bindings!=null) bindings.death(event.getEntity());
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void teleported(org.bukkit.event.entity.EntityTeleportEvent event) {
        if(bindings==null) return;
        bindings.teleported(event.getEntity());
        for(var follower:followers) follower.teleported(event.getEntity());
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void teleported(org.bukkit.event.player.PlayerTeleportEvent event) {
        if(bindings!=null) for(var follower:followers) follower.teleported(event.getPlayer());
    }

    private final class Handle implements WorldDisplay {
        boolean exported;
        final Plugin source;
        final String owner;
        final UUID id;
        final DisplayPart entity;
        Catalog.Model model;
        AnimationPlaybackImpl playback;
        DisplayAnimation resume;
        long elapsed, next;
        boolean transformed, teleporting;
        int forcedLevel=-1;

        @Override public Geometry geometry(Player viewer) {
            return packs.geometry(model.id(),display().group,viewer,forcedLevel,false);
        }
        @Override public void geometryLevel(int level) {
            var packet=display().group;
            packs.checkLevel(model.id(),packet,level);
            if(level<0 && forcedLevel>=0) packet.resumeAutomaticLod();
            forcedLevel=level;
        }

        Handle(Plugin source, Catalog.Model model, DisplayPart entity, AnimationPlaybackImpl playback) {
            this.source=source;
            this.owner = source.getName();
            this.model = model;
            this.entity = entity;
            id = entity.getUniqueId();
            // The service session only tracks catalog validity. Bind the first playback to
            // this handle as well, just like a subsequent play() or cross-page switch.
            next = playback.nextUpdateTick();
            Object generation = publication;
            this.playback = new AnimationPlaybackImpl(model,playback.model(),playback.state(),entity.getWorld(),
                () -> valid(generation),playback.startedAt());
        }

        @Override public UUID entityId() { return id; }
        @Override public boolean virtual() { requireMain(); return entity.real==null; }
        private PacketDisplays.Group deliveryGroup() {
            var group=display().group;
            if(group==null) throw new UnsupportedOperationException("Packet display required");
            return group;
        }
        @Override public void renderProfile(String name) { deliveryGroup().profile(name); }
        @Override public Delivery delivery() { return deliveryGroup().delivery(); }
        @Override public String modelId() { requireMain(); return model.id(); }
        @Override public boolean isAlive() {
            requireMain();
            return handles.get(id) == this && entity.isValid();
        }
        private DisplayPart display() {
            if (!isAlive()) throw new IllegalStateException("ModelCore display retired");
            return entity;
        }

        @Override public AnimationPlayback playback() { requireMain(); return playback; }

        @Override public void sampleBones(lab.modelcore.api.BoneSampler.Frame frame) {
            modules().require(RuntimeModules.Key.POINTS);
            var part=display();
            var buffer=RuntimeBones.match(frame,model.id(),packs.boneSource(model.id()));
            var at=part.real==null?part.group.at:part.real.getLocation();
            var transform=part.getTransformation();
            var size=transform.getScale();
            buffer.world(playback.state().animation(),playback.progress(),at,transform.getTranslation(),
                transform.getLeftRotation(),size.x(),size.y(),size.z(),transform.getRightRotation());
        }

        private void apply(AnimationPlaybackImpl value) {
            // ItemDisplay marks its metadata dirty even when the new stack is
            // equal to the current one. Moves can rebase the logical playback
            // clock without changing the carrier, so avoid repeating that packet.
            var nextStack = value.itemStack(packs.carriers);
            long deadline = value.nextUpdateTick();
            if (!nextStack.equals(entity.getItemStack())) entity.setItemStack(nextStack);
            playback = value;
            next = deadline;
        }

        private void applyClock(AnimationPlaybackImpl value) {
            playback = value;
            // The carrier was deliberately not sent, so its existing refresh
            // deadline remains authoritative. Recomputing it here could move a
            // due update into the future while the entity still holds the old
            // carrier stack.
        }

        private void set(Catalog.Model target, DisplayAnimation choice, long start) {
            if(grouped.contains(target.id())) throw new IllegalArgumentException("Use placeNative for "+target.id());
            ApiBridge.animation(target, choice.animation());
            var world = display().getWorld();
            Object generation = publication;
            apply(new AnimationPlaybackImpl(target, playbackInfo(model, playback.model(), target), choice, world,
                () -> valid(generation), start));
            if(entity.group!=null && model!=target) {
                forcedLevel=-1;
                entity.group.cost=new SceneCosts.Key(owner,target.id(),packs.backend(target.id()),"world");
                entity.group.items(packs.selector(target.id(),()->forcedLevel));
            }
            model = target;
            if (!transformed) packs.bounds(entity, model, entity.getTransformation().getScale().x);
        }

        // A retained playback session can outlive the display transaction that returned it.
        private boolean valid(Object generation) {
            return publication == generation && handles.get(id) == this;
        }

        @Override public void playAnimation(String name) {
            requireMain();
            var action=packs.action(model,name);
            set(action.model(),action.choice(),display().getWorld().getGameTime());
            resume=null;
        }

        @Override public void play(DisplayAnimation choice) {
            set(model, choice, display().getWorld().getGameTime());
            resume = null;
        }

        @Override public void switchModel(String id, DisplayAnimation choice) {
            requireMain();
            int index = catalog.find(id);
            if (index < 0) throw new IllegalArgumentException("unknown model " + id);
            set(catalog.get(index), choice, display().getWorld().getGameTime());
            resume = null;
        }

        @Override public void pause() {
            long now = display().getWorld().getGameTime();
            if (playback.state().speed() == DisplayAnimation.Speed.PAUSED) return;
            long age = now - playback.startedAt();
            var moving = playback.state();
            set(model, DisplayAnimation.paused(moving.animation(), playback.progress()), now);
            elapsed = age;
            resume = moving;
        }

        @Override public void resume() {
            long now = display().getWorld().getGameTime();
            if (resume == null) return;
            set(model, resume, now - elapsed);
            resume = null;
        }

        @Override public boolean move(Location location, int ticks) {
            if (ticks < 0 || ticks > 59) throw new IllegalArgumentException("Expected 0..59 interpolation ticks");
            location.checkFinite();
            var part = display();
            int previous = part.getTeleportDuration();
            if (ticks == previous) return move(location);
            part.setTeleportDuration(ticks);
            boolean moved = false;
            try { return moved = move(location); }
            finally { if (!moved && isAlive()) part.setTeleportDuration(previous); }
        }

        @Override public boolean move(Location location) {
            DisplayPart current = display();
            var previousWorld = current.getWorld();
            boolean upright = current.getPitch() == 0;
            long age = previousWorld.getGameTime() - playback.startedAt();
            teleporting = true;
            try {
                if (!current.teleport(location)) return false;
            } finally {
                teleporting = false;
            }
            if (current.getWorld() == previousWorld) {
                if (!transformed && upright != (current.getPitch() == 0))
                    packs.bounds(current, model, current.getTransformation().getScale().x);
                // Keep the carrier stack untouched. Its client clock is already
                // valid in this world. If its scheduled correction is already
                // due, apply it now instead of delaying the refresh by a tick.
                long now = previousWorld.getGameTime();
                var rebased = playback.rebase(previousWorld, now - age);
                if (next != Long.MAX_VALUE && now >= next) apply(rebased);
                else applyClock(rebased);
            } else {
                // Game time is owned by the destination world, so rebuild the
                // carrier while preserving the elapsed animation age.
                set(model, playback.state(), current.getWorld().getGameTime() - age);
            }
            return true;
        }

        @Override public void transform(Transformation value, int ticks) {
            if (ticks < 0 || !value.getTranslation().isFinite() || !value.getScale().isFinite()
                    || !value.getLeftRotation().isFinite() || !value.getRightRotation().isFinite())
                throw new IllegalArgumentException("invalid transform");
            var current = display();
            // START resets the client interpolation clock even when its value stays at zero.
            // An explicit snap must still stop an in-flight transition to the same target.
            if (current.getTransformation().equals(value)) {
                if (ticks == 0 && current.getInterpolationDuration() != 0) current.setInterpolationDuration(0);
                return;
            }
            current.setInterpolationDuration(ticks);
            if (ticks > 0 || current.getInterpolationDelay() != 0) current.setInterpolationDelay(0);
            transformed = true;
            entity.setDisplayWidth(0);
            entity.setDisplayHeight(0);
            entity.setTransformation(new Transformation(value.getTranslation(),value.getLeftRotation(),
                value.getScale(),value.getRightRotation()));
            entity.setViewRange(WorldPreview.range(model.blocks(), value.getScale().length()));
        }

        @Override public void scale(float scale) {
            WorldPreview.scale(scale);
            Transformation old = display().getTransformation();
            entity.setTransformation(new Transformation(new Vector3f(old.getTranslation()), old.getLeftRotation(),
                new Vector3f(scale), old.getRightRotation()));
            if (!transformed) packs.bounds(entity, model, scale);
            else entity.setViewRange(WorldPreview.range(model.blocks(), scale));
        }

        @Override public void brightness(Display.Brightness value) { display().setBrightness(value); }
        @Override public void visible(Player player, boolean visible) { packs.visible(display(), player, visible); }

        @Override public void remove() {
            requireMain();
            if (handles.get(id) != this) return;
            forget(id);
            entity.remove();
        }
    }

    static void requireMain() {
        // On Folia this only excludes arbitrary worker threads. Entity/location
        // ownership is checked independently before the first live-state access.
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("ModelCore display operations require the server thread");
    }
}

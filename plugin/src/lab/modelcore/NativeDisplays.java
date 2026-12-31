package lab.modelcore;

import java.util.*;
import lab.modelcore.RuntimeModules.Key;
import lab.modelcore.api.*;
import lab.modelcore.api.NativeDisplay.Representation;
import lab.modelcore.compiler.NativeMotion;
import lab.modelcore.render.motion.MotionSettings;
import lab.modelcore.render.motion.NativePoseFrame;
import lab.modelcore.compiler.NativeRig;
import lab.modelcore.pack.NativeLod;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Group lifecycle and low frequency native playback. Uses the runtime's one display ticker. */
final class NativeDisplays {
    private final Plugin plugin;
    volatile RuntimeModules modules;
    private Object pointGeneration=new Object();
    private final PackPublisher packs;
    private final ExternalDisplays quota;
    private final NativeMotion.Policy policy;
    private final int total;
    private final Set<Group> groups=new LinkedHashSet<>();
    private final Set<Group> dynamic=new LinkedHashSet<>();
    private final Set<Group> styled=new LinkedHashSet<>();
    private final Set<Group> parents=new LinkedHashSet<>();
    private final Set<Group> springGroups=new LinkedHashSet<>();
    private final Set<Group> customViews=new LinkedHashSet<>();
    private final List<Group> viewTick=new ArrayList<>();
    private final NativeViews.Items items=new NativeViews.Items();
    private final Map<UUID,Group> byEntity=new HashMap<>();
    private final Map<String,Integer> charges=new HashMap<>();
    private int count;
    private final List<Group> due=new ArrayList<>();
    // Snapshot the location once per ticker pass. Pack readiness and canSee still
    // apply to each individual display. ExternalDisplays evicts quitters.
    private static final class Viewer {
        final Location at=new Location(null,0,0,0);
        long tick;
    }
    private long tick;
    private final Map<UUID,Viewer> viewers=new HashMap<>();
    private final Map<World,PriorityQueue<Group>> schedules=new IdentityHashMap<>();
    private final NativePoseFrame frame=new NativePoseFrame(),distantFrame=new NativePoseFrame();
    private final Quaternionf normalizedParent=new Quaternionf();
    private final Set<String> shortClips=new HashSet<>();
    private final double margin,angularError;
    private final int maxInterval;

    NativeDisplays(Plugin plugin,PackPublisher packs,ExternalDisplays quota) {
        this.plugin=plugin;
        this.packs=packs;
        this.quota=quota;
        var c=plugin.getConfig();
        modules=RuntimeModules.read(c);
        var settings=MotionSettings.read(c);
        policy=settings.policy();
        margin=settings.margin();
        angularError=settings.angularError();
        maxInterval=settings.maxInterval();
        total=settings.total();
    }
    ModelCoreService.NativeMotionInfo info(NativeRig rig) {
        int moving=0;
        for(int i=0;i<rig.groups();i++) if(rig.moving(i)) moving++;
        return new ModelCoreService.NativeMotionInfo(rig.groups(),moving,policy.ticks(0),
            policy.ticks(policy.lodDistance()),policy.lodDistance());
    }
    static RuntimeSupport support(NativeRig rig,boolean packets,ModelCoreService.Feature feature) {
        String backend=packets?"Native PARTS (packet)":"Native PARTS (Bukkit)";
        var yes=new RuntimeSupport(RuntimeSupport.Status.SUPPORTED,backend,"");
        var controls=rig.controls();
        if(RuntimeThreads.REGIONS && (feature==ModelCoreService.Feature.DYNAMIC_ATTACHMENTS ||
                feature==ModelCoreService.Feature.VIEWER_APPEARANCE || feature==ModelCoreService.Feature.ANIMATION_SYNC))
            return RuntimeSupport.unsupported("Requires the Paper display scheduler");
        return switch(feature) {
            case PART_INTERACTIONS -> controls!=null?yes:new RuntimeSupport(RuntimeSupport.Status.APPROXIMATE,
                backend,"Only explicit fixed display-root regions are available without a Native skeleton");
            case BONE_POINTS -> controls!=null?yes:new RuntimeSupport(RuntimeSupport.Status.MISSING_RESOURCE,backend,
                "Export runtime_bones, runtime_locators or runtime_animation");
            case NATIVE_BONE_CONTROL, BONE_SPRINGS -> controls!=null &&
                    controls.nodes().stream().anyMatch(lab.modelcore.compiler.NativeControls.Node::writable)?yes:
                new RuntimeSupport(RuntimeSupport.Status.MISSING_RESOURCE,backend,"Export writable runtime_bones");
            case CHANNEL_MASKS, RUNTIME_ANIMATION -> rig.runtimeAnimation()!=null?yes:
                new RuntimeSupport(RuntimeSupport.Status.MISSING_RESOURCE,backend,"Enable runtime_animation");
            case DYNAMIC_ATTACHMENTS, VIEWER_APPEARANCE -> !packets?
                new RuntimeSupport(RuntimeSupport.Status.UNSUPPORTED,backend,"Requires a private packet transport"):
                feature==ModelCoreService.Feature.DYNAMIC_ATTACHMENTS && controls==null?
                new RuntimeSupport(RuntimeSupport.Status.MISSING_RESOURCE,backend,"Export the attachment point"):yes;
            case ANIMATION_SYNC -> rig.runtimeAnimation()==null || rig.runtimeAnimation().controller().layers().isEmpty()?yes:
                new RuntimeSupport(RuntimeSupport.Status.UNSUPPORTED,backend,"Automatic layers own their state transitions");
            default -> RuntimeSupport.unsupported("Use features() for non-display capabilities");
        };
    }
    void retirePublic(boolean apiDisabled) {
        for(var group:List.copyOf(groups)) if(group.source!=plugin || group.exported && (!group.hosted || apiDisabled))
            group.retire(null,group.hosted?NativeDisplay.Reason.RESOURCE_CHANGED:NativeDisplay.Reason.SHUTDOWN);
    }
    /** Called only on the owning thread, outside any render batch. Set the gates before
     * firing retirement callbacks so they cannot recreate the just-disabled resources. */
    void extensions(RuntimeModules previous) {
        var next=modules;
        if(!next.on(Key.POINTS)) {
            pointGeneration=new Object();
            for(var group:List.copyOf(groups)) {
                if(group.looks!=null) group.looks.clearConstraints();
                if(group.bonePose!=null && group.bonePose.constrained() &&
                        group.bonePose.constraints(BoneConstraints.NONE,false)) group.refreshOverrides();
            }
        }
        if(!next.on(Key.LOOKS)) for(var group:List.copyOf(styled))
            if(group.looks!=null) group.looks.reset();
        if(!next.on(Key.MOUNTS)) for(var group:List.copyOf(parents))
            if(group.mounts!=null) group.mounts.close();
        if(!next.on(Key.CHANNELS)) for(var group:List.copyOf(dynamic)) {
            if(!groups.contains(group)) continue;
            if(group.runtime.channelDriven()) quota.animationSync.displayRemoved(group);
            if(group.runtime.clearChannels() && groups.contains(group)) group.refreshOverrides();
        }
        if(!next.on(Key.SPRINGS)) {
            for(var group:List.copyOf(springGroups))
                if(group.bonePose.springs!=null) group.bonePose.springs.removeAll();
        } else if(!previous.on(Key.SPRINGS)) for(var group:List.copyOf(groups))
            if(group.bonePose!=null && group.bonePose.springs==null && !group.rig.controls().springs().isEmpty()) {
                group.ensureSprings().defaults(group.rig.controls().springs());
                group.refreshOverrides();
            }
    }
    int size() { return count; }
    int instances() { return groups.size(); }
    int controllers() { return dynamic.size(); }
    /** Explicit admin request only. Never poll a remote owner or walk every player. */
    List<String> diagnostics(Player viewer,TemplateRegistry templates) {
        var result=new ArrayList<String>();
        for(var group:dynamic) {
            if(result.size()>=8) break;
            var s=group.runtime.snapshot();
            var tracks=new StringJoiner(", ");
            for(var track:s.tracks()) tracks.add(track.key()+"="+track.clip()+"@"+Math.round(track.weight()*100)+"%");
            String mode=viewer==null?"PARTS":group.representation(viewer).name();
            String reason=!group.bonePose.overrides().isEmpty()?"manual":group.controlled()?"dynamic":
                viewer!=null && group.preferredRepresentation(viewer)!=group.representation(viewer)?"unavailable":"compatible";
            var line=templates.message("admin.animation",Map.of(
                "model",group.model.id(),"instance",s.instance(),"seconds",Math.round(s.seconds()*1000)/1000.,
                "states",s.states(),"tracks",tracks,"edits",group.bonePose.overrides().size(),
                "events",s.events(),"mode",mode,"reason",templates.message("admin."+reason),"faults",s.faults()));
            result.add(s.diagnostic().isEmpty()?line:line+" • "+s.diagnostic());
        }
        return result;
    }
    boolean owns(ModelDisplay display) {
        return display instanceof Group group && groups.contains(group) && group.source.isEnabled();
    }

    void diagnosisIds(Set<String> models, List<String> ids, int limit) {
        for (var group : groups) {
            if (ids.size() >= limit) return;
            if (models.contains(group.model.id()) && !group.entities.isEmpty() && group.isAlive())
                ids.add(RuntimeDiagnosis.selector(group.entities.getFirst().getUniqueId()));
        }
    }

    RuntimeDiagnosis.Instance diagnose(Player viewer, Set<String> models, String instance) {
        for (var group : groups) {
            if (!group.isAlive()) continue;
            var visual = viewer == null ? group : group.visual(viewer);
            if (!models.contains(group.model.id()) && !models.contains(visual.model.id())) continue;
            if (!group.diagnosisSelects(instance) && (visual == group || !visual.diagnosisSelects(instance))) continue;
            var scope = group.hosted ? group.managed ? RuntimeDiagnosis.Scope.CE_ELEMENTS : RuntimeDiagnosis.Scope.CE_PROVIDER
                : group.exported || group.managed && group.observeAudience != null || group.source != plugin
                    ? RuntimeDiagnosis.Scope.API : RuntimeDiagnosis.Scope.WORLD;
            var available = java.util.EnumSet.of(Representation.PARTS);
            if (visual == group && !group.controlled()) {
                if (group.supports(Representation.FRAMES)) available.add(Representation.FRAMES);
                if (!group.syncActive && group.supports(Representation.RAY)) available.add(Representation.RAY);
            }
            var effective = viewer == null ? null : group.representation(viewer);
            var preferred = viewer == null ? null : group.preferredRepresentation(viewer);
            var fallback = RuntimeDiagnosis.Fallback.NONE;
            var packet = visual.packet;
            if (viewer != null) {
                if (group.views != null) {
                    var choice = group.views.inspect(viewer);
                    if (choice.packet() != null) packet = choice.packet();
                    fallback = choice.fallback();
                } else if (visual != group) fallback = RuntimeDiagnosis.Fallback.APPEARANCE;
            }
            var isolation = packet == null ? group.managed ? RuntimeDiagnosis.Isolation.BUKKIT : RuntimeDiagnosis.Isolation.PUBLIC
                : packet.restrictedAudience() ? RuntimeDiagnosis.Isolation.PACKET : RuntimeDiagnosis.Isolation.PUBLIC;
            var audience = viewer != null && group.observeAudience != null ? group.observeAudience.apply(viewer)
                : RuntimeDiagnosis.Audience.UNKNOWN;
            if (viewer != null && !group.managed) {
                var allowed = packet != null ? RuntimeDiagnosis.Fact.of(group.accepts(viewer) && packet.permitted(viewer))
                    : RuntimeDiagnosis.Fact.UNKNOWN;
                audience = new RuntimeDiagnosis.Audience(RuntimeDiagnosis.Fact.UNKNOWN, allowed);
            }
            var support = visual != group ? support(visual.rig, packet != null, RuntimeDiagnosis.PREFLIGHT)
                : effective == null ? group.runtimeSupport(RuntimeDiagnosis.PREFLIGHT)
                : group.runtimeSupport(RuntimeDiagnosis.PREFLIGHT, effective);
            var ray = effective == Representation.RAY ? packs.rayVariant(group.model.id()) : null;
            String physical = ray == null ? visual.model.id() : ray.id();
            String action = visual.runtime == null ? visual.timing.name() : visual.runtime.primaryClip();
            return RuntimeDiagnosis.inspect(viewer, physical, effective == Representation.RAY ? "ray" : "native",
                action, scope, packet == null ? visual.at : packet.at, packet, visual.entities, packs, isolation,
                audience, preferred, effective, fallback, support, Set.copyOf(available));
        }
        return null;
    }
    void sampleReal(SceneCosts costs) {
        for(var group:groups) if(group.packet==null)
            costs.sample(new SceneCosts.Key(group.owner,group.model.id(),"native","world"),0,group.entities.size());
    }
    int size(String owner) { return charges.getOrDefault(owner,0); }
    int previews(String owner) {
        int result=0;
        for(var g:groups) if(g.owner.equals(owner)) result++;
        return result;
    }
    int clearPreviews(String owner) {
        int count=0;
        for(var group:List.copyOf(groups))
            if(group.owner.startsWith("preview:") && (owner==null || group.owner.equals(owner))) {
                group.remove();
                count++;
            }
        return count;
    }

    NativeDisplay place(String owner,Plugin source,Location at,Catalog.Model model,NativeRig rig,
                        DisplayAnimation animation,float scale) {
        return place(owner,source,at,model,rig,animation,scale,false,0);
    }
    Group placeManaged(String owner,Plugin source,Location at,Catalog.Model model,NativeRig rig,
                       DisplayAnimation animation,float scale) {
        return place(owner,source,at,model,rig,animation,scale,true,0);
    }
    /** Create the first private frame at the requested age, without replaying prior events. */
    Group resumeManaged(String owner,Plugin source,Location at,Catalog.Model model,NativeRig rig,
                        DisplayAnimation animation,long age) {
        if(age<0) throw new IllegalArgumentException("Negative playback age");
        if(age!=0 && rig.runtimeAnimation()!=null && !rig.runtimeAnimation().controller().layers().isEmpty())
            throw new UnsupportedOperationException("Restart state-driven animation explicitly to change transport");
        return place(owner,source,at,model,rig,animation,1,true,age);
    }
    private Group place(String owner,Plugin source,Location at,Catalog.Model model,NativeRig rig,
                        DisplayAnimation animation,float scale,boolean managed,long age) {
        if(!plugin.isEnabled() || !source.isEnabled()) throw new IllegalStateException("Owner disabled");
        at.checkFinite();
        Objects.requireNonNull(at.getWorld());
        ApiBridge.animation(model,animation.animation());
        WorldPreview.scale(scale);
        int n=rig.groups();
        if(n>policy.maxEntities() || n>total-count) throw new IllegalStateException("Native display budget exhausted");
        quota.checkCapacity(owner,n);
        var group=new Group(owner,at.clone(),model,rig,animation,scale);
        group.source=source;
        group.managed=managed;
        count+=n;
        charges.merge(owner,n,Integer::sum);
        groups.add(group);
        try {
            long now=group.start;
            group.start-=age;
            group.initializeRuntime(now);
            group.spawn();
            if(!plugin.isEnabled() || !source.isEnabled() || !group.isAlive()) throw new IllegalStateException("Native spawn cancelled");
            return group;
        } catch(RuntimeException | Error e) {
            group.retire(null,NativeDisplay.Reason.FAILURE);
            throw e;
        }
    }
    void withdraw(java.util.Set<String> ids) {
        for(var g:List.copyOf(groups)) if(ids.contains(g.model.id()))
            g.retire(null,NativeDisplay.Reason.RESOURCE_CHANGED);
    }
    void unload(World world) {
        for(var group:List.copyOf(groups)) if(group.world==world)
            group.retire(null,NativeDisplay.Reason.PART_LOST);
    }
    void removed(UUID id) {
        var g=byEntity.get(id);
        if(g!=null) g.retire(id,NativeDisplay.Reason.PART_LOST);
    }
    void migrate(ArtifactStore.Build old,ArtifactStore.Build next) {
        shortClips.clear();
        items.clear();
        // Validate a shared track just once, even if thousands of members use it.
        var slots=new HashMap<Track,Integer>();
        for(var g:List.copyOf(groups)) {
            if(!groups.contains(g)) continue;
            String id=g.model.id();
            int index=next.catalog().find(id);
            if(g.views!=null && !g.views.compatible()) {
                g.retire(null,NativeDisplay.Reason.RESOURCE_CHANGED);
                continue;
            }
            if(index<0 || !g.model.equals(next.catalog().get(index)) || !next.rigs().containsKey(id)
                    || !Objects.equals(old.rigVersions().get(id),next.rigVersions().get(id))) {
                if(index>=0 && g.syncActive && g.runtime==null && g.looks==null && g.views==null &&
                        old.pack()!=null && old.pack().equals(next.pack()) &&
                        Objects.equals(g.lod,next.lods().get(id))) {
                    var model=next.catalog().get(index);
                    var rig=next.rigs().get(id);
                    int slot=slots.computeIfAbsent(new Track(id,g.syncClip),key->g.replacementSlot(model,rig));
                    if(slot>=0 && g.remapSync(model,rig,slot)) continue;
                }
                g.retire(null,NativeDisplay.Reason.RESOURCE_CHANGED);
            } else {
                // Avoid pinning every earlier generation when handles have different creation times.
                g.rig=next.rigs().get(id);
                if(g.looks!=null) g.looks.migrate(old,next);
            }
        }
    }
    int clear(String owner) { return clear(owner,NativeDisplay.Reason.REMOVED); }
    int clear(String owner,NativeDisplay.Reason reason) {
        return clear(owner,reason,null);
    }
    int clear(String owner,NativeDisplay.Reason reason,Plugin source) {
        int result=0;
        var targets=new ArrayList<Group>();
        for(var g:groups) if((owner==null || owner.equals(g.owner)) && (source==null || g.source==source)) {
            // Count carriers once, before recursive ownership cleanup or callbacks
            // can remove child displays and auxiliary views.
            result+=g.rig.groups()+g.extraParts;
            targets.add(g);
        }
        for(var g:targets) g.retire(null,reason);
        return result;
    }
    private record Track(String id,int clip) {}
    enum Band { NEAR, FAR, ASLEEP }
    static Band band(double distance,double limit,double margin,Band previous) {
        if(distance>limit+(previous==Band.ASLEEP || previous==null?0:margin)) return Band.ASLEEP;
        double boundary=limit*.5+(previous==Band.NEAR?margin:previous==Band.FAR?-margin:0);
        return distance>boundary?Band.FAR:Band.NEAR;
    }
    static int interval(int base,int cap,double radians,double distance,double speedPerTick) {
        if(radians==0 || base>=cap || !(speedPerTick>0)) return base;
        return Math.max(base,Math.min(cap,(int)(distance*radians/speedPerTick)));
    }
    static long deadlineAfterMove(long next,long now) {
        if(next==Long.MAX_VALUE) return next;
        return next<=now?now:next;
    }
    static long initialDeadline(NativeMotion.Policy policy,long now,int interpolationTicks) {
        int cadence=interpolationTicks>0?interpolationTicks:policy.ticks(0);
        return now+Math.max(1,cadence);
    }
    // One queue entry per live group. Only change the sorting key outside the
    // heap. A regular move keeps the existing deadline and needs no queue work.
    private void setNext(Group group,long next) {
        if(group.queued) {
            if(group.next==next) return;
            schedules.get(group.world).remove(group);
            group.queued=false;
        }
        group.next=next;
        if(next==Long.MAX_VALUE || !groups.contains(group)) return;
        schedules.computeIfAbsent(group.world,ignored -> new PriorityQueue<>(Comparator
            .comparingLong((Group g)->g.next))).offer(group);
        group.queued=true;
    }
    void revokeLayers(Plugin owner) {
        if(!styled.isEmpty()) for(var g:List.copyOf(styled)) if(g.looks!=null) g.looks.clear(owner);
    }
    void forgetViewer(Player player) {
        if(!styled.isEmpty()) for(var g:List.copyOf(styled)) if(g.looks!=null) g.looks.forget(player);
        viewers.remove(player.getUniqueId());
        if(!customViews.isEmpty()) for(var g:List.copyOf(customViews)) g.forget(player);
    }
    void moveChildren() {
        if(!parents.isEmpty()) for(var g:List.copyOf(parents)) if(g.mount==null && g.mounts!=null)
            try { g.mounts.move(); }
            catch(RuntimeException error) { g.attachmentFailure(error); }
        // An attached child's anchor can have changed above. Move its projections last.
        if(!styled.isEmpty()) for(var g:List.copyOf(styled)) if(g.looks!=null) try { g.looks.move(); }
        catch(RuntimeException error) { g.failLooks(error); }
    }
    void tick() {
        if(groups.isEmpty()) return;
        tick++;
        // Advance before the render deadline queue and even if nobody sees the model.
        if(!dynamic.isEmpty()) for(var g:List.copyOf(dynamic)) if(groups.contains(g)) try {
            g.step();
        } catch(RuntimeException | LinkageError error) {
            plugin.getLogger().warning("Retiring runtime animation "+g.model.id()+": "+error);
            g.retire(null,NativeDisplay.Reason.FAILURE);
        }
        if(!springGroups.isEmpty()) for(var g:springGroups) {
            boolean paused=g.syncActive?g.syncPaused:g.runtime!=null?g.runtime.paused():
                g.animation.speed()==DisplayAnimation.Speed.PAUSED;
            g.bonePose.springs.tick(g.worldTick(),g.needsPose(),paused);
        }
        distantFrame.clear();
        try {
            for(var entry:schedules.entrySet()) {
                World world=entry.getKey();
                var queue=entry.getValue();
                if(queue.isEmpty()) continue;
                long now=world.getGameTime();
                while(!queue.isEmpty() && queue.peek().next<=now) {
                    var group=queue.poll();
                    group.queued=false;
                    due.add(group);
                }
            }
            // A retirement callback can pause, restart or remove another due group.
            for(var g:due) if(!g.queued && g.next!=Long.MAX_VALUE && groups.contains(g)) {
                try {
                    var first=g.entities.getFirst();
                    if(!first.isValid()) { g.retire(null,NativeDisplay.Reason.PART_LOST); continue; }
                    if(g.packet!=null) {
                        g.advance(g.world.getGameTime(),g.packet.nearest);
                        continue;
                    }
                    var tracked=first.real.getTrackedBy();
                    if(tracked.isEmpty()) {
                        g.band=Band.ASLEEP;
                        setNext(g,g.world.getGameTime()+10);
                        continue;
                    }
                    double min=Double.POSITIVE_INFINITY;
                    // All parts share a chunk, visibility and view range. Paper already indexes their trackers.
                    for(var player:tracked) {
                        if(!packs.ready(player) || !player.canSee(first.real) || player.getWorld()!=g.world) continue;
                        var viewer=viewers.computeIfAbsent(player.getUniqueId(),ignored -> new Viewer());
                        if(viewer.tick!=tick || viewer.at.getWorld()!=g.world) {
                            player.getLocation(viewer.at);
                            viewer.tick=tick;
                        }
                        min=Math.min(min,viewer.at.distanceSquared(g.at));
                    }
                    g.advance(g.world.getGameTime(),Math.sqrt(min));
                } catch(RuntimeException error) {
                    frame.clear();
                    plugin.getLogger().warning("Retiring Native group "+g.model.id()+": "+error);
                    g.retire(null,NativeDisplay.Reason.FAILURE);
                }
            }
            if(!styled.isEmpty()) for(var g:List.copyOf(styled)) if(g.mount==null && g.looks!=null) {
                try { g.looks.render(); }
                catch(RuntimeException error) { g.failLooks(error); }
            }
            if(!parents.isEmpty()) for(var g:List.copyOf(parents)) if(g.mount==null && g.mounts!=null)
                try { g.mounts.update(); }
                catch(RuntimeException error) { g.attachmentFailure(error); }
            if(!customViews.isEmpty()) {
                viewTick.addAll(customViews);
                for(var g:viewTick) if(g.views!=null) try {
                    g.views.update(g.world.getGameTime());
                } catch(RuntimeException | LinkageError error) {
                    plugin.getLogger().warning("Cannot refresh "+g.model.id()+" view: "+error);
                    g.retire(null,NativeDisplay.Reason.FAILURE);
                }
            }
        } finally { due.clear(); frame.clear(); viewTick.clear(); }
    }

    static boolean same(float[] v,float[] last,int a) {
        return NativeRig.samePose(v,0,last,a,10);
    }

    final class Group implements NativeDisplay,NativeBonePose.Access {
        NativeViews views;
        NativeBonePose bonePose;
        NativeLooks looks;
        int extraParts;
        Group mirrorOf;
        boolean inheritsPose;
        boolean inheritsGeometry;
        BitSet masked;
        NativeMounts mounts;
        NativeMounts.Link mount;
        boolean hostBound;
        Set<UUID> hidden;
        final String owner;
        final Location at;
        World world;
        Plugin source;
        boolean managed,hosted,exported;
        Runnable managedSaving;
        java.util.function.Consumer<Reason> managedRetired;
        java.util.function.Function<Player,RuntimeDiagnosis.Audience> observeAudience;
        java.util.function.BiConsumer<Player,Boolean> managedVisibility;
        Catalog.Model model;
        NativeRig rig;
        NativeLod lod;
        int forcedLevel=-1;
        final List<DisplayPart> entities=new ArrayList<>();
        PacketDisplays.Group packet;
        final float[] scratch=new float[10],last;
        final Quaternionf parent=new Quaternionf();
        final Vector3f offset=new Vector3f();
        java.util.function.Consumer<Reason> listener;
        boolean interpolate=true;
        Band band;
        boolean seam,deferred,firstTurn;
        double period,farPhase;
        final java.util.function.IntFunction<Transformation> farPose=this::farPose;
        long start,next,elapsed,parentUntil;
        boolean queued;
        double speed;
        float scale;
        DisplayAnimation animation,resume;
        AnimationInfo timing;
        boolean syncActive,syncPaused,syncFinished;
        int syncClip=-1;
        double syncPhase;
        int syncStride;
        long syncSequence=-1;

        Group(String owner,Location at,Catalog.Model model,NativeRig rig,DisplayAnimation animation,float scale) {
            this.owner=owner; this.at=at; this.world=at.getWorld(); this.model=model;
            this.rig=rig; this.animation=animation; this.scale=scale;
            this.lod=packs.lod(model.id());
            bonePose=rig.controls()==null?null:new NativeBonePose(rig.controls());
            last=new float[10*rig.groups()];
            timing=ApiBridge.animationInfo(model,animation.animation());
            start=world.getGameTime();
        }
        long worldTick() { return world.getGameTime(); }
        String syncBackend() { return packet==null?"Native PARTS (Bukkit)":"Native PARTS (packet)"; }
        record SyncClip(int index,double seconds) {}
        SyncClip validateSync(String name) {
            requireAlive();
            if(runtime!=null) runtime.validateBase(name);
            var action=packs.action(model,name);
            if(!action.model().id().equals(model.id()))
                throw new IllegalArgumentException("Synchronized binding cannot change the display model");
            int clip=action.choice().animation();
            if(runtime!=null && animation.animation()!=clip)
                throw new IllegalArgumentException("Select the matching base clip when placing the runtime display");
            return new SyncClip(clip,ApiBridge.animationInfo(model,clip).seconds());
        }
        record PlaybackState(DisplayAnimation animation,DisplayAnimation resume,long start,long elapsed,
                             boolean synchronizedPlayback,int clip,double phase,long sequence,boolean paused,boolean finished,
                             AnimationRuntime.BaseState base) {}
        PlaybackState savePlayback() {
            return new PlaybackState(animation,resume,start,elapsed,syncActive,syncClip,syncPhase,syncSequence,syncPaused,syncFinished,
                runtime==null?null:runtime.saveBase());
        }
        void restorePlayback(PlaybackState state) {
            if(!groups.contains(this)) return;
            animation=state.animation;
            resume=state.resume;
            start=state.start;
            elapsed=state.elapsed;
            timing=ApiBridge.animationInfo(model,animation.animation());
            syncActive=state.synchronizedPlayback;
            syncClip=state.clip;
            syncPhase=state.phase;
            syncSequence=state.sequence;
            syncPaused=state.paused;
            syncFinished=state.finished;
            if(runtime!=null) runtime.restoreBase(state.base);
            if(looks!=null) looks.refreshAll();
            if(views!=null) views.clockChanged();
            reset();
        }
        void configureSync(SyncClip target) {
            // Keep-pose joining reads the previous action before changing its index.
            syncPhase=progress();
            syncClip=target.index();
            if(runtime!=null) runtime.bindBase();
            boolean changed=animation.animation()!=syncClip;
            if(changed) animation=DisplayAnimation.standard(syncClip);
            timing=ApiBridge.animationInfo(model,syncClip);
            syncActive=true;
            syncSequence=-1;
            if(changed && looks!=null) looks.refreshAll();
            if(views!=null) views.clockChanged();
        }
        double syncPhase() { return syncPhase; }
        private int replacementSlot(Catalog.Model page,NativeRig target) {
            if(target==null || timing.name().isEmpty() || page.blocks()!=model.blocks() ||
                    !page.sprite().equals(model.sprite())) return -1;
            int slot=ExternalDisplays.remap(page,timing);
            if(slot<0 || !model.motions().get(syncClip).equals(page.motions().get(slot)) ||
                    !rig.sameTrack(syncClip,target,slot)) return -1;
            return slot;
        }
        private boolean remapSync(Catalog.Model page,NativeRig target,int slot) {
            // The selected motion is byte-for-byte identical. Moving its index
            // does not cross markers or require replacing any client entities.
            if(bonePose!=null) try { bonePose.bind(target.controls()); }
            catch(IllegalArgumentException | IllegalStateException incompatible) { return false; }
            model=page;
            rig=target;
            animation=ExternalDisplays.remap(animation,slot);
            syncClip=slot;
            timing=ApiBridge.animationInfo(model,slot);
            return true;
        }
        void syncSample(PacketDisplays.Group target) {
            if(syncStride>0) target.sample(syncStride);
            else target.syncPose();
        }
        void applySync(int clip,double phase,long sequence,int stride,boolean control) {
            requireAlive();
            if(clip<0 || clip>=model.clips().size() || !(phase>=0 && phase<=1) || !Double.isFinite(phase))
                throw new IllegalArgumentException("Invalid synchronized Native sample");
            boolean initial=syncSequence<0;
            boolean changed=initial || syncPhase!=phase || syncClip!=clip;
            syncActive=true; syncClip=clip; syncPhase=phase; syncSequence=sequence;
            syncStride=stride;
            if(packet!=null && !packet.watching()) {
                if(runtime!=null) runtime.positionBase(phase);
                if(changed) deferred=true;
                return;
            }
            if(packet!=null && control) packet.syncPose();
            if(runtime!=null) {
                runtime.positionBase(phase);
                if(!unobserved()) setNext(this,world.getGameTime());
                return;
            }
            if(!unobserved() && (deferred || changed || springActive())) {
                // A joining viewer needs every part, including static groups. Leave
                // the initial full draw to advance() before the first packet flush.
                if(deferred) { setNext(this,world.getGameTime()); return; }
                // Spring integration happens just after the group clock. Defer its
                // part sample to that same tick, avoiding a one-step lag.
                if(springActive()) { setNext(this,world.getGameTime()); return; }
                if(packet!=null) syncSample(packet);
                draw(clip,phase,0,initial);
                // The group publishes each new sample. Packet wakeups reschedule
                // a full draw when needed, without a linear heap removal per tick.
                setNext(this,packet==null?world.getGameTime()+1:Long.MAX_VALUE);
            }
        }
        void clearSync() {
            if(!syncActive || !groups.contains(this)) return;
            // A clock anchored to an integral world tick cannot preserve an
            // arbitrary fractional (or terminal) phase. Park it exactly instead.
            if(runtime!=null) runtime.releaseBase();
            else {
                resume=animation.speed()==DisplayAnimation.Speed.PAUSED?DisplayAnimation.standard(syncClip):animation;
                elapsed=Math.round(syncPhase*timing.seconds()*20/resume.speed().factor());
                animation=DisplayAnimation.paused(syncClip,syncPhase);
            }
            syncActive=syncPaused=syncFinished=false; syncClip=-1; syncSequence=-1;
            if(views!=null) views.clockChanged();
            reset();
        }
        private AnimationHost input=AnimationHost.DEFAULT;
        private Location previous;
        private boolean dynamicBounds;
        AnimationRuntime runtime;
        void host(AnimationHost value) { input=Objects.requireNonNull(value); }
        void rebaseClock() {
            if(runtime!=null) {
                runtime.rebase(world.getGameTime());
                previous=at.clone();
            }
        }
        private AnimationRuntime.Clip clip(String name) {
            var action=packs.action(model,name);
            var target=packs.rig(action.model().id());
            if(target==null || target.runtimeAnimation()==null || !rig.controls().compatible(target.controls()))
                throw new IllegalArgumentException("Incompatible runtime clip "+name+" for "+model.id());
            return AnimationRuntime.Clip.of(target.runtimeAnimation(),action.choice().animation(),rig.controls().bones());
        }
        private void initializeRuntime(long now) {
            if(modules.on(Key.SPRINGS) && bonePose!=null && !rig.controls().springs().isEmpty())
                ensureSprings().defaults(rig.controls().springs());
            if(rig.runtimeAnimation()==null) return;
            previous=at.clone();
            var loop=looping()?AnimationController.Loop.LOOP:
                animation.playback()==DisplayAnimation.Playback.HOLD?AnimationController.Loop.HOLD:AnimationController.Loop.ONCE;
            boolean paused=animation.speed()==DisplayAnimation.Speed.PAUSED;
            var base=new AnimationController.Track("base",timing.name(),loop,AnimationController.Blend.OVERRIDE,
                0,"",1,paused?1:animation.speed().factor(),0,true);
            runtime=new AnimationRuntime(rig.runtimeAnimation(),rig.controls(),this::clip,base,
                now==start?animation.phase():PlaybackMath.progress(timing,animation,start,now),
                paused,now,new AnimationRuntime.Output() {
                    public void check() { requireAlive(); }
                    public boolean channels() { return modules.on(Key.CHANNELS); }
                    public UUID world() { return world.getUID(); }
                    public boolean needsPose() { return entities.isEmpty() || Group.this.needsPose(); }
                    public BonePose locator(String key,double fraction,double phase,double[] local) {
                        var point=at.clone();
                        if(!input.teleport() && previous.getWorld()==world) {
                            point.setX(previous.getX()+(at.getX()-previous.getX())*fraction);
                            point.setY(previous.getY()+(at.getY()-previous.getY())*fraction);
                            point.setZ(previous.getZ()+(at.getZ()-previous.getZ())*fraction);
                            point.setYaw((float)(previous.getYaw()+Math.IEEEremainder(at.getYaw()-previous.getYaw(),360)*fraction));
                            point.setPitch((float)(previous.getPitch()+(at.getPitch()-previous.getPitch())*fraction));
                        }
                        bonePose.sample(rig.controls(),animation.animation(),phase,local);
                        return bonePose.pose(key,point,offset,parent,scale);
                    }
                });
            dynamicBounds=controlled();
            dynamic.add(this);
        }
        void step() {
            if(!source.isEnabled()) { retire(null,Reason.OWNER_DISABLED); return; }
            if(!isAlive()) { retire(null,Reason.PART_LOST); return; }
            long now=world.getGameTime();
            if(!runtime.tick(now,input) || !groups.contains(this)) return;
            previous.setX(at.getX()); previous.setY(at.getY()); previous.setZ(at.getZ());
            previous.setYaw(at.getYaw()); previous.setPitch(at.getPitch());
            long prior=start;
            start=now-runtime.elapsedTicks();
            boolean force=controlled();
            boolean changed=force!=dynamicBounds;
            if(changed) {
                dynamicBounds=force;
                if(!unobserved()) for(var part:entities) bounds(part);
            }
            if(views!=null) {
                if(force) views.forceParts();
                else {
                    if(prior!=start || changed) views.reset(now,0);
                    views.restorePreferences();
                }
            }
            if((changed || !force && prior!=start) && !unobserved()) resetParts(now,0);
            if(!deferred && next==Long.MAX_VALUE && !unobserved()) setNext(this,now);
        }
        @Override public AnimationController controller() {
            requireAlive();
            if(runtime==null) throw new UnsupportedOperationException("Enable runtime_animation on "+model.id());
            return runtime;
        }
        private void sampleLocal(int clip,double phase) {
            if(runtime!=null) bonePose.sampleMixed(rig.controls(),clip,phase,runtime.local(),runtime.revision());
            else if(bonePose!=null) bonePose.sample(rig.controls(),clip,phase);
        }
        private void legacyOnly() {
            if(runtime!=null) throw new IllegalStateException("Use controller().play or trigger for runtime_animation models");
        }
        void wake() {
            if(deferred || band==Band.ASLEEP) setNext(this,world.getGameTime());
        }
        void spawn() {
            if(packs.virtual!=null) {
                packet=packs.virtual.create(at,(group,reason)->retire(null,reason),this::wake);
                packet.cost=new SceneCosts.Key(owner,model.id(),"native","world");
                packet.model(model.id());
                if(managed) packet.privateConnections();
                packet.motion(policy.lodDistance(),margin);
            }
            var stacks=packs.items(model.id(),0).items();
            for(int i=0;i<rig.groups();i++) {
                ItemStack stack=stacks[i];
                if(packet!=null) {
                    // The first eligible viewer wakes the group before the spawn batch is encoded.
                    entities.add(packet.add(stack,null));
                    continue;
                }
                ItemDisplay e=world.spawn(at,ItemDisplay.class,display->{
                    display.setVisibleByDefault(false);
                    display.setPersistent(false);
                    display.setItemDisplayTransform(packs.itemContext());
                    display.setBillboard(Display.Billboard.FIXED);
                    display.setItemStack(stack);
                });
                if(!groups.contains(this) || !e.isValid()) {
                    e.remove();
                    throw new IllegalStateException("Native part spawn cancelled");
                }
                entities.add(new DisplayPart(e));
                byEntity.put(e.getUniqueId(),this);
            }
            reset();
            if(packet!=null && lod!=null) packet.items(packs.selector(model.id(),()->forcedLevel));
            if(packet!=null) packet.track();
            else for(var e:entities) {
                requireAlive();
                bounds(e);
                packs.track(e,managed);
            }
        }
        boolean customParent() { return !offset.equals(0,0,0) || !parent.equals(0,0,0,1); }
        boolean needsPose() { return !unobserved() || looks!=null && looks.watching(); }
        boolean unobserved() {
            return packet!=null ? !packet.watching()
                : band==Band.ASLEEP && entities.getFirst().real.getTrackedBy().isEmpty();
        }
        void bounds(DisplayPart e) {
            bounds(e,model);
        }
        void bounds(DisplayPart e,Catalog.Model source) {
            packs.bounds(e,source,scale);
            if(customParent() || controlled()) {
                e.setDisplayHeight(0);
                e.setDisplayWidth(0);
            }
            e.setViewRange(Math.max(e.getViewRange(),(float)((policy.lodDistance()+margin)/64)));
        }
        boolean looping() {
            return animation.playback()==DisplayAnimation.Playback.LOOP ||
                animation.playback()==DisplayAnimation.Playback.DEFAULT &&
                (timing.defaultPlayback()==DisplayAnimation.Playback.LOOP ||
                 timing.defaultPlayback()==DisplayAnimation.Playback.DEFAULT);
        }
        private Transformation farPose(int index) {
            if(bonePose!=null && bonePose.active()) {
                rig.pose(animation.animation(),index,farPhase,scratch);
                bonePose.sample(rig.controls(),animation.animation(),farPhase);
                bonePose.apply(index,scratch);
                // Overrides belong to one Group. Never reuse a transform from the
                // shared distant frame cache for another instance.
                return distantFrame.snapshot(scale,offset,parent,scratch,index,false);
            }
            if(!rig.changes(animation.animation(),index)) return null;
            distantFrame.prepare(rig,animation.animation(),farPhase,scale,offset,parent);
            var target=distantFrame.transform(index);
            if(target!=null) return target;
            rig.pose(animation.animation(),index,farPhase,scratch);
            return distantFrame.snapshot(scale,offset,parent,scratch,index,true);
        }
        void advance(long now,double distance) {
            Band old=band;
            band=band(distance,policy.lodDistance(),margin,old);
            if(deferred && (packet==null || packet.watching())) {
                deferred=false;
                for(var e:entities) bounds(e);
                // Only the returning parts need a snap. Other viewers may still
                // be interpolating the parent on their Ray or frame display.
                resetParts(now,0);
                return;
            }
            if(band==Band.ASLEEP) { setNext(this,packet!=null?Long.MAX_VALUE:now+10); return; }
            if(syncActive) {
                if(syncSequence>=0 && !unobserved()) {
                    if(packet!=null) syncSample(packet);
                    draw(syncClip,syncPhase,0,false);
                    setNext(this,packet!=null && runtime==null && !springActive()?Long.MAX_VALUE:now+1);
                } else setNext(this,packet!=null?Long.MAX_VALUE:now+10);
                return;
            }
            if(runtime!=null || springActive() || mounts!=null || mount!=null) {
                int ticks=policy.ticks(band==Band.NEAR?0:policy.lodDistance());
                if(packet!=null) packet.sample(policy.ticks(policy.lodDistance()));
                draw(phase(now),interpolate?ticks:0,false);
                setNext(this,now+ticks);
                return;
            }
            var current=state(now);
            if(current.finished() || old==Band.ASLEEP || seam || speed==0) {
                if(packet!=null) packet.syncPose();
                draw(current.progress(),0,false);
                seam=false;
                // The next server tick must present a narrow peak at the seam or wake.
                // Ordinary look-ahead would publish the pose after the peak instead.
                firstTurn=!current.finished() && speed!=0 &&
                    rig.sampleTicks(animation.animation(),current.progress(),period,2)==1;
                setNext(this,current.finished() || speed==0?Long.MAX_VALUE:now+1);
                return;
            }
            int clip=animation.animation();
            int base=policy.ticks(band==Band.NEAR?0:policy.lodDistance());
            int ticks=rig.sampleTicks(clip,current.progress(),period,
                interval(base,maxInterval,angularError,distance,speed));
            boolean closed=looping() && rig.closed(clip);
            int end=Math.max(1,(int)Math.ceil((1-current.progress())*period-1e-9));
            if(!closed) ticks=Math.min(ticks,end);
            // A two-tick cycle must publish the first peak on tick one. Looking
            // one tick ahead at that point would jump straight to the bind pose.
            boolean present=firstTurn || period<=2*policy.ticks(0)+1e-9;
            firstTurn=false;
            if(packet!=null) {
                int far=rig.sampleTicks(clip,current.progress(),period,policy.ticks(policy.lodDistance()));
                if(!closed) far=Math.min(far,end);
                if(!closed && ticks==end) packet.syncPose();
                else if(far<=ticks || !interpolate || present) packet.sample(ticks);
                else {
                    farPhase=!closed && far==end?1:phase(now+far);
                    packet.sample(far,farPose);
                }
            }
            if(!interpolate || present) draw(current.progress(),interpolate?ticks:0,false);
            else if(!closed && ticks==end) draw(1,ticks,false);
            else draw(phase(now+ticks),ticks,false);
            setNext(this,now+ticks);
            seam=!closed && ticks==end;
        }
        void draw(double phase,int ticks,boolean all) { draw(animation.animation(),phase,ticks,all); }
        void draw(int clip,double phase,int ticks,boolean all) {
            if(runtime!=null || bonePose!=null && (bonePose.active() || all)) sampleLocal(clip,phase);
            // A wake can bring an entire crowd into view together. A regular
            // animation sample omits stationary groups, so it cannot by itself
            // initialize a full spawn, even at the exact same phase.
            // A runtime override is instance state. Sharing a sampled frame would
            // leak one display's correction into another display with the same pose.
            boolean share=masked==null && runtime==null && (bonePose==null || !bonePose.active());
            share&=!all || packet!=null;
            boolean reuse=share && frame.prepare(rig,clip,phase,scale,offset,parent) && (!all || frame.complete());
            var cost=packs.costs.active()?packs.costs.row(packet==null?
                new SceneCosts.Key(owner,model.id(),"native","world"):packet.cost):null;
            if(cost!=null) {
                if(reuse) cost.add(SceneCosts.Metric.HITS,1);
                else if(bonePose!=null && (runtime!=null || bonePose.active() || all))
                    cost.add(SceneCosts.Metric.BONES,rig.controls().nodes().size());
            }
            for(int i=0;i<entities.size();i++) {
                if(runtime==null && !all && !controlled() && !rig.changes(clip,i)) continue;
                var e=entities.get(i);
                var value=share?frame.value(i):scratch;
                if(!reuse) rig.pose(clip,i,runtime==null?phase:0,value);
                if(bonePose!=null && bonePose.active()) bonePose.apply(i,value);
                if(masked!=null && masked.get(i)) value[7]=value[8]=value[9]=0;
                int a=10*i;
                if(same(value,last,a)) {
                    // A pause or snap can interrupt interpolation to this same target.
                    if(all && ticks==0 && e.getInterpolationDuration()!=0) e.setInterpolationDuration(0);
                    continue;
                }
                if(cost!=null) cost.add(SceneCosts.Metric.UPDATES,1);
                System.arraycopy(value,0,last,a,10);
                if(e.getInterpolationDuration()!=ticks) e.setInterpolationDuration(ticks);
                // start_interpolation is a trigger. Repeating zero marks the
                // field dirty and resets the client's clock for each new target.
                if(ticks>0 || e.getInterpolationDelay()!=0) e.setInterpolationDelay(0);
                e.setTransformation(frame.snapshot(scale,offset,parent,value,i,share));
            }
            if(all && share) frame.markComplete();
        }
        PlaybackMath.State state(long now) { return PlaybackMath.at(timing,animation,start,now); }
        double phase(long now) { return runtime!=null?runtime.progress():PlaybackMath.progress(timing,animation,start,now); }
        void reset() { reset(0); }
        void reset(int ticks) {
            if(looks!=null) looks.dirty();
            if(mounts!=null) mounts.dirty();
            long now=world.getGameTime();
            parentUntil=now+ticks;
            if(views!=null) views.reset(now,ticks);
            resetParts(now,ticks);
        }
        private void resetParts(long now,int ticks) {
            if(unobserved()) {
                deferred=true;
                band=Band.ASLEEP;
                setNext(this,packet!=null?Long.MAX_VALUE:now+10);
                return;
            }
            deferred=false;
            if(packet!=null) packet.syncPose();
            if(syncActive && syncSequence>=0) {
                draw(syncClip,syncPhase,ticks,true);
                setNext(this,now+1);
                band=null;
                return;
            }
            if(runtime!=null || springActive() || mounts!=null || mount!=null) {
                draw(phase(now),ticks,true);
                setNext(this,now+1);
                band=null;
                return;
            }
            var value=state(now);
            draw(value.progress(),ticks,true);
            int clip=animation.animation();
            period=animation.speed()==DisplayAnimation.Speed.PAUSED?0:timing.seconds()*20/animation.speed().factor();
            speed=period==0?0:rig.speed(clip,packs.radius(model))*scale/period;
            // The source chain can animate while its baked part is stationary.
            if(period>0 && controlled()) speed=Double.POSITIVE_INFINITY;
            long deadline=Long.MAX_VALUE;
            firstTurn=false;
            if(!value.finished() && speed!=0) {
                if(period<2 && shortClips.add(model.id()+"/"+clip))
                    plugin.getLogger().warning("Native "+model.id()+"/"+timing.name()+
                        " is shorter than two server ticks at playback speed "+animation.speed()+
                        ". A 20 Hz server cannot reproduce every motion peak.");
                int base=policy.ticks(0);
                int step=rig.sampleTicks(clip,value.progress(),period,base);
                firstTurn=ticks==0 && (step<base || base<Integer.MAX_VALUE &&
                    rig.sampleTicks(clip,value.progress(),period,base+1)<=base);
                deadline=ticks>0?initialDeadline(policy,now,ticks):now+step;
            }
            setNext(this,deadline);
            band=null;
            seam=false;
        }
        void requireAlive() {
            ExternalDisplays.requireMain();
            if(!groups.contains(this)) throw new IllegalStateException("Native group retired");
        }
        public String modelId() { ExternalDisplays.requireMain(); return model.id(); }
        public boolean virtual() { ExternalDisplays.requireMain(); return packet!=null; }
        private PacketDisplays.Group deliveryGroup() {
            requireAlive();
            if(packet==null) throw new UnsupportedOperationException("Packet display required");
            return packet;
        }
        @Override public void renderProfile(String name) { deliveryGroup().profile(name); }
        @Override public Delivery delivery() { return deliveryGroup().delivery(); }
        public List<UUID> entityIds() {
            ExternalDisplays.requireMain();
            return entities.stream().map(DisplayPart::getUniqueId).toList();
        }
        boolean diagnosisSelects(String query) {
            for (var part : entities) if (RuntimeDiagnosis.selects(part.getUniqueId(), query)) return true;
            return views != null && views.selects(query);
        }
        public List<BoneNode> boneNodes() {
            requireAlive();
            return modules.on(Key.POINTS)?NativeBonePose.describe(rig.controls()):List.of();
        }
        public RuntimeSupport runtimeSupport(ModelCoreService.Feature feature) {
            ExternalDisplays.requireMain();
            if(!isAlive()) return new RuntimeSupport(RuntimeSupport.Status.RETIRED,"","Display retired");
            if(!modules.supports(feature)) return RuntimeSupport.unsupported("Module disabled: "+feature);
            if(feature==ModelCoreService.Feature.PART_INTERACTIONS && !modules.on(Key.POINTS))
                return new RuntimeSupport(RuntimeSupport.Status.APPROXIMATE,"Native PARTS",
                    "Bone points disabled. Only explicit fixed display-root regions are available");
            return support(rig,packet!=null,feature);
        }
        public RuntimeSupport runtimeSupport(ModelCoreService.Feature feature,Representation representation) {
            var plan=NativeDisplay.super.runtimeSupport(feature,representation);
            if(representation!=Representation.PARTS && plan.status()==RuntimeSupport.Status.APPROXIMATE && (controlled() ||
                    syncActive && representation==Representation.RAY))
                return new RuntimeSupport(RuntimeSupport.Status.REQUIRES_NATIVE,"Native PARTS",
                    "Current procedural controls or synchronization require PARTS");
            return plan;
        }
        public void constraints(BoneConstraints value) {
            requireAlive();
            modules.require(Key.POINTS);
            if(bonePose==null) throw new UnsupportedOperationException("No Native runtime bones");
            if(bonePose.constraints(value,false)) refreshOverrides();
        }
        void requirePoints() { modules.require(Key.POINTS); }
        public Map<String,BoneOverride> boneOverrides() { requireAlive(); return bonePose==null?Map.of():bonePose.overrides(); }
        boolean controlled() {
            return mount!=null || mounts!=null || springActive() || bonePose!=null && (bonePose.constrained() || !bonePose.overrides().isEmpty()) ||
                runtime!=null && (!runtime.baked(timing.name()) || animation.speed()!=DisplayAnimation.Speed.NORMAL || !looping());
        }
        boolean sameRuntime(Group child) { return groups.contains(child); }
        PacketDisplays transport() { return packs.virtual; }
        int treeLimit() { return policy.maxEntities(); }
        int farTicks() { return policy.ticks(policy.lodDistance()); }
        int cadence() { return policy.ticks(0); }
        int cadence(double distance) { return policy.ticks(distance); }
        double margin() { return margin; }
        double lodDistance() { return policy.lodDistance(); }
        boolean accepts(Player player) {
            return allowed(player) && (!managed || packet.permitted(player)) && (mount==null || mount.permits(player));
        }
        Group visual(Player viewer) { return looks==null?this:looks.visual(viewer); }
        boolean slotVisible(Player viewer,NativeMounts.Link link) {
            return looks==null || looks.visible(viewer,link);
        }
        private boolean gated;
        void refreshGate() {
            boolean needed=mount!=null || looks!=null || views!=null;
            if(gated==needed) return;
            gated=needed;
            packet.filter(!needed?null:viewer->accepts(viewer) &&
                visual(viewer)==this && (views==null || views.effective(viewer)==Representation.PARTS));
        }
        PackPublisher publisher() { return packs; }
        void warn(String message) { plugin.getLogger().warning(message); }
        NativeLooks ensureLooks() {
            if(looks==null) {
                looks=new NativeLooks(this);
                styled.add(this);
            }
            return looks;
        }
        void removeLooks() {
            styled.remove(this);
            looks=null;
            if(groups.contains(this)) refreshGate();
        }
        void failLooks(RuntimeException error) {
            warn("Retiring appearances on "+model.id()+": "+error);
            if(looks!=null) looks.shutdown();
        }
        int mirrorPoint(NativeMounts.Link link) {
            return mirrorOf.looks==null?-1:mirrorOf.looks.mirrorPoint(this,link);
        }
        Group mirror(Catalog.Model target,NativeRig shape,int clip,boolean follow,BitSet mask,BoneConstraints recipe) {
            int n=shape.groups();
            if(n>policy.maxEntities() || n>total-count) throw new IllegalStateException("Native appearance budget exhausted");
            quota.checkCapacity(owner,n);
            var view=new Group(owner,at.clone(),target,shape,DisplayAnimation.standard(clip),scale);
            view.mirrorOf=this;
            // Material variants can have another catalog ID. Only inherit corrections for
            // a proven equivalent track and skeleton, never by matching bone names alone.
            view.inheritsPose=bonePose!=null && view.bonePose!=null && (target.id().equals(model.id())
                || rig.samePoseTrack(animation.animation(),shape,clip));
            if(view.inheritsPose && !target.id().equals(model.id())) view.runtime=runtime;
            view.source=source;
            view.masked=mask;
            if(follow) {
                view.runtime=runtime;
                if(recipe==null) view.bonePose=bonePose;
            }
            if(recipe!=null) {
                requirePoints();
                if(view.bonePose==null) throw new UnsupportedOperationException("No runtime controls for "+target.id());
                view.bonePose.constraints(recipe,true);
                if(follow) view.bonePose.inherit(bonePose);
            }
            view.parent.set(parent);
            view.offset.set(offset);
            Arrays.fill(view.last,Float.NaN);
            view.packet=packs.virtual.create(at,(p,r)->failLooks(new IllegalStateException("Lost appearance "+r)),
                ()->view.next=Long.MIN_VALUE);
            try {
                view.packet.cost=new SceneCosts.Key(owner,target.id(),"native","world");
                view.packet.inherit(packet);
                view.packet.filter(player->accepts(player) && visual(player)==view);
                view.packet.motion(policy.lodDistance(),margin);
                var stacks=packs.items(target.id(),0).items();
                for(int i=0;i<n;i++) {
                    var part=view.packet.add(stacks[i],null);
                    view.entities.add(part);
                    view.bounds(part);
                }
                view.packetInterpolation(entities.getFirst().getTeleportDuration());
                view.inheritsGeometry=view.lod!=null && (follow || view.inheritsPose);
                if(view.lod!=null) view.packet.items(packs.selector(target.id(),view::effectiveLevel));
                view.packet.track();
                extraParts+=n;
                count+=n;
                charges.merge(owner,n,Integer::sum);
                return view;
            } catch(RuntimeException | Error error) { view.packet.close(); throw error; }
        }
        void releaseMirrors(int parts) {
            extraParts-=parts;
            count-=parts;
            charges.compute(owner,(k,n)->n==parts?null:n-parts);
        }
        public ViewerAppearance.Handle appearance(Plugin requester,Player viewer,int priority,ViewerAppearance appearance) {
            requireAlive();
            modules.require(Key.LOOKS);
            if(packet==null || RuntimeThreads.REGIONS) throw new UnsupportedOperationException("Appearances require Paper packet transport");
            if(!requester.isEnabled() || !viewer.isOnline()) throw new IllegalStateException("Inactive plugin or connection");
            return ensureLooks().install(requester,viewer,priority,Objects.requireNonNull(appearance));
        }
        public ViewerAppearance.State appearance(Player viewer) {
            requireAlive();
            return looks==null?new ViewerAppearance.State(model.id(),timing.name(),progress(),representation(viewer),Set.of(),Map.of()):
                looks.state(viewer);
        }
        public BonePose bonePose(Player viewer,String node) {
            requireAlive();
            modules.require(Key.POINTS);
            var view=visual(viewer);
            if(view==this) return bonePose(node);
            if(view.bonePose==null) throw new UnsupportedOperationException("No runtime skeleton on "+view.model.id());
            if(springActive()) bonePose.springs.demand();
            looks.prepareTransform(viewer);
            view.sampleCurrent();
            return view.bonePose.pose(node,at,view.offset,view.parent,view.scale);
        }
        void reserveRepresentation(Representation kind) {
            if(views==null) {
                var next=new NativeViews(this,packs,items);
                next.reserve(kind);
                views=next;
                customViews.add(this);
                refreshGate();
            } else views.reserve(kind);
        }
        void trimRepresentation(Representation kind) {
            if(views==null) return;
            views.trim(kind);
            if(views.size()==0) { customViews.remove(this); views=null; refreshGate(); }
        }
        void layerRepresentation(Player player,Representation kind) {
            if(views==null) return;
            views.layer(player,kind);
            if(views.size()==0) { customViews.remove(this); views=null; refreshGate(); }
        }
        void recheck(Player viewer) {
            if(packet!=null) packet.recheck(viewer);
            if(looks!=null) looks.recheck(viewer);
            if(mounts!=null) mounts.recheck(viewer);
        }
        void sampleCurrent() {
            if(bonePose!=null) {
                if(inheritsPose && bonePose!=mirrorOf.bonePose)
                    bonePose.inherit(mirrorOf.bonePose);
                sampleLocal(syncActive?syncClip:animation.animation(),progress());
            }
        }
        private ModelAttachment attach(String slot,String node,ItemStack stack,Group child,
                                       ModelAttachment.Ownership ownership,ModelAttachment.Placement placement) {
            requireAlive();
            modules.require(Key.MOUNTS);
            if(packet==null || RuntimeThreads.REGIONS) throw new UnsupportedOperationException("Attachments require Paper packet transport");
            if(bonePose==null) throw new UnsupportedOperationException("Recompile with runtime_bones or runtime_locators");
            if(mounts!=null) return mounts.install(slot,node,stack,child,ownership,placement);
            mounts=new NativeMounts(this);
            ModelAttachment result;
            try { result=mounts.install(slot,node,stack,child,ownership,placement); }
            catch(RuntimeException | Error ex) { mounts=null; throw ex; }
            parents.add(this);
            refreshOverrides();
            return result;
        }
        public ModelAttachment attachItem(String slot,String node,ItemStack item,ModelAttachment.Placement placement) {
            return attach(slot,node,Objects.requireNonNull(item),null,ModelAttachment.Ownership.TRANSFER,placement);
        }
        public ModelAttachment attachModel(String slot,String node,NativeDisplay child,
                                            ModelAttachment.Ownership ownership,ModelAttachment.Placement placement) {
            if(!(child instanceof Group group)) throw new IllegalArgumentException("Expected a Native display from this service");
            return attach(slot,node,null,group,ownership,placement);
        }
        public Map<String,ModelAttachment> attachments() {
            requireAlive();
            return mounts==null?Map.of():Map.copyOf(mounts.slots);
        }
        void emptyMounts() {
            parents.remove(this);
            mounts=null;
            if(groups.contains(this)) refreshOverrides();
        }
        void attachmentFailure(RuntimeException failure) {
            plugin.getLogger().warning("Cannot position attachments of "+model.id()+": "+failure);
            if(mounts!=null) mounts.close();
        }
        void mountTransform(Vector3f translation,Quaternionf rotation,float size) {
            if(scale==size && offset.equals(translation) && parent.equals(rotation)) return;
            offset.set(translation);
            parent.set(rotation);
            scale=size;
            Arrays.fill(last,Float.NaN);
            if(mirrorOf==null && !unobserved()) {
                packet.sample(farTicks());
                draw(syncActive?syncClip:animation.animation(),progress(),interpolate?cadence():0,true);
            }
        }
        private boolean springActive() { return bonePose!=null && bonePose.springs!=null && bonePose.springs.enabled(); }
        private NativeSprings ensureSprings() {
            if(bonePose.springs==null) {
                bonePose.springs=new NativeSprings(this);
                springGroups.add(this);
            }
            return bonePose.springs;
        }
        void removeSprings() { springGroups.remove(this); bonePose.springs=null; }
        public BoneSpring spring(String node,BoneSpring.Settings settings) {
            requireAlive();
            modules.require(Key.SPRINGS);
            if(bonePose==null) return NativeDisplay.super.spring(node,settings);
            int index=bonePose.writable(node);
            Objects.requireNonNull(settings);
            var result=ensureSprings().put(index,settings);
            refreshOverrides();
            return result;
        }
        public Map<String,BoneSpring> springs() {
            requireAlive();
            return bonePose==null || bonePose.springs==null?Map.of():bonePose.springs.handles();
        }
        void refreshOverrides() {
            if(views!=null) {
                if(controlled()) views.forceParts(); else views.restorePreferences();
            }
            if(!unobserved()) for(var part:entities) bounds(part);
            reset();
        }
        public void setBoneOverrides(Map<String,BoneOverride> changes) {
            requireAlive();
            if(bonePose==null) throw new UnsupportedOperationException("Model has no runtime bone controls");
            Objects.requireNonNull(changes);
            if(!bonePose.update(changes)) return;
            refreshOverrides();
        }
        public void clearBoneOverride(String node) {
            requireAlive();
            if(bonePose==null) throw new UnsupportedOperationException("Model has no runtime bone controls");
            if(!bonePose.clear(node)) return;
            refreshOverrides();
        }
        public void clearBoneOverrides() {
            requireAlive();
            if(bonePose==null) throw new UnsupportedOperationException("Model has no runtime bone controls");
            if(!bonePose.clearAll()) return;
            refreshOverrides();
        }
        public boolean valid() { return isAlive(); }
        @Override public boolean visible(int index) {
            for(var link=mount;link!=null;link=link.parent().mount) if(!link.shown) return false;
            return true;
        }
        void requestPose() { if(springActive()) bonePose.springs.demand(); }
        public void prepare(org.joml.Matrix4d root) {
            requireAlive();
            requestPose();
            sampleLocal(syncActive?syncClip:animation.animation(),progress());
            if(mount==null) NativeBonePose.root(root,at,offset,parent,scale);
            else mount.queryRoot(root);
        }
        public BonePoint point(String node) {
            requireAlive();
            modules.require(Key.POINTS);
            if(bonePose==null) return NativeDisplay.super.point(node);
            var issued=pointGeneration;
            return bonePose.point(node,new NativeBonePose.Access() {
                public boolean valid() { return issued==pointGeneration && Group.this.valid(); }
                public boolean visible(int index) { return Group.this.visible(index); }
                public void prepare(org.joml.Matrix4d root) {
                    if(issued!=pointGeneration) throw new IllegalStateException("Bone point retired");
                    Group.this.prepare(root);
                }
            });
        }
        public BonePose bonePose(String node) {
            requireAlive();
            modules.require(Key.POINTS);
            if(bonePose==null) throw new UnsupportedOperationException("Model has no runtime bone controls");
            return bonePose.pose(node,this);
        }
        public boolean isAlive() {
            ExternalDisplays.requireMain();
            if(!groups.contains(this)) return false;
            if(packet!=null) return !packet.closed;
            for(int i=0;i<entities.size();i++) if(!entities.get(i).isValid()) return false;
            return true;
        }
        public void playAnimation(String name) {
            requireAlive();
            if(syncActive) throw new IllegalStateException("Synchronized display must be unbound before playAnimation");
            legacyOnly();
            var action=packs.action(model,name);
            var target=action.model();
            if(target.id().equals(model.id())) { play(action.choice()); return; }
            var next=packs.rig(target.id());
            if(next==null || next.groups()!=rig.groups() || (next.controls()==null)!=(bonePose==null))
                throw new IllegalStateException("Incompatible Native animation page "+target.id());
            for(int i=0;i<rig.groups();i++) if(!rig.cubes(i).equals(next.cubes(i)))
                throw new IllegalStateException("Native group changed on "+target.id());
            if(bonePose!=null) bonePose.checkPage(next.controls());
            if(forcedLevel>=0) packs.checkLevel(target.id(),packet,forcedLevel);
            var stacks=packs.items(target.id(),0).items();
            var oldModel=model;
            var oldRig=rig;
            var oldAnimation=animation;
            var oldTiming=timing;
            var oldResume=resume;
            long oldStart=start;
            if(views!=null) views.changePage(target);
            try {
                bind(target,next,stacks);
                play(action.choice());
            } catch(RuntimeException | LinkageError failure) {
                try {
                    if(views!=null) views.changePage(oldModel);
                    bind(oldModel,oldRig,packs.items(oldModel.id(),0).items());
                    timing=oldTiming;
                    animation=oldAnimation;
                    resume=oldResume;
                    start=oldStart;
                    reset();
                } catch(RuntimeException | LinkageError rollback) {
                    failure.addSuppressed(rollback);
                    retire(null,Reason.FAILURE);
                }
                throw failure;
            }
        }
        private void bind(Catalog.Model page,NativeRig target,ItemStack[] stacks) {
            model=page;
            rig=target;
            if(packet!=null) packet.cost=new SceneCosts.Key(owner,page.id(),"native","world");
            lod=packs.lod(page.id());
            if(bonePose!=null) bonePose.bind(target.controls());
            if(packet!=null) packet.items(packs.selector(page.id(),()->forcedLevel));
            for(int i=0;i<entities.size();i++) {
                var part=entities.get(i);
                part.setItemStack(stacks[i]);
                bounds(part);
            }
        }
        public Representation preferredRepresentation(Player viewer) {
            requireAlive();
            return views==null?Representation.PARTS:views.preference(viewer);
        }
        public Geometry geometry(Player viewer) {
            requireAlive();
            var v=visual(viewer);
            return packs.geometry(v.model.id(),v.packet,viewer,v.effectiveLevel(),representation(viewer)!=Representation.PARTS);
        }
        private int effectiveLevel() {
            if(!inheritsGeometry) return forcedLevel;
            int chosen=mirrorOf.forcedLevel;
            // A material variant can ship fewer tiers. Prefer its complete
            // geometry to an invalid item index or an unrequested simplification.
            return chosen<lod.levels().size()?chosen:0;
        }
        public void geometryLevel(int level) {
            requireAlive();
            packs.checkLevel(model.id(),packet,level);
            if(level<0 && forcedLevel>=0) {
                packet.resumeAutomaticLod();
                if(looks!=null) looks.resumeAutomaticLod();
            }
            forcedLevel=level;
        }
        public double progress() { if(mirrorOf!=null) return mirrorOf.progress(); requireAlive(); return syncActive?syncPhase:phase(world.getGameTime()); }
        @Override public DisplayAnimation animation() { requireAlive(); return animation; }
        @Override public boolean finished() { requireAlive(); return syncActive?syncFinished:runtime!=null?runtime.finished():state(world.getGameTime()).finished(); }
        @Override public void sampleBones(lab.modelcore.api.BoneSampler.Frame frame) {
            requireAlive();
            modules.require(Key.POINTS);
            if(springActive()) bonePose.springs.demand();
            double p=progress();
            if(runtime!=null || controlled()) sampleLocal(animation.animation(),p);
            var buffer=RuntimeBones.match(frame,model.id(),packs.boneSource(model.id()));
            if(mount!=null) mount.queryBones(buffer,animation.animation(),runtime==null?p:0);
            else buffer.world(animation.animation(),runtime==null?p:0,at,offset,parent,scale,scale,scale,null,bonePose);
        }
        public void play(DisplayAnimation choice) {
            requireAlive();
            if(syncActive) throw new IllegalStateException("Synchronized display must be unbound before play");
            legacyOnly();
            timing=ApiBridge.animationInfo(model,ApiBridge.animation(model,choice.animation()));
            if(springActive()) bonePose.springs.resetAll();
            animation=choice;
            if(looks!=null) looks.refreshAll();
            resume=null;
            start=world.getGameTime();
            reset();
        }
        public void pause() {
            requireAlive();
            if(syncActive) throw new IllegalStateException("Synchronized display must be controlled by its group");
            if(runtime!=null) { runtime.pause(); return; }
            if(animation.speed()==DisplayAnimation.Speed.PAUSED) return;
            elapsed=world.getGameTime()-start;
            resume=animation;
            animation=DisplayAnimation.paused(animation.animation(),progress());
            reset();
        }
        public void resume() {
            requireAlive();
            if(syncActive) throw new IllegalStateException("Synchronized display must be controlled by its group");
            if(runtime!=null) { runtime.resume(); return; }
            if(resume==null) return;
            animation=resume;
            resume=null;
            start=world.getGameTime()-elapsed;
            reset();
        }
        public void scale(float newScale) {
            requireAlive();
            if(mount!=null) throw new IllegalStateException("Change the attachment placement instead");
            if(scale==newScale) return;
            scale=WorldPreview.scale(newScale);
            Arrays.fill(last,Float.NaN);
            if(!unobserved()) for(var e:entities) bounds(e);
            reset();
        }
        public void onRetire(java.util.function.Consumer<Reason> listener) {
            requireAlive();
            this.listener=Objects.requireNonNull(listener);
        }
        public void interpolate(boolean enabled) {
            requireAlive();
            if(interpolate!=enabled) { interpolate=enabled; reset(); }
        }
        public void transform(org.joml.Vector3fc translation,org.joml.Quaternionfc rotation,float scale,int ticks) {
            requireAlive();
            if(mount!=null) throw new IllegalStateException("Change the attachment placement instead");
            if(ticks<0 || ticks>59 || !translation.isFinite() || !rotation.isFinite() ||
                !(rotation.lengthSquared()>1e-12f) || !Float.isFinite(rotation.lengthSquared()))
                throw new IllegalArgumentException("Invalid Native parent transform");
            WorldPreview.scale(scale);
            var normalized=normalizedParent.set(rotation).normalize();
            if(this.scale==scale && offset.equals(translation) && parent.equals(normalized)) {
                // Snap an in-flight parent transition once. Repeated identical
                // requests must not keep pushing the animation deadline back.
                if(ticks==0 && parentUntil>world.getGameTime()) reset();
                return;
            }
            boolean scaled=this.scale!=scale, wasCustom=customParent();
            this.scale=scale;
            offset.set(translation);
            parent.set(normalized);
            Arrays.fill(last,Float.NaN);
            if(!unobserved() && (scaled || wasCustom!=customParent())) for(var e:entities) bounds(e);
            reset(ticks);
        }
        public boolean move(Location location,int ticks) {
            if(managed || mount!=null) throw new UnsupportedOperationException("A binding owns its display location");
            return follow(location,ticks);
        }
        // The base and its private representations share one movement clock. Only a
        // change of duration needs metadata, including a snap with no position delta.
        void packetInterpolation(int ticks) {
            if(entities.getFirst().getTeleportDuration()==ticks) return;
            for(var e:entities) e.setTeleportDuration(ticks);
            if(looks!=null) looks.interpolation(ticks);
        }
        boolean follow(Location location,int ticks) {
            requireAlive();
            var target=packet==null ? location.clone() : location;
            target.checkFinite();
            if(ticks<0 || ticks>59 || target.getWorld()!=world ||
                !PacketDisplays.loaded(target))
                throw new IllegalArgumentException("Native move needs a loaded chunk in the same world and 0..59 ticks");
            try {
                if(packet!=null) {
                    packet.moveLoaded(target);
                    if(views!=null) views.move(target,ticks);
                    packetInterpolation(ticks);
                    if(!deferred && (at.getPitch()==0)!=(target.getPitch()==0)) for(var e:entities) bounds(e);
                } else for(var e:entities) {
                    if(e.getTeleportDuration()!=ticks) e.setTeleportDuration(ticks);
                    boolean upright=e.getPitch()==0;
                    if(!e.teleport(target.clone()) || !groups.contains(this) || !e.isValid()) {
                        retire(null,Reason.FAILURE);
                        return false;
                    }
                    // Bounds use a yaw-independent radius. Pitch crossing zero
                    // is the only orientation change affecting vanilla culling.
                    if(upright!=(e.getPitch()==0)) bounds(e);
                }
                if(springActive() && at.distanceSquared(target)>64) bonePose.springs.resetAll();
                at.setX(target.getX()); at.setY(target.getY()); at.setZ(target.getZ());
                at.setYaw(target.getYaw()); at.setPitch(target.getPitch());
                if(next!=Long.MAX_VALUE) setNext(this,deadlineAfterMove(next,world.getGameTime()));
                return true;
            } catch(RuntimeException | Error error) { retire(null,Reason.FAILURE); throw error; }
        }
        void migrate(Location target) {
            if(!managed) throw new IllegalArgumentException("Expected managed display");
            migrateAttached(target);
        }
        void migrateAttached(Location target) {
            requireAlive();
            target.checkFinite();
            if(packet==null || !PacketDisplays.loaded(target))
                throw new IllegalArgumentException("Migration requires packet transport and a loaded destination");
            long age=world.getGameTime()-start;
            setNext(this,Long.MAX_VALUE);
            var queue=schedules.get(world);
            if(queue!=null && queue.isEmpty()) schedules.remove(world);
            if(syncActive && target.getWorld()!=world && quota!=null) quota.animationSync.displayRemoved(this);
            packet.moveLoaded(target);
            if(views!=null) views.move(target,0);
            world=target.getWorld();
            at.setWorld(world);
            at.setX(target.getX()); at.setY(target.getY()); at.setZ(target.getZ());
            at.setYaw(target.getYaw()); at.setPitch(target.getPitch());
            start=world.getGameTime()-age;
            rebaseClock();
            if(springActive()) bonePose.springs.resetAll();
            reset();
        }
        void route(Player viewer,boolean show) {
            if(!managed) throw new IllegalStateException("Unmanaged display");
            if(packet!=null) {
                packet.visible(viewer,show);
                if(!show) recheck(viewer);
            } else for(var part:entities) packs.managedVisibility(part,viewer,show);
            if(show && band==Band.ASLEEP) setNext(this,world.getGameTime());
        }
        boolean delivered(Player viewer) {
            if(!isAlive()) return false;
            if(packet!=null) return packet.delivered(viewer);
            for(var part:entities) if(!viewer.canSee(part.real) || !part.real.isTrackedBy(viewer)) return false;
            return true;
        }
        public void visible(Player viewer,boolean show) {
            requireAlive();
            if(managed) {
                if(managedVisibility==null) throw new IllegalStateException("Binding retired");
                managedVisibility.accept(viewer,show);
                return;
            }
            if(packet!=null) {
                if(!show) {
                    if(hidden==null) hidden=new HashSet<>();
                    hidden.add(viewer.getUniqueId());
                } else if(hidden!=null) hidden.remove(viewer.getUniqueId());
                packet.visible(viewer,show);
                if(views!=null) views.route(viewer);
                if(!show) recheck(viewer);
            }
            else for(var e:entities) packs.visible(e,viewer,show);
            if(show && band==Band.ASLEEP) setNext(this,world.getGameTime());
        }
        boolean allowed(Player viewer) { return hidden==null || !hidden.contains(viewer.getUniqueId()); }
        void reserveView() {
            if(count>=total) throw new IllegalStateException("Native display budget exhausted");
            quota.checkCapacity(owner,1);
            extraParts++;
            count++;
            charges.merge(owner,1,Integer::sum);
        }
        void releaseView() {
            extraParts--;
            count--;
            charges.compute(owner,(k,n)->n==1?null:n-1);
        }
        double frameStep(int clip) {
            var frames=packs.frames(model.id());
            if(frames==null || packet==null || managed || frames.frameCount(clip)==0) return 0;
            return 1.0/frames.frameCount(clip);
        }
        public boolean supports(Representation kind) {
            requireAlive();
            if(managed) return kind==Representation.PARTS;
            return switch(kind) {
                case PARTS -> true;
                case FRAMES -> packet!=null && (syncActive?frameStep(syncClip)>0:
                    NativeViews.eligible(packs.frames(model.id()),animation,looping()));
                case RAY -> packet!=null && packs.rayVariant(model.id())!=null;
            };
        }
        public void representation(Player viewer,Representation kind) {
            requireAlive();
            if(!supports(kind)) throw new IllegalArgumentException("Unavailable representation "+kind+" for "+model.id());
            if(!viewer.isOnline()) throw new IllegalArgumentException("Viewer is offline");
            if(kind==Representation.PARTS) { forget(viewer); return; }
            reserveRepresentation(kind);
            views.choose(viewer,kind);
        }
        void forget(Player viewer) {
            if(views==null) return;
            views.forget(viewer);
            if(views.size()==0) {
                customViews.remove(this);
                views=null;
                refreshGate();
            }
        }
        public Representation representation(Player viewer) {
            requireAlive();
            return views==null?Representation.PARTS:views.effective(viewer);
        }
        public List<UUID> entityIds(Player viewer) {
            var kind=representation(viewer);
            var projection=visual(viewer);
            if(projection!=this) return projection.entityIds();
            return kind==Representation.PARTS?entityIds():List.of(views.id(kind));
        }
        public void remove() { ExternalDisplays.requireMain(); retire(null,Reason.REMOVED); }
        void retire(UUID removed,Reason reason) {
            var save=managedSaving;
            managedSaving=null;
            if(save!=null && reason!=Reason.REMOVED && reason!=Reason.HOST_DIED && reason!=Reason.HOST_REMOVED) try {
                save.run();
            } catch(RuntimeException | LinkageError ex) { plugin.getLogger().warning("Binding save: "+ex); }
            if(!groups.contains(this)) return;
            if(quota!=null) quota.animationSync.displayRemoved(this);
            if(!groups.remove(this)) return;
            if(quota!=null && quota.parts!=null) quota.parts.retired(this);
            if(looks!=null) looks.shutdown();
            if(mount!=null) mount.close();
            if(mounts!=null) mounts.close();
            if(runtime!=null) dynamic.remove(this);
            if(bonePose!=null && bonePose.springs!=null) removeSprings();
            // Controls and packet flushes may populate caches outside tick().
            // After the last retirement there may be no next active tick.
            if(groups.isEmpty()) {
                frame.clear();
                distantFrame.clear();
            }
            setNext(this,Long.MAX_VALUE);
            var queue=schedules.get(world);
            if(queue!=null && queue.isEmpty()) schedules.remove(world);
            if(views!=null) {
                customViews.remove(this);
                views.close();
                views=null;
            }
            count-=rig.groups();
            charges.compute(owner,(k,n)->n==rig.groups()?null:n-rig.groups());
            if(packet!=null) packet.close();
            else for(var e:entities) {
                byEntity.remove(e.getUniqueId());
                packs.forget(e.getUniqueId());
            }
            if(packet==null) for(var e:entities) try {
                if(!e.getUniqueId().equals(removed) && e.isValid()) e.remove();
            } catch(RuntimeException ex) { plugin.getLogger().warning("Cannot remove Native part: "+ex); }
            var cleanup=managedRetired;
            managedRetired=null;
            managedVisibility=null;
            if(cleanup!=null) try { cleanup.accept(reason); }
            catch(RuntimeException | LinkageError ex) { plugin.getLogger().warning("Binding retirement callback: "+ex); }
            if(runtime!=null) runtime.close();
            var callback=listener;
            listener=null;
            if(callback!=null) try { callback.accept(reason); }
            catch(RuntimeException | LinkageError ex) { plugin.getLogger().warning("Native retirement callback: "+ex); }
        }
    }
}

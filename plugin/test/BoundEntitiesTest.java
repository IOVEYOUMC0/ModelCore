package lab.modelcore;

import java.lang.reflect.Field;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import lab.modelcore.api.*;
import lab.modelcore.composer.Json;
import lab.modelcore.pack.PackBuilder;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import static lab.modelcore.PacketDisplaysTest.*;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real compiler and Native ticker. Simulated tracker deliberately drops hosts hidden by our lease. */
@Isolated
final class BoundEntitiesTest {
    private static ArtifactStore.Build build;
    @BeforeAll static void compile(@TempDir Path root) throws Exception {
        var pack=Files.createDirectory(root.resolve("pack"));
        for(var name:List.of("pilot.geo.json","pilot.animation.json","pilot.png"))
            Files.copy(Path.of("examples/runtime/pack",name),pack.resolve(name));
        for(var name:List.of("actor.geo.json","actor.animation.json","actor.png"))
            Files.copy(Path.of("examples/actor/pack",name),pack.resolve(name));
        var actor=list(Json.parse(Files.readString(Path.of("examples/actor/pack/gallery.json")))).getFirst();
        var runtime=map("enabled",true,"variables",map("remember",map("persistent",true),"transient",map()),
            "layers",List.of(map("id","state","initial","idle","states",
                map("idle",map("clip","idle"),"dying",map("clip","walk","terminal",true)),
                "transitions",List.of(map("from","idle","to","dying","trigger","death")))),
            "markers",map("idle",List.of(map("time",.4,"id","hit"))));
        var model=map("file","pack/pilot.geo.json","id","pet","name","Pet","backend","native",
            "native_motion",true,"animation_import","selected","animation","idle","runtime_animation",runtime);
        Files.writeString(pack.resolve("gallery.json"),json(List.of(model,actor)));
        var out=root.resolve("out");
        PackBuilder.build(root,out,new PackBuilder.Options(1,900,java.time.Duration.ofMinutes(1),256L<<20,
            root.resolve("cache"),PackBuilder.Profile.MIXED),null);
        build=ArtifactStore.validate(out);
    }
    private static final class Resource extends ItemStack {}
    private final List<Player> online=new ArrayList<>();
    private final Set<Player> hidden=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Player> denied=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<ItemDisplay,Set<Player>> real=new IdentityHashMap<>();
    private final List<String> actions=new ArrayList<>();
    private final List<Runnable> queue=new ArrayList<>();
    private boolean schedulerRejected;
    private final org.bukkit.scheduler.BukkitScheduler scheduler=proxy(org.bukkit.scheduler.BukkitScheduler.class,
        (p,m,args)->{
            if(!m.getName().equals("runTask")) throw new AssertionError(m);
            if(schedulerRejected) throw new IllegalStateException("scheduler rejected");
            queue.add((Runnable)args[1]);
            return null;
        });
    private final YamlConfiguration config=new YamlConfiguration();
    private final PacketDisplaysTest.Wire wire=new PacketDisplaysTest().new Wire();
    private final UUID hostId=UUID.randomUUID();
    private long now;
    private boolean valid=true,loaded=true,invisible,dead,refuseShow,cancelSpawn,disableOwner;
    private double distance=3;
    private Double secondViewerDistance;
    private byte[] data;
    private World world=world(1);
    private Location at=new Location(world,0,0,0);
    private Player a=viewer(1),b=viewer(2);
    private final Map<String,Plugin> owners=new HashMap<>();
    private final PluginManager manager=proxy(PluginManager.class,(p,m,args)->switch(m.getName()) {
        case "getPlugin" -> owners.get(args[0]);
        default -> throw new AssertionError(m);
    });
    private Plugin plugin(String name) {
        return proxy(Plugin.class,(p,m,args)->switch(m.getName()) {
            case "getServer" -> Bukkit.getServer();
            case "getLogger" -> java.util.logging.Logger.getLogger(name);
            case "getName","namespace" -> name;
            case "isEnabled" -> !disableOwner || !name.equals("owner");
            case "getConfig" -> config;
            default -> throw new AssertionError(m);
        });
    }
    private final Plugin plugin=plugin("modelcore"),other=plugin("other");
    private Plugin owner=plugin("owner");
    private final PersistentDataContainer pdc=proxy(PersistentDataContainer.class,(p,m,args)->{
        assertEquals(BindingDeclaration.KEY,args[0]);
        return switch(m.getName()) {
            case "has" -> data!=null;
            case "get" -> data.clone();
            case "set" -> { data=((byte[])args[2]).clone(); yield null; }
            case "remove" -> { data=null; yield null; }
            default -> throw new AssertionError(m);
        };
    });
    private final LivingEntity host=host();
    private LivingEntity host() {
        return proxy(LivingEntity.class,(p,m,args)->switch(m.getName()) {
            case "isValid" -> valid;
            case "isDead" -> dead;
            case "getUniqueId" -> hostId;
            case "getLocation" -> {
                var dest=args==null?at.clone():(Location)args[0];
                dest.setWorld(world); dest.setX(at.getX()); dest.setY(at.getY()); dest.setZ(at.getZ());
                dest.setPitch(at.getPitch()); dest.setYaw(at.getYaw());
                yield dest;
            }
            case "getWorld" -> world;
            case "isInvisible" -> invisible;
            case "isVisibleByDefault","isOnGround" -> true;
            case "isSneaking","isSwimming","isInsideVehicle" -> false;
            case "getBodyYaw" -> 5f;
            case "getHealth" -> 12d;
            case "getMaxHealth" -> 20d;
            case "getPersistentDataContainer" -> pdc;
            case "getTrackedBy" -> new LinkedHashSet<>(online.stream().filter(x->!hidden.contains(x)).toList());
            case "isTrackedBy" -> online.contains(args[0]) && !hidden.contains(args[0]);
            case "equals" -> p==args[0];
            case "hashCode" -> hostId.hashCode();
            default -> throw new AssertionError(m);
        });
    }
    private Player viewer(int id) {
        return proxy(Player.class,(p,m,args)->switch(m.getName()) {
            case "getUniqueId" -> new UUID(0,id);
            case "sendResourcePacks","removeResourcePacks" -> null;
            case "isOnline","isValid","isChunkSent" -> true;
            case "getWorld" -> world;
            case "getLocation" -> {
                var dest=args==null?new Location(world,0,0,0):(Location)args[0];
                dest.setWorld(world);
                dest.setX(id==2 && secondViewerDistance!=null?secondViewerDistance:distance);
                yield dest;
            }
            case "showEntity","hideEntity" -> {
                assertSame(plugin,args[0]);
                boolean show=m.getName().startsWith("show");
                if(args[1]==host) {
                    actions.add((show?"show":"hide")+id);
                    if(show && refuseShow) throw new IllegalStateException("simulated rejection");
                    if(show) hidden.remove(p); else hidden.add((Player)p);
                } else {
                    var seen=real.get(args[1]);
                    if(show) seen.add((Player)p); else seen.remove(p);
                }
                yield null;
            }
            case "canSee" -> args[0]==host?!hidden.contains(p) && !denied.contains(p):real.get(args[0]).contains(p);
            case "equals" -> p==args[0];
            case "hashCode" -> id;
            default -> throw new AssertionError(m);
        });
    }
    private ItemDisplay spawn() {
        var uuid=UUID.randomUUID();
        var part=proxy(ItemDisplay.class,(p,m,args)->switch(m.getName()) {
            case "getUniqueId" -> uuid;
            case "getWorld" -> world;
            case "isValid" -> real.containsKey(p);
            case "getTrackedBy" -> real.get(p);
            case "isTrackedBy" -> real.get(p).contains(args[0]);
            case "getPitch" -> 0f;
            case "getViewRange" -> 1f;
            case "getInterpolationDuration","getInterpolationDelay","getTeleportDuration" -> 0;
            case "teleport" -> true;
            case "remove" -> { real.remove(p); yield null; }
            default -> { if(!m.getName().startsWith("set")) throw new AssertionError(m); yield null; }
        });
        real.put(part,new LinkedHashSet<>());
        if(cancelSpawn) valid=false;
        return part;
    }
    @SuppressWarnings("unchecked")
    private World world(int index) {
        return proxy(World.class,(p,m,args)->switch(m.getName()) {
            case "getGameTime" -> now+index*1000;
            case "getUID" -> new UUID(index,1);
            case "getName" -> "test"+index;
            case "isChunkLoaded" -> loaded;
            case "getPlayersSeeingChunk" -> online;
            case "spawn" -> {
                var part=spawn();
                ((java.util.function.Consumer<ItemDisplay>)args[2]).accept(part);
                yield part;
            }
            case "equals" -> p==args[0];
            case "hashCode" -> index;
            default -> throw new AssertionError(m);
        });
    }
    private Field server;
    private PackPublisher packs;
    private ExternalDisplays displays;
    private ModelCoreServiceImpl api;
    private WorldPreview previews;
    @BeforeEach void install() throws Exception {
        var field=Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        assertNull(field.get(null));
        field.set(null,proxy(Server.class,(p,m,args)->switch(m.getName()) {
            case "isPrimaryThread" -> true;
            case "getMinecraftVersion" -> "26.3";
            case "getOnlinePlayers" -> online;
            case "getPluginManager" -> manager;
            case "getScheduler" -> scheduler;
            default -> throw new AssertionError(m);
        }));
        server=field;
        owners.put("owner",owner); owners.put("other",other);
        online.addAll(List.of(a,b));
        setup(true,128);
    }
    private void setup(boolean packet,int quota) {
        packs=new PackPublisher(plugin,packet?wire:null,ref->new Resource());
        packs.metadata(build);
        displays=new ExternalDisplays(plugin,quota,packs);
        api=new ModelCoreServiceImpl(build,null,displays,packs);
        previews=new WorldPreview(plugin,packs,displays.nativeDisplays);
        displays.migrate(build.catalog(),build.rigs().keySet());
    }
    @AfterEach void uninstall() throws Exception {
        try { if(displays!=null) displays.clearAll(); }
        finally { if(server!=null) server.set(null,null); }
    }
    private void tick() { ++now; ModelCoreRuntime.tick(displays,previews,packs.virtual); }
    private void confirm() {
        packs.deploy(PackPublisher.prepare(build.pack(),null,null,false));
        assertTrue(packs.confirm(a,build.pack().hash()));
    }
    private BindingOptions options() {
        return new BindingOptions("test",BindingOptions.Mode.REPLACE,EntityAttachment.FEET,1,true,true,
            (viewer,entity)->!denied.contains(viewer),2);
    }
    @Test void onlyConfirmedDeliveredConnectionsAcquireAVisibilityLease() {
        var binding=api.bindEntity(owner,host,"pet",options());
        tick();
        assertTrue(actions.isEmpty());
        assertTrue(wire.read(a).isEmpty());
        confirm();
        denied.add(a);
        tick();
        assertTrue(wire.read(a).isEmpty());
        denied.clear();
        wire.reject=a;
        tick();
        assertTrue(actions.isEmpty());
        wire.reject=null;
        tick(); tick(); tick();
        assertEquals(List.of("hide1"),actions);
        assertTrue(wire.read(a).stream().anyMatch(Add.class::isInstance));
        assertTrue(wire.read(b).isEmpty());
        denied.add(a);
        tick();
        assertEquals(List.of("hide1","show1"),actions);
        assertTrue(wire.read(a).stream().anyMatch(Remove.class::isInstance));
        denied.clear();
        tick();
        assertTrue(hidden.contains(a));
        binding.display().visible(a,false);
        assertFalse(hidden.contains(a));
        tick();
        assertFalse(hidden.contains(a));
        binding.display().visible(a,true);
        tick();
        assertTrue(hidden.contains(a));
        invisible=true;
        tick();
        assertTrue(hidden.isEmpty());
        invisible=false;
        tick();
        distance=200;
        tick();
        assertTrue(hidden.isEmpty());
        distance=3; tick();
        packs.deploy(PackPublisher.prepare(new PackPublisher.Published("replacement"),null,null,false));
        assertTrue(hidden.isEmpty());
        tick();
        assertTrue(hidden.isEmpty());
        assertTrue(binding.active());
    }
    @Test void diagnosisSeparatesStalePackPolicyDenialAndRangeOnTheSameBinding() throws Exception {
        var previous=PackPublisher.prepare(new PackPublisher.Published("0".repeat(40)),
            "https://example.invalid/old.zip",null,false);
        var current=PackPublisher.prepare(build.pack(),"https://example.invalid/current.zip",null,false);
        packs.deploy(previous);
        packLoaded(b,previous);
        assertEquals(PackState.LOADED,packs.state(b));
        packs.deploy(current);
        packLoaded(a,current);
        packLoaded(b,previous); // This late receipt must never establish readiness for the current version.

        var policyDenied=new HashSet<Player>();
        var policyCalls=new AtomicInteger();
        var binding=api.bindEntity(owner,host,"pet",options().withPolicy((viewer,entity)->{
            policyCalls.incrementAndGet();
            return !policyDenied.contains(viewer);
        }));
        var group=binding.display();
        String instance=group.entityIds().getFirst().toString();
        var runtime=diagnosisRuntime();
        tick();
        assertEquals(Set.of(a),hidden);
        assertTrue(wire.read(a).stream().anyMatch(Add.class::isInstance));
        assertTrue(wire.read(b).isEmpty());

        var visible=diagnoseBound(runtime,group,a,instance,policyCalls,NativeDisplay.Representation.PARTS);
        assertEquals(RuntimeDiagnosis.Fact.YES,visible.instance().delivered());
        assertEquals(RuntimeDiagnosis.Fact.YES,visible.view().available());
        assertEquals(RuntimeDiagnosis.Isolation.PACKET,visible.instance().isolation());
        assertEquals(RuntimeDiagnosis.Blocker.NONE,visible.blocker());
        var stale=diagnoseBound(runtime,group,b,instance,policyCalls,null);
        assertEquals(PackState.SENT,stale.pack().state());
        assertEquals(RuntimeDiagnosis.Blocker.PACK_IN_PROGRESS,stale.blocker());
        assertEquals(RuntimeDiagnosis.Fact.YES,stale.instance().chunkSent());
        assertEquals(RuntimeDiagnosis.Fact.NO,stale.instance().delivered());

        packLoaded(b,current);
        tick();
        assertEquals(Set.of(a,b),hidden);
        assertTrue(wire.read(b).stream().anyMatch(Add.class::isInstance));
        policyDenied.add(b);
        tick();
        assertEquals(Set.of(a),hidden);
        assertTrue(wire.read(b).stream().anyMatch(Remove.class::isInstance));
        var denied=diagnoseBound(runtime,group,b,instance,policyCalls,NativeDisplay.Representation.RAY);
        assertEquals(RuntimeDiagnosis.Fact.YES,denied.instance().tracking());
        assertEquals(RuntimeDiagnosis.Fact.NO,denied.instance().permission());
        assertEquals(RuntimeDiagnosis.Fact.NO,denied.instance().delivered());
        assertEquals(RuntimeDiagnosis.Blocker.AUDIENCE_DENIED,denied.blocker());

        policyDenied.clear();
        tick();
        assertEquals(Set.of(a,b),hidden);
        assertTrue(wire.read(b).stream().anyMatch(Add.class::isInstance));
        var unsupported=diagnoseBound(runtime,group,b,instance,policyCalls,NativeDisplay.Representation.RAY);
        assertEquals(RuntimeDiagnosis.Fact.NO,unsupported.view().available());
        assertEquals(RuntimeDiagnosis.Blocker.UNSUPPORTED_DISPLAY,unsupported.blocker());
        assertEquals(Set.of(NativeDisplay.Representation.PARTS),unsupported.instance().available());
        assertEquals(NativeDisplay.Representation.PARTS,unsupported.instance().representation());
        assertEquals(RuntimeDiagnosis.Fact.YES,unsupported.instance().delivered());
        secondViewerDistance=200d;
        tick();
        assertEquals(Set.of(a),hidden);
        assertTrue(wire.read(b).stream().anyMatch(Remove.class::isInstance));
        var distant=diagnoseBound(runtime,group,b,instance,policyCalls,null);
        assertEquals(RuntimeDiagnosis.Fact.YES,distant.instance().sameWorld());
        assertEquals(RuntimeDiagnosis.Fact.YES,distant.instance().chunkLoaded());
        assertEquals(RuntimeDiagnosis.Fact.YES,distant.instance().chunkSent());
        assertEquals(RuntimeDiagnosis.Fact.NO,distant.instance().tracking());
        assertEquals(RuntimeDiagnosis.Fact.NO,distant.instance().delivered());
        assertEquals(RuntimeDiagnosis.Blocker.OUT_OF_RANGE,distant.blocker());
        assertEquals(RuntimeDiagnosis.Fact.YES,diagnoseBound(runtime,group,a,instance,policyCalls,null).instance().delivered());
        assertSame(group,binding.display());

        var enabled=EnumSet.copyOf(runtime.modules().enabled());
        enabled.remove(RuntimeModules.Key.WORLD);
        displays.modules(new RuntimeModules(enabled));
        assertFalse(binding.active());
        assertTrue(hidden.isEmpty());
        var disabled=runtime.diagnose(b,"pet",instance,null,null);
        assertEquals(RuntimeDiagnosis.Blocker.WORLD_DISABLED,disabled.blocker());
        assertNull(disabled.instance());
    }
    private ModelCoreRuntime diagnosisRuntime() throws ReflectiveOperationException {
        // Route the real administrator diagnostic through the fixture's existing packet emitter and catalog.
        config.set("display-transport","bukkit");
        var runtime=new ModelCoreRuntime(plugin);
        for(var entry:Map.of("api",api,"external",displays,"packs",packs).entrySet()) {
            var field=ModelCoreRuntime.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(runtime,entry.getValue());
        }
        return runtime;
    }
    private void packLoaded(Player player,PackPublisher.Delivery request) {
        packs.status(new PlayerResourcePackStatusEvent(player,request.id(),
            PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED));
    }
    private RuntimeDiagnosis diagnoseBound(ModelCoreRuntime runtime,NativeDisplay group,Player viewer,String instance,
                                           AtomicInteger policyCalls,NativeDisplay.Representation requested) {
        var controller=group.controller();
        var animation=controller.snapshot();
        var visibility=List.copyOf(actions);
        var leases=Set.copyOf(hidden);
        var scheduled=List.copyOf(queue);
        var outgoing=new HashMap<Player,List<Object>>();
        wire.delivered.forEach((player,packets)->outgoing.put(player,List.copyOf(packets)));
        int checks=policyCalls.get(),ids=wire.next,encoded=wire.metadataCalls,removals=wire.removalAttempts;
        var report=runtime.diagnose(viewer,group.modelId(),instance,null,requested);
        assertNotNull(report.instance());
        assertEquals(checks,policyCalls.get(),"diagnosis must not re-evaluate external audience policies");
        assertEquals(animation,controller.snapshot());
        assertEquals(visibility,actions);
        assertEquals(leases,hidden);
        assertEquals(scheduled,queue);
        assertEquals(outgoing,wire.delivered);
        assertEquals(ids,wire.next);
        assertEquals(encoded,wire.metadataCalls);
        assertEquals(removals,wire.removalAttempts);
        return report;
    }
    @Test void disabledOwnerRestoresOnFreshClaimAndCannotAffectReplacement() {
        confirm();
        var entry=api.bindEntity(owner,host,"pet",options());
        tick();
        var old=entry.display();
        old.controller().variables(Map.of("remember",23d,"transient",7d));
        assertThrows(IllegalStateException.class,()->api.bindEntity(owner,host,"pet",options()));
        assertFalse(api.clearBinding(other,host));
        assertTrue(api.binding(other,host).isEmpty());
        assertTrue(api.binding(owner,host()).isEmpty());
        assertThrows(IllegalArgumentException.class,()->entry.replace("missing"));
        assertSame(old,entry.display());
        assertTrue(hidden.contains(a));
        disableOwner=true;
        tick();
        assertTrue(hidden.isEmpty());
        var saved=BindingDeclaration.parse(data);
        assertEquals(Map.of("remember",23d),saved.variables());
        var previous=owner;
        disableOwner=false;
        owner=plugin("owner");
        owners.put("owner",owner);
        assertTrue(api.restoreBinding(other,host,options().policy()).isEmpty());
        assertThrows(IllegalArgumentException.class,()->api.restoreBinding(owner,host));
        var fresh=api.restoreBinding(owner,host,options().policy()).orElseThrow();
        assertThrows(IllegalStateException.class,()->api.binding(previous,host));
        assertEquals(0,api.clear(previous));
        assertFalse(old.isAlive());
        entry.close();
        var restored=fresh.display().controller().snapshot();
        assertEquals(23,restored.variables().get("remember"));
        assertEquals(0,restored.variables().get("transient"));
        assertEquals(0,restored.seconds());
        assertTrue(api.clearBinding(owner,host));
        assertFalse(api.clearBinding(owner,host));
        assertNull(data);
    }
    @Test void replacementAndReentrantRetirementUseIndependentOwnership() {
        confirm();
        var entry=api.bindEntity(owner,host,"pet",options());
        tick();
        var old=entry.display();
        entry.replace("actor");
        assertFalse(old.isAlive());
        assertEquals("actor.native",entry.display().modelId());
        assertEquals("actor.native",BindingDeclaration.parse(data).model());
        var controller=entry.display().controller();
        controller.variables(Map.of("offset",15d));
        controller.trigger("attack");
        at.setX(.1);
        tick();
        assertEquals("walk",controller.snapshot().states().get("locomotion"));
        assertEquals("strike",controller.snapshot().states().get("action"));
        assertEquals(15,controller.snapshot().variables().get("offset"));
        assertTrue(hidden.contains(a));
        entry.display().onRetire(reason->api.bindEntity(other,host,"pet",BindingOptions.follow("other")));
        entry.close();
        entry.close();
        var next=api.binding(other,host).orElseThrow();
        assertEquals("other",next.key());
        assertTrue(hidden.isEmpty());
        assertNull(data);
        next.close();
        assertEquals(0,packs.virtual.size());
        assertEquals(0,displays.nativeDisplays.size());
    }
    @Test void quotaFailureAndShowRetryLeaveNoOrphans() {
        setup(true,build.rigs().get("pet").groups());
        confirm();
        var entry=api.bindEntity(owner,host,"pet",options());
        tick();
        var before=entry.display();
        assertThrows(IllegalStateException.class,()->entry.replace("pet"));
        assertSame(before,entry.display());
        refuseShow=true;
        entry.close();
        assertTrue(hidden.contains(a));
        refuseShow=false;
        tick();
        assertTrue(hidden.isEmpty());
        assertEquals(0,packs.virtual.size());
        assertEquals(0,displays.nativeDisplays.size());
    }
    @Test void staleReceiptsAndReconnectCannotClaimAView() {
        confirm();
        var binding=api.bindEntity(owner,host,"pet",options());
        tick();
        assertTrue(hidden.contains(a));
        var old=a;
        a=viewer(1);
        online.set(0,a);
        assertFalse(packs.loaded(a,build.pack()));
        packs.join(new org.bukkit.event.player.PlayerJoinEvent(a,net.kyori.adventure.text.Component.empty()));
        assertFalse(packs.confirm(old,build.pack().hash()));
        assertTrue(packs.confirm(a,build.pack().hash()));
        packs.quit(new org.bukkit.event.player.PlayerQuitEvent(old,net.kyori.adventure.text.Component.empty(),
            org.bukkit.event.player.PlayerQuitEvent.QuitReason.DISCONNECTED));
        tick();
        assertEquals(Set.of(a),hidden);
        assertTrue(packs.loaded(a,build.pack()));
        binding.close();
        assertTrue(hidden.isEmpty());
    }
    @Test void migrationRebasesTheSameControllerWithoutReplayingPastMarkers() {
        confirm();
        var entry=api.bindEntity(owner,host,"pet",options());
        var group=entry.display();
        var hits=new ArrayList<AnimationController.Event>();
        group.controller().marker("hit",hits::add);
        for(int i=0;i<9;i++) tick();
        assertEquals(1,hits.size());
        double before=group.controller().snapshot().seconds();
        world=world(2); at.setWorld(world);
        tick();
        assertSame(group,entry.display());
        assertEquals(before,group.controller().snapshot().seconds(),1e-7);
        tick();
        assertEquals(before+.05,group.controller().snapshot().seconds(),1e-7);
        assertEquals(1,hits.size());
        loaded=false;
        tick();
        assertFalse(entry.active());
        assertTrue(hidden.isEmpty());
        assertNotNull(data);
        loaded=true;
        assertTrue(api.clearBinding(owner,host));
        assertNull(data);
    }
    @Test void noHostAccessOrOldAttackAfterDeath() {
        confirm();
        var entry=api.bindEntity(owner,host,"pet",options());
        var hits=new ArrayList<AnimationController.Event>();
        entry.display().controller().marker("hit",hits::add);
        for(int i=0;i<7;i++) tick();
        dead=true;
        displays.bindings.death(host);
        valid=false;
        assertFalse(entry.active());
        assertTrue(hidden.isEmpty());
        assertNull(data);
        assertEquals(1,packs.virtual.size());
        tick(); tick(); tick();
        assertEquals(0,packs.virtual.size());
        assertTrue(hits.isEmpty());
    }
    @Test void bukkitRequiresAllPartsAndRollsBackLostHostDuringSpawn() {
        setup(false,128);
        confirm();
        assertThrows(UnsupportedOperationException.class,()->api.bindEntity(owner,host,"pet",options()));
        var choice=new BindingOptions("real",BindingOptions.Mode.REPLACE,EntityAttachment.FEET,1,false,false)
            .withPolicy(options().policy());
        cancelSpawn=true;
        assertThrows(IllegalArgumentException.class,()->api.bindEntity(owner,host,"pet",choice));
        assertTrue(real.isEmpty());
        cancelSpawn=false;
        valid=true;
        var entry=api.bindEntity(owner,host,"pet",choice);
        assertTrue(real.values().stream().allMatch(Set::isEmpty));
        tick();
        assertTrue(hidden.contains(a));
        assertTrue(real.values().stream().allMatch(seen->seen.equals(Set.of(a))));
        var part=real.keySet().iterator().next();
        part.remove();
        tick();
        assertFalse(entry.active());
        assertTrue(real.isEmpty());
        assertTrue(hidden.isEmpty());
    }
    @Test void unsupportedBindingsFailBeforeReservation() {
        assertThrows(UnsupportedOperationException.class,()->api.bindEntity(owner,a,"pet",options()));
        assertThrows(IllegalArgumentException.class,()->api.bindEntity(owner,host,"pet",options().withPolicy(null)));
        assertEquals(0,displays.nativeDisplays.size());
        assertTrue(actions.isEmpty());
        assertNull(data);
    }
    @Test void failedReloadAndPackRefusalLeaveVanillaHostVisible() {
        var binding=api.bindEntity(owner,host,"actor",options());
        var request=PackPublisher.prepare(build.pack(),"https://example.invalid/test.zip","",false);
        packs.deploy(request);
        packs.status(new org.bukkit.event.player.PlayerResourcePackStatusEvent(a,request.id(),
            org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.DECLINED));
        packs.status(new org.bukkit.event.player.PlayerResourcePackStatusEvent(a,request.id(),
            org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED));
        assertEquals(PackState.DECLINED,packs.state(a));
        tick();
        assertTrue(actions.isEmpty());
        packs.status(new org.bukkit.event.player.PlayerResourcePackStatusEvent(b,request.id(),
            org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED));
        tick();
        assertEquals(Set.of(b),hidden);
        packs.status(new org.bukkit.event.player.PlayerResourcePackStatusEvent(b,request.id(),
            org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.FAILED_RELOAD));
        assertTrue(hidden.isEmpty());
        assertTrue(binding.active());
        var controller=binding.display().controller();
        displays.nativeDisplays.migrate(build,build);
        assertSame(controller,binding.display().controller());
        var removed=ArtifactStore.Build.local(Catalog.defaults());
        displays.nativeDisplays.migrate(build,removed);
        assertFalse(binding.active());
        assertNotNull(data);
        assertEquals(0,packs.virtual.size());
    }
    @Test void followKeepsTheHostAndEndsAtWorldChangeUnlessExplicitlyEnabled() {
        confirm();
        var entry=api.bindEntity(owner,host,"actor",BindingOptions.follow("simple"));
        tick();
        assertTrue(wire.read(a).stream().anyMatch(Add.class::isInstance));
        assertTrue(actions.isEmpty());
        assertNull(data);
        var reasons=new ArrayList<NativeDisplay.Reason>();
        entry.display().onRetire(reasons::add);
        world=world(2); at.setWorld(world);
        tick();
        assertFalse(entry.active());
        assertEquals(List.of(NativeDisplay.Reason.HOST_WORLD_CHANGED),reasons);
        assertTrue(hidden.isEmpty());
    }
    @Test void hostVelocityAndTeleportInputUseOriginalCoordinates() {
        var motion=new HostMotion();
        assertTrue(motion.read(host,at).teleport());
        ++now;
        at.setX(.25); at.setY(-.1); at.setYaw(25); at.setPitch(8);
        var input=motion.read(host,at);
        assertEquals(5,input.groundSpeed());
        assertEquals(-2,input.verticalSpeed());
        assertEquals(20,input.headYaw());
        assertEquals(8,input.headPitch());
        assertEquals(12,input.health());
        ++now;
        motion.teleported();
        at.setX(.5);
        assertEquals(0,motion.read(host,at).groundSpeed());
        ++now;
        at.setX(80);
        assertTrue(motion.read(host,at).teleport());
    }
    @Test void policyFailureDoesNotRevealItsHostOrDropAnotherViewer() {
        confirm();
        assertTrue(packs.confirm(b,build.pack().hash()));
        var entry=api.bindEntity(owner,host,"actor",options().withPolicy((viewer,mob)->{
            if(viewer==a) throw new IllegalStateException("policy unavailable");
            return true;
        }));
        tick(); tick();
        assertTrue(entry.active());
        assertTrue(wire.read(a).isEmpty());
        assertEquals(Set.of(b),hidden);
        entry.display().visible(b,false);
        packs.deploy(PackPublisher.prepare(new PackPublisher.Published("replacement"),null,null,false));
        confirm();
        assertTrue(packs.confirm(b,build.pack().hash()));
        tick();
        assertTrue(hidden.isEmpty());
    }
    @Test void submitChecksOwnershipCancellationAndRetirementAfterScheduling() {
        var entry=api.bindEntity(owner,host,"actor",BindingOptions.follow("submit"));
        var display=entry.display();
        var cancelled=api.submit(display,d->fail("cancelled")).toCompletableFuture();
        assertTrue(cancelled.cancel(false));
        queue.removeFirst().run();
        assertTrue(cancelled.isCancelled());
        var applied=api.submit(display,d->d.controller().variables(Map.of("offset",12d))).toCompletableFuture();
        queue.removeFirst().run();
        assertTrue(applied.isDone());
        assertFalse(applied.isCompletedExceptionally());
        assertEquals(12,display.controller().snapshot().variables().get("offset"));
        var retired=api.submit(display,d->fail("retired")).toCompletableFuture();
        entry.replace("pet");
        queue.removeFirst().run();
        assertTrue(retired.isCompletedExceptionally());
        schedulerRejected=true;
        assertTrue(api.submit(entry.display(),d->fail("rejected")).toCompletableFuture().isCompletedExceptionally());
        schedulerRejected=false;
        var pending=api.submit(entry.display(),d->fail("stopped")).toCompletableFuture();
        displays.clearAll();
        assertTrue(pending.isCompletedExceptionally());
        queue.removeFirst().run();
    }
    @Test void corruptOrForeignDeclarationsNeverSpawnOrDisappear() {
        var choice=options();
        assertThrows(IllegalArgumentException.class,()->
            new BindingDeclaration(hostId,"owner","unsafe\nmodel",choice,true,Map.of()));
        var valid=new BindingDeclaration(hostId,"owner","missing",choice,true,Map.of());
        data=valid.bytes();
        assertEquals(valid,BindingDeclaration.parse(data));
        assertThrows(IllegalArgumentException.class,()->api.restoreBinding(owner,host,choice.policy()));
        assertArrayEquals(valid.bytes(),data);
        data=Arrays.copyOf(data,data.length+1);
        assertThrows(IllegalArgumentException.class,()->api.restoreBinding(owner,host,choice.policy()));
        data=new BindingDeclaration(UUID.randomUUID(),"owner","pet",choice,true,Map.of()).bytes();
        assertThrows(IllegalArgumentException.class,()->api.restoreBinding(owner,host,choice.policy()));
        data=new BindingDeclaration(hostId,"owner","pet",choice,true,Map.of("transient",4d)).bytes();
        assertThrows(IllegalArgumentException.class,()->api.restoreBinding(owner,host,choice.policy()));
        assertEquals(0,packs.virtual.size());
        assertNotNull(data);
    }
}

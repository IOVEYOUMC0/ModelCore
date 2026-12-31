package lab.modelcore;

import java.lang.reflect.Field;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;
import lab.modelcore.api.*;
import lab.modelcore.composer.Json;
import lab.modelcore.pack.*;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.PacketDisplaysTest.*;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

/** Compile real files and replay the item/pose stream into two simulated clients. */
@Isolated
final class RuntimePipelineTest {
    private Field server;
    @BeforeEach void install() throws Exception {
        var f=Bukkit.class.getDeclaredField("server");
        f.setAccessible(true);
        assertNull(f.get(null));
        f.set(null,proxy(Server.class,(p,m,a)->switch(m.getName()) {
            case "isPrimaryThread" -> true;
            case "getMinecraftVersion" -> "26.3";
            case "getPlayer" -> audience.stream().filter(c->c.getUniqueId().equals(a[0])).findFirst().orElse(null);
            case "getWorld" -> world;
            case "getBodyYaw" -> 0f;
            case "getHealth","getMaxHealth" -> 20d;
            case "isOnGround" -> true;
            case "isSneaking","isSprinting","isSwimming","isInsideVehicle" -> false;
            default -> throw new AssertionError(m);
        }));
        server=f;
    }
    @AfterEach void restore() throws Exception { if(server!=null) server.set(null,null); }

    private static final class Resource extends ItemStack {
        String path;
        @Override public ItemStack clone() { return new Resource(path); }
        @Override public boolean isEmpty() { return path.isEmpty(); }
        Resource(String path) { this.path=path; }
        @Override public String toString() { return path; }
        @Override public boolean equals(Object other) { return other instanceof Resource r && path.equals(r.path); }
        @Override public int hashCode() { return path.hashCode(); }
    }

    private long time;
    private double[] x={0,4,35};
    private final List<Player> audience=new ArrayList<>();
    private final World world=proxy(World.class,(p,m,a)->switch(m.getName()) {
        case "getGameTime" -> time;
        case "getUID" -> new UUID(1,1);
        case "getName" -> "test";
        case "getPlayersSeeingChunk" -> audience;
        case "isChunkLoaded" -> true;
        case "hashCode" -> 123;
        case "equals" -> p==a[0];
        default -> throw new AssertionError(m);
    });
    private Player player(int i) {
        var id=new UUID(0,i);
        return proxy(Player.class,(p,m,a)->switch(m.getName()) {
            case "getUniqueId" -> id;
            case "isOnline","isValid","isChunkSent" -> true;
            case "getWorld" -> world;
            case "getBodyYaw" -> 0f;
            case "getHealth","getMaxHealth" -> 20d;
            case "isOnGround" -> true;
            case "isSneaking","isSprinting","isSwimming","isInsideVehicle" -> false;
            case "getLocation" -> {
                Location at=a==null?new Location(world,0,0,0):(Location)a[0];
                at.setX(x[i]);
                yield at;
            }
            case "hashCode" -> id.hashCode();
            case "equals" -> p==a[0];
            default -> throw new AssertionError(m);
        });
    }
    private final Player host=player(0),a=player(1),b=player(2);
    private final YamlConfiguration config=new YamlConfiguration();
    private final Plugin owner=proxy(Plugin.class,(p,m,args)->switch(m.getName()) {
        case "getConfig" -> config;
        case "isEnabled" -> true;
        case "getName" -> "PilotTest";
        case "namespace" -> "pilottest";
        case "getLogger" -> java.util.logging.Logger.getLogger("PilotTest");
        case "getServer" -> Bukkit.getServer();
        default -> throw new AssertionError(m);
    });
    private final PacketDisplaysTest.Wire wire=new PacketDisplaysTest().new Wire();
    private final PackPublisher packs=new PackPublisher(owner,wire,Resource::new,(model,tag)->new Resource(model.id()));
    // Allow 100 simulated three-part instances without changing any server configuration.
    { config.set("native-motion.max-entities-total",384); }
    private final ExternalDisplays displays=new ExternalDisplays(owner,384,packs);
    private final WorldPreview previews=new WorldPreview(owner,packs,displays.nativeDisplays);
    private ModelCoreServiceImpl api;
    private ArtifactStore.Build last;

    private void publish(ArtifactStore.Build next) {
        if(api==null) api=new ModelCoreServiceImpl(next,null,displays,packs);
        else api.publish(ModelCoreServiceImpl.snapshot(next,null,displays,packs));
        packs.metadata(next);
        if(last!=null) displays.nativeDisplays.migrate(last,next);
        displays.migrate(next.catalog(),next.rigs().keySet());
        last=next;
    }
    private final class Receiver {
        final Map<Integer,String> refs=new TreeMap<>();
        final Map<Integer,Transformation> poses=new TreeMap<>();
        void drain(Player viewer) {
            for(Object packet:wire.read(viewer)) {
                if(packet instanceof Data d) {
                    if((d.mask()&DisplayPackets.ITEM)!=0) refs.put(d.id(),((Resource)d.state().item()).path);
                    if((d.mask()&DisplayPackets.TRANSFORM)!=0) poses.put(d.id(),d.state().transform());
                } else if(packet instanceof Remove r) {
                    for(int id:r.ids()) { refs.remove(id); poses.remove(id); }
                } else if(packet instanceof Add add) assertFalse(refs.containsKey(add.id()));
            }
        }
        int faces(Path output) throws Exception {
            int faces=0;
            try(var zip=new ZipFile(output.resolve(PackBuilder.PACK).toFile())) {
                for(String ref:refs.values()) {
                    var entry=zip.getEntry("assets/modelcore/models/item/"+ref+".json");
                    assertNotNull(entry,ref);
                    try(var input=zip.getInputStream(entry)) {
                        var model=obj(Json.parse(new String(input.readAllBytes(),UTF_8)));
                        for(Object cube:rows(model,"elements")) faces+=sub(obj(cube),"faces").size();
                    }
                }
            }
            return faces;
        }
    }
    private final Receiver near=new Receiver(),far=new Receiver();
    private void tick() {
        ModelCoreRuntime.tick(displays,previews,packs.virtual);
        near.drain(a); far.drain(b);
    }
    private NativeDisplay attach() {
        return (NativeDisplay)api.attach(owner,host,"pilot",ModelDisplay.Renderer.NATIVE,
            DisplayAnimation.looping(0),1,EntityAttachment.FEET);
    }
    @TempDir Path project;
    private Map<String,Object> gallery;
    @BeforeEach void fixture() throws Exception {
        audience.addAll(List.of(a,b));
        var pack=Files.createDirectories(project.resolve("pack"));
        for(String name:List.of("pilot.geo.json","pilot.animation.json","pilot.png","gallery.json"))
            Files.copy(Path.of("examples/runtime/pack",name),pack.resolve(name));
        gallery=new LinkedHashMap<>(obj(((List<?>)Json.parse(Files.readString(pack.resolve("gallery.json")))).getFirst()));
    }
    private Path compile(String name,PackBuilder.Options options) throws Exception {
        Files.writeString(project.resolve("pack/gallery.json"),json(List.of(gallery)));
        Path out=project.resolve(name);
        PackBuilder.build(project,out,options,null);
        return out;
    }
    /** Keep only two independently moving rigid parts so 100 actors stay under the stock 256 part limit. */
    private ArtifactStore.Build benchmarkPack(boolean enabled) throws Exception { return benchmarkPack(enabled,false); }
    private ArtifactStore.Build benchmarkPack(boolean enabled,boolean alternate) throws Exception {
        var root=Files.createDirectory(project.resolve(enabled?"runtime":"legacy"));
        var pack=Files.createDirectory(root.resolve("pack"));
        Files.copy(Path.of("examples/actor/pack/actor.png"),pack.resolve("actor.png"));
        var geo=obj(Json.parse(Files.readString(Path.of("examples/actor/pack/actor.geo.json"))));
        for(var bone:rows(obj(rows(geo,"minecraft:geometry").getFirst()),"bones")) {
            var item=obj(bone);
            if(!Set.of("head","hand").contains(item.get("name"))) item.remove("cubes");
        }
        Files.writeString(pack.resolve("actor.geo.json"),json(geo));
        var actor=obj(Json.parse(Files.readString(Path.of("examples/actor/pack/actor.animation.json"))));
        var actions=sub(actor,"animations");
        actions.keySet().retainAll(Set.of("breath","attack"));
        var wave=map("0.0",List.of(0,0,0),"0.5",List.of(0,0,25),"1.0",List.of(0,0,0));
        actions.put("loop",map("animation_length",1,"loop",true,"bones",
            map("head",map("rotation",wave),"hand",map("rotation",wave))));
        // Bind the same expressions to their documented defaults on the legacy path.
        var options=map("id","actor","name","Actor","file","pack/actor.geo.json","backend","native",
            "native_motion",true,"animation","loop","animations",List.of("breath","attack"),
            "runtime_bones",List.of("head","hand"),"runtime_locators",List.of("weapon_tip"));
        if(enabled) {
            var config=sub(obj(list(Json.parse(Files.readString(Path.of("examples/actor/pack/gallery.json")))).getFirst()),"runtime_animation");
            config.remove("layers");
            options.put("runtime_animation",config);
        } else options.put("molang",map("query.health",20,"query.max_health",20,"variable.offset",0,"variable.tilt",0));
        Files.writeString(pack.resolve("actor.animation.json"),json(actor));
        var models=new ArrayList<Map<String,Object>>();
        models.add(options);
        if(alternate) {
            var other=new LinkedHashMap<>(options);
            other.put("id","other");
            other.remove("runtime_locators");
            models.add(other);
        }
        Files.writeString(pack.resolve("gallery.json"),json(models));
        Path out=root.resolve("out");
        PackBuilder.build(root,out,vanilla(PackTarget.MC_26_3),null);
        var build=ArtifactStore.validate(out);
        assertEquals(2,build.rigs().get("actor").groups());
        System.out.printf(Locale.ROOT,"actorPack enabled=%s report=%d zip=%d%n",enabled,
            Files.size(out.resolve("models-report.json")),Files.size(out.resolve("ModelCore.zip")));
        return build;
    }

    private final class FurnitureTarget implements FurnitureRuntime.Target {
        final Set<Player> allowed=Collections.newSetFromMap(new IdentityHashMap<>());
        final FurnitureRuntime.Spec spec;
        final Location at=new Location(world,0,0,0);
        Object variant=new Object();
        boolean active=true,ready;
        long generation=1;
        int checks,viewerChecks;
        boolean conditional;
        FurnitureTarget(String id,String model,boolean blueprint) {
            spec=new FurnitureRuntime.Spec(id,model,"",DisplayAnimation.Speed.NORMAL,1,
                new BoneOverride.Rotation(0,0,0,1),"test.variants.ground.elements."+id,blueprint);
        }
        public FurnitureRuntime.Spec spec() { return spec; }
        public Object key() { return this; }
        public boolean active() { return active; }
        public long generation() { return generation; }
        public boolean conditional() { return conditional; }
        public Set<Player> viewers() { viewerChecks++; return allowed; }
        public void quit(Player p) { allowed.remove(p); }
        public FurnitureRuntime.Anchor resolve() {
            checks++;
            return ready?new FurnitureRuntime.Anchor(host,variant,at.clone()):null;
        }
    }
    @Test void furnitureConditionRefreshNeverExpandsThePrivateAudienceDuringARejectedStep() throws Exception {
        publish(benchmarkPack(false,true));
        var bridge=new FurnitureRuntime(owner);
        bridge.start(api,false,()->{});
        var target=new FurnitureTarget("panel","actor",false);
        target.ready=target.conditional=true;
        target.allowed.add(a);
        bridge.submit(target);
        tick();
        assertEquals(1,target.viewerChecks,"initial mount and bounded verification share one condition pass");
        assertEquals(2,near.refs.size());
        assertTrue(far.refs.isEmpty());
        target.allowed.clear();
        time++;tick();
        assertEquals(2,target.viewerChecks);
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
        target.allowed.add(b);
        time++;tick();
        assertEquals(3,target.viewerChecks);
        assertTrue(near.refs.isEmpty());
        assertEquals(2,far.refs.size());
        bridge.close();
        time++;tick();
        assertTrue(far.refs.isEmpty());
        assertEquals(0,bridge.pending());
        assertEquals(0,bridge.active());
    }
    @Test void furnitureIntentsAreBoundedPrivateAndResistStaleConnections() throws Exception {
        publish(benchmarkPack(false,true));
        config.set("craftengine.max-pending",1);
        config.set("craftengine.checks-per-tick",1);
        var runtime=new FurnitureRuntime(owner);
        var stopped=new int[1];
        runtime.start(api,true,()->stopped[0]++);
        var v=new FurnitureTarget("rotor","actor",false);
        var later=new FurnitureTarget("base","other",false);
        v.allowed.add(a);
        for(int i=0;i<40;i++) runtime.submit(v);
        runtime.submit(later);
        tick();
        assertEquals(1,runtime.pending());
        assertEquals(0,v.checks);
        assertEquals(0,wire.next);
        runtime.unavailable();
        time++; tick();
        assertEquals(0,v.checks);
        runtime.published();
        time++; tick();
        assertEquals(1,v.checks);
        assertEquals(0,wire.next);
        v.ready=true;
        time++; tick();
        assertEquals(2,near.refs.size());
        assertTrue(far.refs.isEmpty(),"B received the initial spawn");
        var id=host.getUniqueId();
        var rotor=api.hostedModels(id).get("rotor");
        assertTrue(rotor.isAlive());
        var overlay=rotor.appearance(owner,b,1,ViewerAppearance.action("attack"));
        rotor.visible(b,true);
        time++; tick();
        assertTrue(far.refs.isEmpty(),"An overlay cannot extend the private audience");
        v.allowed.add(b); runtime.submit(v);
        time++; tick();
        assertEquals(2,far.refs.size());
        assertNotEquals(near.refs,far.refs);
        var phase=rotor.progress();
        runtime.submit(later); // A full pending queue must still accept a live hide.
        v.allowed.remove(a); runtime.submit(v);
        time++; tick();
        assertTrue(near.refs.isEmpty());
        assertEquals(2,far.refs.size());
        assertNotEquals(phase,rotor.progress());
        v.allowed.add(a); runtime.submit(v);
        v.allowed.remove(a); runtime.submit(v);
        later.ready=true;
        time++; tick();
        assertTrue(near.refs.isEmpty());
        assertEquals(2,api.hostedModels(id).size());
        var base=api.hostedModels(id).get("base");
        assertEquals(0,runtime.pending());
        assertNotSame(base,rotor);
        base.play(DisplayAnimation.paused(0,.75));
        later.allowed.add(a); runtime.submit(later);
        time++; tick();
        assertEquals(2,near.refs.size());
        assertEquals(.75,base.progress(),1e-6);
        assertNotEquals(.75,rotor.progress(),1e-6);
        overlay.close();
        time++;tick();
        var rejoined=player(2);
        runtime.quit(b);
        audience.set(1,rejoined);
        displays.nativeDisplays.forgetViewer(b);
        v.allowed.add(b); // late callback on the old connection
        runtime.submit(v);
        time++; tick();
        var fresh=new Receiver();
        fresh.drain(rejoined);
        assertTrue(fresh.refs.isEmpty());
        v.allowed.add(rejoined);
        runtime.submit(v);
        time++; tick(); fresh.drain(rejoined);
        assertEquals(2,fresh.refs.size());
        v.allowed.remove(b); runtime.submit(v);
        time++; tick(); fresh.drain(rejoined);
        assertEquals(2,fresh.refs.size());
        v.at.add(1,0,0); runtime.submit(v);
        time++; tick(); fresh.drain(rejoined);
        assertEquals(1,((NativeDisplays.Group)rotor).at.getX());
        v.active=false; runtime.submit(v);
        v.active=true; v.generation++; runtime.submit(v);
        time++; tick(); fresh.drain(rejoined);
        assertFalse(rotor.isAlive());
        assertEquals(2,fresh.refs.size());
        assertEquals(2,runtime.active());
        v.active=false; runtime.submit(v);
        time++; tick(); fresh.drain(rejoined);
        assertTrue(fresh.refs.isEmpty());
        assertEquals(1,runtime.active());
        later.variant=new Object();
        time++; tick();
        assertTrue(near.refs.isEmpty());
        assertEquals(0,runtime.active());
        assertTrue(api.hostedModels(id).isEmpty());
        runtime.close(); runtime.close();
        runtime.submit(later);
        assertEquals(0,runtime.pending());
        assertEquals(1,stopped[0]);
        assertEquals(0,packs.virtual.size());
        assertEquals(0,displays.nativeDisplays.size());
    }

    @Test void furnitureBlueprintDelayedOwnerAndRemoveDoNotResurrect() throws Exception {
        publish(benchmarkPack(false));
        var runtime=new FurnitureRuntime(owner);
        runtime.start(api,true,()->{});
        var missing=new FurnitureTarget("missing","not_present",false);
        missing.ready=true;
        var cancelled=new FurnitureTarget("old","actor",false);
        runtime.submit(cancelled);
        cancelled.active=false;
        runtime.submit(cancelled);
        assertEquals(0,runtime.pending());
        var v=new FurnitureTarget("blueprint","actor",true);
        v.ready=true;
        runtime.submit(v);
        runtime.submit(missing);
        runtime.published();
        tick();
        assertEquals(1,runtime.active());
        var display=api.hostedModels(host.getUniqueId()).get("blueprint");
        assertNotNull(display);
        var results=new ArrayList<NativeDisplay.Reason>();
        display.onRetire(results::add);
        for(int i=0;i<5;i++) { runtime.submit(v); time++; tick(); }
        assertSame(display,api.hostedModels(host.getUniqueId()).get("blueprint"));
        assertEquals(2,near.refs.size());
        var alias=new FurnitureTarget("blueprint","actor",true);
        alias.ready=true; alias.variant=v.variant;
        runtime.submit(alias);
        time++; tick();
        assertSame(display,api.hostedModels(host.getUniqueId()).get("blueprint"));
        assertEquals(1,runtime.active());
        v.ready=false;
        runtime.removed(host);
        time++; tick();
        assertTrue(near.refs.isEmpty());
        assertEquals(1,results.size());
        runtime.submit(v);
        for(int i=0;i<45;i++) { time++; tick(); }
        assertEquals(0,runtime.pending());
        assertEquals(0,runtime.active());
        assertEquals(0,packs.virtual.size());
        runtime.close();
    }

    @Test void viewerMotionKeepsTheBaseInterpolationAcrossAppearanceChanges() throws Exception {
        publish(benchmarkPack(false,true));
        var base=actor();
        tick();
        var at=new Location(world,1,0,0);
        assertTrue(base.move(at,2));
        try(var paint=base.appearance(owner,a,10,new ViewerAppearance("other","",null,List.of(),Map.of()))) {
            time++; tick();
            var mirror=base.looks.visual(a);
            assertNotSame(base,mirror);
            assertSame(base,base.looks.visual(b));
            assertFalse(mirror.entities.isEmpty());
            for(var part:mirror.entities) assertEquals(2,part.getTeleportDuration(),"new mirror");
            at.setZ(2);
            assertTrue(base.move(at,4));
            time++; tick();
            assertEquals(base.at,mirror.at);
            for(var part:mirror.entities) assertEquals(4,part.getTeleportDuration(),"moving mirror");
            assertTrue(base.move(at,0));
            time++; tick();
            for(var part:mirror.entities) assertEquals(0,part.getTeleportDuration(),"stationary reset");
        }
        time++; tick();
        assertTrue(base.isAlive());
        assertEquals(base.entityIds(a),base.entityIds(b));
        base.close();
    }

    @Test void viewerLayersMergeAndUndoOnCurrentPoseAndConnection() throws Exception {
        publish(benchmarkPack(false,true));
        var base=actor();
        var link=base.attachItem("badge","weapon_tip",new Resource("test:badge"),ModelAttachment.Placement.IDENTITY);
        var other=proxy(Plugin.class,(p,m,args)->switch(m.getName()) {
            case "isEnabled" -> true;
            case "getName" -> "SecondOwner";
            default -> throw new AssertionError(m);
        });
        tick();
        assertEquals(3,near.refs.size());
        assertEquals(near.refs,far.refs);
        var initial=base.entityIds(b);
        var hide=new ViewerAppearance("","attack",null,List.of(new ViewerAppearance.Visibility("head",true,false)),Map.of());
        var low=base.appearance(owner,a,10,hide);
        time++; tick();
        assertEquals(3,near.refs.size());
        assertTrue(near.poses.values().stream().anyMatch(t->t.getScale().x==0));
        assertTrue(near.refs.containsValue("test:badge"));
        assertEquals(initial,base.entityIds(b));
        assertEquals("attack",base.appearance(a).animation());
        assertEquals("loop",base.appearance(b).animation());
        assertEquals(1,base.looks.groups());
        var equal=base.appearance(owner,b,10,hide);
        time++; tick();
        assertEquals(1,base.looks.groups());
        assertEquals(near.refs,far.refs);
        var higher=base.appearance(other,a,20,ViewerAppearance.action("breath"));
        assertEquals("breath",base.appearance(a).animation());
        var later=base.appearance(owner,a,20,ViewerAppearance.action("loop"));
        assertEquals("loop",base.appearance(a).animation());
        later.close();
        assertEquals("breath",base.appearance(a).animation());
        assertFalse(base.appearance(a).hiddenNodes().isEmpty());
        assertThrows(IllegalArgumentException.class,()->higher.update(ViewerAppearance.action("missing"),20));
        assertEquals("breath",base.appearance(a).animation());
        var replace=new ViewerAppearance("other","attack",null,List.of(),Map.of());
        equal.update(replace,15);
        time++; tick();
        assertEquals("other",base.appearance(b).model());
        assertEquals(ModelAttachment.Status.MISSING_POINT,link.status(b));
        assertEquals(2,far.refs.size());
        assertTrue(far.refs.values().stream().allMatch(s->s.contains("other")));
        assertTrue(near.refs.containsValue("test:badge"));
        displays.clear(other);
        assertFalse(higher.active());
        assertEquals("attack",base.appearance(a).animation());
        low.close(); time++; tick();
        assertEquals(initial,base.entityIds(a));
        assertEquals(3,near.refs.size());
        assertEquals(2,far.refs.size());
        base.visible(b,false); time++; tick();
        assertTrue(far.refs.isEmpty());
        base.visible(b,true);
        equal.close(); time++; tick();
        assertEquals(near.refs,far.refs);
        assertNull(base.looks);
        var stale=base.appearance(owner,a,2,ViewerAppearance.attachment("badge",false));
        time++; tick();
        assertFalse(near.refs.containsValue("test:badge"));
        var reconnect=player(1);
        audience.set(0,reconnect);
        time++; tick();
        var laterClient=new Receiver(); laterClient.drain(reconnect);
        assertEquals(3,laterClient.refs.size());
        displays.nativeDisplays.forgetViewer(a);
        assertFalse(stale.active());
        assertThrows(IllegalStateException.class,()->stale.update(hide,4));
        base.remove(); time++; tick(); laterClient.drain(reconnect);
        assertTrue(laterClient.refs.isEmpty() && far.refs.isEmpty());
        assertEquals(0,packs.virtual.size());
        assertEquals(0,displays.nativeDisplays.size());
    }

    @Test void attachReplaceHideBorrowAndRetire() throws Exception {
        publish(benchmarkPack(false));
        var at=new Location(world,0,0,0);
        NativeDisplay base=api.placeNative(owner,at,"actor",DisplayAnimation.looping(0),1);
        var child=api.placeNative(owner,at,"actor",DisplayAnimation.looping(0),1);
        var p=ModelAttachment.Placement.IDENTITY;
        var item=new Resource("test:one");
        var old=base.attachItem("top","weapon_tip",item,p);
        item.path="changed";
        tick();
        assertTrue(near.refs.containsValue("test:one"));
        assertEquals(5,near.refs.size());
        var tip=base.bonePose("weapon_tip");
        var packet=near.poses.get(near.refs.entrySet().stream().filter(e->e.getValue().equals("test:one"))
            .findFirst().orElseThrow().getKey());
        assertEquals(tip.x(),packet.getTranslation().x,1e-5);
        assertEquals(tip.y(),packet.getTranslation().y,1e-5);
        assertEquals(tip.z(),packet.getTranslation().z,1e-5);
        assertThrows(IllegalArgumentException.class,()->base.attachModel("top","ghost",child,ModelAttachment.Ownership.BORROW,p));
        assertTrue(old.active());
        var link=base.attachModel("top","weapon_tip",child,ModelAttachment.Ownership.BORROW,p);
        old.close();
        assertTrue(link.active());
        var leaf=child.attachItem("end","head",new Resource("test:leaf"),p);
        assertThrows(IllegalArgumentException.class,()->child.attachModel("end","head",base,ModelAttachment.Ownership.TRANSFER,p));
        assertTrue(leaf.active());
        child.play(DisplayAnimation.paused(0,.75));
        time++; tick();
        assertEquals(.75,child.progress(),1e-9);
        assertNotEquals(child.progress(),base.progress());
        assertTrue(near.refs.containsValue("test:leaf"));
        assertFalse(near.refs.containsValue("test:one"));
        link.visible(false); time++; tick();
        assertEquals(2,near.refs.size());
        assertEquals(2,far.refs.size());
        link.visible(true);
        base.visible(a,false); time++; tick();
        assertEquals(0,near.refs.size());
        assertEquals(5,far.refs.size());
        link.close(); link.close();
        assertTrue(child.isAlive());
        time++; tick();
        assertEquals(3,near.refs.size());
        var lifetime=new ArrayList<NativeDisplay.Reason>();
        base.onRetire(lifetime::add);
        base.attachModel("top","weapon_tip",child,ModelAttachment.Ownership.TRANSFER,p);
        base.remove(); time++; tick();
        assertFalse(child.isAlive());
        assertFalse(leaf.active());
        assertEquals(List.of(NativeDisplay.Reason.REMOVED),lifetime);
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
        assertEquals(0,packs.virtual.size());
        assertEquals(0,displays.nativeDisplays.size());
    }

    @Test void sleepingAttachmentReadsItsCurrentAncestryWithoutRendering() throws Exception {
        publish(dials());
        audience.clear();
        var base=dial();
        var next=dial();
        var leaf=dial();
        next.play(DisplayAnimation.paused(0,0));
        leaf.play(DisplayAnimation.paused(0,0));
        var one=base.attachModel("one","tip",next,ModelAttachment.Ownership.BORROW,ModelAttachment.Placement.IDENTITY);
        next.attachModel("two","tip",leaf,ModelAttachment.Ownership.TRANSFER,ModelAttachment.Placement.IDENTITY);
        var point=leaf.point("tip");
        var initial=point.pose();
        int ids=wire.next;
        tick();
        time=10;tick();
        var atQuarter=point.pose();
        assertTrue(Math.abs(atQuarter.x()-initial.x())>.25);
        assertEquals(atQuarter,leaf.bonePose("tip"));
        var root=new double[12];
        point.matrix(BonePoint.Space.WORLD,root,0);
        assertEquals(root[3],atQuarter.x(),1e-6);
        one.visible(false);
        assertFalse(point.visible());
        base.move(new Location(world,10,2,3),0);
        var moved=point.pose();
        assertEquals(10,moved.x()-atQuarter.x(),1e-6);
        assertEquals(2,moved.y()-atQuarter.y(),1e-6);
        assertEquals(3,moved.z()-atQuarter.z(),1e-6);
        assertTrue(wire.delivered.isEmpty());
        assertEquals(ids,wire.next);
        one.visible(true);
        audience.add(a); tick();
        assertEquals(6,near.refs.size());
        assertEquals(moved,point.pose());
        assertEquals(6,api.clear(owner));
        assertFalse(point.valid());
        assertEquals(0,packs.virtual.size());
    }

    @Test void attachmentReplacementRollsBackPacketAndProjectionAllocationsAtQuota() throws Exception {
        var build=dials();
        var external=new ExternalDisplays(owner,7,packs);
        var service=new ModelCoreServiceImpl(build,null,external,packs);
        packs.metadata(build);
        external.migrate(build.catalog(),build.rigs().keySet());
        var base=service.placeNative(owner,new Location(world,0,0,0),"dial",DisplayAnimation.looping(0),1);
        var item=base.attachItem("one","tip",new Resource("old"),ModelAttachment.Placement.IDENTITY);
        var layer=base.appearance(owner,a,1,ViewerAppearance.action("spin3"));
        assertEquals(6,external.nativeDisplays.size());
        assertThrows(IllegalStateException.class,()->base.attachItem("one","tip",new Resource("new"),ModelAttachment.Placement.IDENTITY));
        assertSame(item,base.attachments().get("one"));
        assertTrue(item.active());
        assertEquals(6,external.nativeDisplays.size());
        ModelCoreRuntime.tick(external,null,packs.virtual); near.drain(a); far.drain(b);
        assertTrue(near.refs.containsValue("old") && far.refs.containsValue("old"));
        assertEquals(3,near.refs.size());
        assertEquals(3,far.refs.size());
        layer.close();
        var current=base.attachItem("one","tip",new Resource("new"),ModelAttachment.Placement.IDENTITY);
        item.close();
        assertTrue(current.active());
        assertEquals(3,service.clear(owner));
        assertEquals(0,external.nativeDisplays.size());
        assertEquals(0,packs.virtual.size());
    }

    @Test void syncCommandsFromCallbacksPreserveIntervalsAndIgnoreCancelledDeliveries() throws Exception {
        publish(dials());
        var sync=api.animationSync().orElseThrow();
        var group=sync.create(owner,"callbacks",Drivers.manual());
        var binding=group.bind(dial(),Binding.loop("spin2"));
        var history=new ArrayList<Double>();
        var late=new AnimationTimeline.Marker(1.5,"t","late");
        var early=new AnimationTimeline.Marker(.5,"t","early");
        AnimationController.Subscription[] once={null};
        binding.onMarkers(List.of(late),event->history.add(event.localCycles()));
        binding.onMarkers(List.of(early),event->history.add(event.localCycles()));
        once[0]=binding.onMarkers(List.of(early),event->{
            once[0].close();
            group.setPosition(.1);
            group.setPosition(.8);
            group.setPosition(.1);
            group.setRate(1); // Unsupported deferred write is visible in group diagnostics.
        });
        tick();
        group.setPosition(.8);
        time++;tick();tick();
        assertEquals(List.of(.25,.75),history);
        assertEquals(.8,binding.phase(),1e-12);
        time++;tick();
        assertEquals(List.of(.25,.75,.75,.25,.25,.75,.75,.25),history);
        assertEquals(.1,binding.phase(),1e-12);
        assertEquals(1,group.snapshot().faults());
        assertTrue(group.snapshot().diagnostic().contains("time"));
        group.setPosition(.8);
        binding.close();
        time++;tick();
        assertEquals(8,history.size(),"cancel queued deliveries on detach");
        api.clear(owner);
    }

    @Test void syncFaultsRecoveryAndSourceCloseDoNotLeakClaimsOrStopAnotherOwnerGroup() throws Exception {
        publish(dials());
        var sync=api.animationSync().orElseThrow();
        var healthy=sync.create(owner,"ok",Drivers.timeCyclesPerSecond(.5));
        var good=healthy.bind(dial(),Binding.loop("spin2"));
        int[] calls={0};
        var d=dial();
        var broken=sync.create(owner,"bad",Drivers.custom(input->{
            if(++calls[0]==1) return .4;
            if(calls[0]==2) throw new IllegalArgumentException("source error");
            return Double.NaN;
        }));
        var bad=broken.bind(d,Binding.loop("spin2"));
        tick();time++;tick();tick();
        assertEquals(2,calls[0]);
        assertTrue(broken.snapshot().driver().failed());
        assertEquals(.4,bad.phase());
        broken.driver().recover();
        time++;tick();
        assertTrue(broken.snapshot().driver().failed());
        assertEquals(.4,bad.phase());
        broken.driver().replace(input->.6);
        time++;tick();
        assertEquals(.6,bad.phase());
        assertEquals(.075,good.phase(),1e-12);
        broken.driver().replace(input->{ broken.close(); return .8; });
        time++;tick();
        assertFalse(bad.active());
        assertTrue(d.isAlive());
        assertEquals(.6,d.progress(),1e-12);
        var successor=sync.create(owner,"bad",Drivers.manual(.9));
        var replacement=successor.bind(d,Binding.loop("spin3"));
        broken.close();bad.close();
        assertTrue(replacement.active());
        assertEquals(.9,d.progress(),1e-12);
        assertThrows(IllegalStateException.class,()->healthy.bind(d,Binding.loop("spin2")));
        assertEquals(4,api.clear(owner));
        assertTrue(sync.groups(owner).isEmpty());
    }
    @Test void emptyGroupAcceptsAPreviouslyAdvancedClockAndZeroRatioSurvivesWideSilentSeeks() throws Exception {
        publish(dials());
        var sync=api.animationSync().orElseThrow();
        var source=Drivers.timeCyclesPerSecond(1);
        source.advance(200);
        var g=sync.create(owner,"resumed",source);
        tick(); time++; tick();
        assertEquals(201,g.snapshot().driver().tick());
        assertEquals(0,g.snapshot().faults());
        g.seekCycles(Double.MAX_VALUE);
        var fixed=g.bind(dial(),Binding.loop("spin2").ratio(0).offsetCycles(.375));
        g.seekCycles(-Double.MAX_VALUE);
        assertEquals(.375,fixed.phase(),1e-12);
        assertEquals(0,g.snapshot().faults());
        assertEquals(2,api.clear(owner));
    }

    @Test void syncReloadResolvesRetainedNamedClipsAndOnlyRetiresTheLostMember() throws Exception {
        var original=dials();
        publish(original);
        var g=api.animationSync().orElseThrow().create(owner,"reload",Drivers.manual(.375));
        var first=dial();
        var second=dial();
        var ids=first.entityIds();
        var point=first.point("tip");
        var retained=g.bind(first,Binding.loop("spin3"));
        var removed=g.bind(second,Binding.loop("spin5"));
        var retired=new ArrayList<NativeDisplay.Reason>();
        first.onRetire(retired::add);
        second.onRetire(retired::add);
        var events=new ArrayList<SyncBinding.Crossing>();
        retained.onMarkers(List.of(new AnimationTimeline.Marker(1.5,"sample","middle")),events::add);
        tick();
        assertEquals(1,first.animation().animation());
        var pose=point.pose();
        var source=Path.of("examples/sync/pack");
        for(var name:List.of("dial.geo.json","dial.animation.json","dial.png"))
            Files.copy(source.resolve(name),project.resolve("pack").resolve(name));
        gallery=new LinkedHashMap<>(obj(list(Json.parse(Files.readString(source.resolve("gallery.json")))).getFirst()));
        gallery.put("animations",List.of("sweep2","sweep3","spin3"));
        var next=ArtifactStore.validate(compile("moved-slot",vanilla(PackTarget.MC_26_3)));
        assertEquals(original.pack(),next.pack(),"same items and geometry");
        assertEquals(3,next.catalog().get(0).clip("spin3"));
        assertThrows(Exception.class,()->ArtifactStore.validate(project.resolve("bad-input")));
        assertTrue(retained.active() && removed.active());
        publish(next);
        assertTrue(retained.active(),"the same named clip and same rig now use slot 3");
        assertFalse(removed.active());
        assertEquals(List.of(NativeDisplay.Reason.RESOURCE_CHANGED),retired);
        assertEquals(List.of(retained),g.bindings());
        assertEquals(3,first.animation().animation());
        assertEquals(.375,retained.phase());
        assertEquals(ids,first.entityIds());
        assertTrue(point.valid());
        assertEquals(pose.model(),point.pose().model());
        assertTrue(events.isEmpty());
        g.advanceBy(.25);
        time++;tick();
        verifyDial(near,1,3,.625);
        assertEquals(1,events.size());
        assertEquals(.5,events.getFirst().localCycles());
        assertEquals(.625,point.pose().phase());
        // Keep the name, duration, geometry and items while changing only
        // the selected motion. This is no longer a slot-only migration.
        var animation=project.resolve("pack/dial.animation.json");
        var clipData=obj(Json.parse(Files.readString(animation)));
        var rotation=sub(sub(sub(sub(sub(clipData,"animations"),"spin3"),"bones"),"pointer"),"rotation");
        rotation.put("0.75",List.of(0,0,66));
        Files.writeString(animation,json(clipData));
        var changed=ArtifactStore.validate(compile("changed-track",vanilla(PackTarget.MC_26_3)));
        assertEquals(next.pack(),changed.pack());
        publish(changed);
        assertFalse(retained.active());
        assertFalse(point.valid());
        assertEquals(List.of(NativeDisplay.Reason.RESOURCE_CHANGED,NativeDisplay.Reason.RESOURCE_CHANGED),retired);
        assertTrue(g.bindings().isEmpty());
        assertEquals(0,api.clear(owner));
        assertEquals(0,packs.virtual.size());
    }

    @Test void syncAbsoluteAndAnchoredPositionsAvoidCancellationAfterLargeInputs() throws Exception {
        publish(dials());
        var g=api.animationSync().orElseThrow().create(owner,"anchors",Drivers.manual(0x1.0p54));
        var aligned=g.bind(dial(),Binding.loop("spin2"));
        g.seekCycles(.375);
        assertEquals(.375,aligned.localCycles());
        var other=dial();
        other.play(DisplayAnimation.paused(0,.625));
        var kept=g.bind(other,Binding.loop("spin3").offsetCycles(0x1.0p54).keepPose());
        assertEquals(.625,kept.phase());
        g.advanceBy(.25);
        assertEquals(.875,kept.phase());
        kept.setOffsetCycles(-0x1.0p54,Rebind.KEEP_POSE);
        kept.setRatio(-.5);
        assertEquals(.875,kept.localCycles());
        g.seekCycles(1.125);
        assertEquals(.625,kept.phase());
        assertEquals(.625,g.checkpoint().members().getLast().mapping().phaseAt(1.125,3));
        kept.setOffsetCycles(.125,Rebind.ALIGN);
        assertEquals(-.4375,kept.localCycles());
        assertEquals(4,api.clear(owner),"two carriers per dial, excluding groups");
    }

    @Test void syncTransferExpiresOldCallbacksAndClearMatchesPluginIdentity() throws Exception {
        publish(rotorPack());
        var other=proxy(Plugin.class,(p,m,args)->switch(m.getName()) {
            case "isEnabled" -> true;
            case "getName" -> owner.getName();
            default -> throw new AssertionError(m);
        });
        var sync=api.animationSync().orElseThrow();
        var from=sync.create(owner,"same",Drivers.manual(.1));
        var target=sync.create(owner,"next",Drivers.manual(.2));
        var unrelated=sync.create(other,"same",Drivers.manual(.3));
        var d=api.placeNative(owner,new Location(world,0,0,0),"demo_rotor",DisplayAnimation.looping(0),1);
        var second=api.placeNative(other,new Location(world,0,0,0),"demo_rotor",DisplayAnimation.looping(0),1);
        var mapping=Binding.loop("spin");
        assertThrows(IllegalArgumentException.class,()->from.bind(second,mapping));
        var old=from.bind(d,mapping);
        var remaining=unrelated.bind(second,mapping);
        assertThrows(IllegalArgumentException.class,()->old.moveTo(unrelated,mapping));
        var marker=List.of(new AnimationTimeline.Marker(1,"t","half"));
        var seen=new ArrayList<String>();
        d.controller().marker("half_turn",e->seen.add("controller"));
        var stale=old.onMarkers(marker,e->seen.add("expired"));
        tick();
        from.setPosition(.8);
        var live=old.moveTo(target,mapping.keepPose());
        assertEquals(.8,live.phase(),1e-9);
        live.onMarkers(marker,e->{ throw new NoClassDefFoundError("unloaded callback"); });
        live.onMarkers(marker,e->seen.add("new"));
        target.setPosition(-.3);
        time++;tick();
        assertEquals(List.of("new","controller"),seen);
        assertEquals(1,target.snapshot().faults());
        assertTrue(target.snapshot().diagnostic().contains("unloaded callback"));
        stale.close();old.close();
        assertSame(unrelated,sync.find(other,"same").orElseThrow());
        assertEquals(3,api.clear(owner));
        assertTrue(remaining.active());
        assertTrue(second.isAlive());
        assertTrue(sync.groups(owner).isEmpty());
        unrelated.setPosition(.75);
        time++;tick();
        assertEquals(.75,second.progress(),1e-9);
        assertEquals(3,api.clear(other),"three rotor carriers");
        assertEquals(0,packs.virtual.size());
    }

    @Test void syncFarCadencePausesAndReversalsPublishOnlyRelevantDeltas() throws Exception {
        publish(dials());
        var d=dial();
        var clock=api.animationSync().orElseThrow().create(owner,"distance",Drivers.timeCyclesPerSecond(.5));
        clock.bind(d,Binding.loop("spin2"));
        tick();
        int close=0,distant=0;
        for(int i=0;i<15;i++) {
            time++;
            ModelCoreRuntime.tick(displays,previews,packs.virtual);
            close+=wire.read(a).size(); distant+=wire.read(b).size();
        }
        assertTrue(distant>0 && distant<close,"distance should reduce metadata");
        clock.pause(); tick();
        verifyDial(far,1,0,.375);
        int stable=wire.metadataCalls;
        advance(10);
        assertEquals(stable,wire.metadataCalls);
        clock.resume();clock.setRate(-.5);
        time++;tick();
        verifyDial(near,1,0,.35);
        verifyDial(far,1,0,.35);
        x[2]=80;
        advance(4);
        x[2]=3;
        time++;tick();
        verifyDial(far,1,0,.225);
        clock.seekCycles(.125);
        tick();
        verifyDial(far,1,0,.125);
        api.clear(owner);
    }

    @Test void syncCheckpointCanRecreateKeepPoseMappingsAndOldServiceCannotReopen() throws Exception {
        publish(dials());
        var sync=api.animationSync().orElseThrow();
        var group=sync.create(owner,"saved",Drivers.timeCyclesPerSecond(1.25,-.5));
        var first=dial();
        var second=dial();
        var a1=group.bind(first,Binding.loop("spin2").ratio(-.5));
        group.bind(second,Binding.time("spin3",2).ratio(1.5).offsetCycles(.125));
        tick();
        a1.setRatio(-.25,Rebind.KEEP_POSE);
        group.pause();
        var saved=group.checkpoint();
        assertEquals(.375,saved.members().getFirst().phase(),1e-12);
        assertEquals(.375,saved.members().getLast().phase(),1e-12);
        assertThrows(UnsupportedOperationException.class,()->saved.members().clear());
        group.seekCycles(10);
        group.close();
        var state=saved.driver();
        assertTrue(state.paused());
        var next=sync.create(owner,saved.id(),Drivers.timeCyclesPerSecond(state.position(),state.cyclesPerSecond()));
        if(state.paused()) next.pause();
        var b1=next.bind(first,saved.members().getFirst().mapping());
        var b2=next.bind(second,saved.members().getLast().mapping());
        assertEquals(.375,b1.phase(),1e-12);
        assertEquals(.375,b2.phase(),1e-12);
        tick();next.resume();
        time+=20;tick();
        assertEquals(.5,b1.phase(),1e-12);
        assertEquals(.875,b2.phase(),1e-12);
        api.close();
        displays.clearAll();
        assertFalse(b1.active());
        assertFalse(next.active());
        assertTrue(api.animationSync().isEmpty());
        assertThrows(IllegalStateException.class,()->sync.create(owner,"new",Drivers.manual()));
        assertEquals(0,packs.virtual.size());
    }

    @Test void syncMarkersTreatFloatingPointEndpointsAndHugeSpansConsistently() {
        var marker=new AnimationTimeline.Marker(.3,"m","third");
        var keys=new SyncMarkers(List.of(marker),1,Binding.Boundary.LOOP);
        var result=new ArrayList<SyncBinding.Crossing>();
        double slightlyLow=Math.nextDown(.3),slightlyHigh=.1+.2;
        assertTrue(keys.scan(0,slightlyLow,1,4,result::add));
        assertTrue(keys.scan(slightlyLow,.4,2,4,result::add));
        assertTrue(keys.scan(.4,slightlyHigh,3,4,result::add));
        assertTrue(keys.scan(slightlyHigh,0,4,4,result::add));
        assertEquals(List.of(1L,3L),result.stream().map(SyncBinding.Crossing::sequence).toList());
        result.clear();
        assertFalse(keys.scan(1e30,-1e30,5,2,result::add));
        assertTrue(result.size()<=2);
        var clamp=new SyncMarkers(List.of(marker),1,Binding.Boundary.CLAMP);
        result.clear();
        assertTrue(clamp.scan(-Double.MAX_VALUE,Double.MAX_VALUE,1,2,result::add));
        assertEquals(1,result.size());
    }

    @Test void syncRuntimeCallbacksMutateOnlyAtTheFollowingBoundary() throws Exception {
        publish(rotorPack());
        var d=api.placeNative(owner,new Location(world,0,0,0),"demo_rotor",DisplayAnimation.looping(0),1);
        var controller=d.controller();
        var group=api.animationSync().orElseThrow().create(owner,"phase",Drivers.manual(0));
        var binding=group.bind(d,Binding.loop("spin"));
        int[] events={0};
        controller.marker("half_turn",e->{
            events[0]++;
            assertEquals(.5,e.locator().phase(),1e-9);
            controller.play(AnimationController.Track.loop("high","lift"));
        });
        tick();
        group.setPosition(.75);
        time++;tick();
        assertEquals(1,events[0]);
        assertEquals(1,controller.snapshot().tracks().size());
        tick();
        assertEquals(1,controller.snapshot().tracks().size());
        time++;tick();
        assertEquals(2,controller.snapshot().tracks().size());
        binding.close();
        time++;tick();
        assertEquals(.75,d.progress(),1e-12);
        controller.resume();
        time++;tick();
        assertEquals(.775,d.progress(),1e-12);
        assertEquals(0,controller.snapshot().faults());
        api.clear(owner);
    }

    private ArtifactStore.Build dials() throws Exception {
        Path out=project.resolve("dial");
        PackBuilder.build(Path.of("examples/sync"),out,vanilla(PackTarget.MC_26_3),null);
        return ArtifactStore.validate(out);
    }
    private NativeDisplay dial() {
        return api.placeNative(owner,new Location(world,0,0,0),"dial",DisplayAnimation.looping(0),1);
    }
    private void verifyDial(Receiver receiver,int first,int clip,double phase) {
        verifyParts(receiver,"dial",first,clip,phase);
    }
    private void verifyParts(Receiver receiver,String model,int first,int clip,double phase) {
        var sampler=api.nativeSampler(model).orElseThrow();
        float[] data=new float[10];
        for(int i=0;i<sampler.parts().size();i++) {
            sampler.sample(clip,i,phase,data);
            var pose=receiver.poses.get(first+i);
            assertNotNull(pose,"missing ID "+(first+i));
            assertEquals(data[0],pose.getTranslation().x,1e-4);
            assertEquals(data[1],pose.getTranslation().y,1e-4);
            assertEquals(data[2],pose.getTranslation().z,1e-4);
            var q=pose.getLeftRotation();
            assertEquals(1,Math.abs(q.x*data[3]+q.y*data[4]+q.z*data[5]+q.w*data[6]),1e-4);
            for(int axis=0;axis<3;axis++) assertEquals(data[7+axis],pose.getScale().get(axis),1e-4);
        }
    }
    @Test void syncOneDriverFeedsThreeDistinctRigsIncludingScaleAndController() throws Exception {
        var entries=new ArrayList<Object>();
        for(var sample:List.of("sync","runtime-extension")) {
            var dir=Path.of("examples",sample,"pack");
            entries.addAll(list(Json.parse(Files.readString(dir.resolve("gallery.json")))));
            try(var files=Files.list(dir)) {
                for(var p:files.toList()) if(!p.getFileName().toString().equals("gallery.json"))
                    Files.copy(p,project.resolve("pack").resolve(p.getFileName()));
            }
        }
        Files.writeString(project.resolve("pack/gallery.json"),json(entries));
        var out=project.resolve("three-rigs");
        PackBuilder.build(project,out,vanilla(PackTarget.MC_26_3),null);
        publish(ArtifactStore.validate(out));
        x[2]=6;
        var at=new Location(world,0,0,0);
        int dialId=wire.next+1;
        var dial=dial();
        int standId=wire.next+1;
        var stand=api.placeNative(owner,at,"demo_base",DisplayAnimation.looping(0),1);
        int rotorId=wire.next+1;
        var rotor=api.placeNative(owner,at,"demo_rotor",DisplayAnimation.looping(0),1);
        // Compare authored motion to stateless samplers without a history-dependent offset.
        rotor.springs().values().forEach(BoneSpring::close);
        var hits=new ArrayList<AnimationController.Event>();
        rotor.controller().marker("half_turn",hits::add);
        var g=api.animationSync().orElseThrow().create(owner,"three-rigs",Drivers.manual());
        g.bindAll(List.of(new BindingRequest(dial,Binding.progress("sweep3")),
            new BindingRequest(stand,Binding.loop("pulse").ratio(-.5).offsetCycles(.125)),
            new BindingRequest(rotor,Binding.loop("spin"))));
        tick();
        for(double[] sample:new double[][]{{.5,.875},{.75,.75}}) {
            g.setPosition(sample[0]);
            time++;tick();
            for(var client:List.of(near,far)) {
                assertEquals(6,client.refs.size());
                verifyDial(client,dialId,4,sample[0]);
                verifyParts(client,"demo_base",standId,0,sample[1]);
                verifyParts(client,"demo_rotor",rotorId,0,sample[0]);
            }
        }
        assertEquals(1,hits.size());
        stand.remove();
        g.setPosition(.25);
        time++;tick();
        assertEquals(2,hits.size());
        assertEquals(2,g.bindings().size());
        assertEquals(.25,rotor.point("tip").pose().phase());
        assertEquals(5,api.clear(owner));
        time++;tick();
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
    }
    @Test void syncAcceptanceTableReachesTheSameThreeWorldPosesAcrossDayWrap() throws Exception {
        publish(dials());
        // Both clients are in the full-rate band for the exact step table.
        // syncFarCadencePausesAndReversalsPublishOnlyRelevantDeltas covers throttling.
        x[2]=6;
        time=23999;
        var clock=api.animationSync().orElseThrow().create(owner,"table",Drivers.timeCyclesPerSecond(1));
        int[] ids=new int[3];
        NativeDisplay[] displays=new NativeDisplay[3];
        BonePoint[] pointers=new BonePoint[3];
        for(int i=0;i<3;i++) {
            ids[i]=wire.next+1;
            displays[i]=dial();
            pointers[i]=displays[i].point("tip");
        }
        var bindings=clock.bindAll(List.of(
            new BindingRequest(displays[0],Binding.loop("spin2")),
            new BindingRequest(displays[1],Binding.loop("spin3").ratio(-.5)),
            new BindingRequest(displays[2],Binding.loop("spin5").ratio(1.5).offsetCycles(.25))));
        double[][] rows={
            {0,0,0,0,.25},{5,.25,.25,.875,.625},{20,1,0,.5,.75},
            {25,1.25,.25,.375,.125},{35,1.5,.5,.25,.5},{45,1.5,.5,.25,.5},
            {55,1.75,.75,.125,.875},{60,1.5,.5,.25,.5},{70,1,0,.5,.75},
            {95,-.25,.75,.125,.875},{96,2.375,.375,.8125,.8125},{101,2.125,.125,.9375,.4375}
        };
        int row=0;
        for(int n=0;n<=101;n++) {
            time=23999+n;
            tick();
            if(n!=rows[row][0]) continue;
            switch(n) {
                case 25 -> clock.setRate(.5);
                case 35 -> clock.pause();
                case 45 -> clock.resume();
                case 55 -> clock.setRate(-1);
                case 96 -> clock.seekCycles(2.375);
            }
            var position=clock.snapshot().driver();
            tick(); // A second render at the same time must never advance the source.
            assertSame(position,clock.snapshot().driver());
            assertEquals(n,position.tick());
            assertEquals(rows[row][1],position.position(),1e-12,"source at "+n);
            for(int i=0;i<3;i++) {
                double expected=rows[row][i+2];
                assertEquals(expected,bindings.get(i).phase(),1e-12,"member "+i+" at "+n);
                assertEquals(expected,displays[i].progress(),1e-12);
                assertEquals(expected,pointers[i].pose().phase(),1e-12);
                verifyDial(near,ids[i],i,expected);
                verifyDial(far,ids[i],i,expected);
            }
            row++;
        }
        assertEquals(rows.length,row);
        assertEquals(102,clock.snapshot().evaluations());
        assertEquals(0,clock.snapshot().faults());
        assertEquals(6,api.clear(owner));
        time++; tick();
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
    }

    @Test void syncRealPacketsAcrossLongWorldAgeJoinsSleepFractionalExitAndTransfer() throws Exception {
        publish(dials());
        time=24001+650000;
        var sync=api.animationSync().orElseThrow();
        var driver=Drivers.timeCyclesPerSecond(1);
        var group=sync.create(owner,"shared",driver);
        assertThrows(IllegalArgumentException.class,()->sync.create(owner,"duplicate",driver));
        var first=dial();
        int startB=wire.next+1;
        var second=dial();
        var third=dial();
        var members=group.bindAll(List.of(new BindingRequest(first,Binding.loop("spin2")),
            new BindingRequest(second,Binding.loop("spin3").ratio(-.5)),
            new BindingRequest(third,Binding.loop("spin5").ratio(1.5).offsetCycles(.25))));
        tick();
        verifyDial(near,1,0,0);
        time+=5;tick();
        verifyDial(near,startB,1,.875);
        verifyDial(far,startB,1,.875);
        assertEquals(.625,third.point("tip").pose().phase(),1e-12);
        assertThrows(IllegalStateException.class,second::pause);
        assertThrows(IllegalStateException.class,()->second.playAnimation("spin2"));
        time+=20;tick();
        assertEquals(.375,second.progress(),1e-12);
        int lateId=wire.next+1;
        var late=dial();
        var join=group.bind(late,Binding.loop("spin3").ratio(-.5));
        assertEquals(.375,join.phase(),1e-12);
        var held=dial();
        held.play(DisplayAnimation.paused(0,.8));
        var continuous=group.bind(held,Binding.loop("spin3").ratio(-.5).keepPose());
        assertEquals(.8,continuous.phase(),1e-12);
        members.get(1).setRatio(-.25);
        assertEquals(.375,second.progress(),1e-12);
        first.remove();
        time+=5; tick();
        assertEquals(.675,held.progress(),1e-12);
        verifyDial(near,lateId,1,.25);
        verifyDial(far,lateId,1,.25);
        time+=5; tick();
        assertEquals(.25,second.progress(),1e-12);
        members.get(1).setRatio(0);
        audience.clear();
        time+=80; tick();
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
        assertEquals(.25,second.progress(),1e-12);
        group.setRate(-2./3);
        time+=10;tick();
        audience.addAll(List.of(a,b)); x[1]=39;
        time++;tick();
        verifyDial(near,startB,1,.25);
        x[1]=3;
        time++;tick();
        verifyDial(near,startB,1,.25);
        var target=sync.create(owner,"manual",Drivers.progress(.5));
        assertThrows(IllegalArgumentException.class,()->join.moveTo(target,Binding.loop("absent")));
        assertTrue(join.active());
        var moved=join.moveTo(target,Binding.time("spin3",2));
        assertFalse(join.active());
        join.close();
        assertEquals(1./3,moved.phase(),1e-12);
        assertTrue(moved.active());
        var bounded=members.get(1).moveTo(target,Binding.progress("sweep2"));
        target.setProgress(1);
        time++; tick();
        verifyDial(near,startB,3,1);
        assertEquals(1,second.progress());
        assertTrue(second.finished());
        target.setProgress(.41927);
        assertFalse(second.finished());
        bounded.close();
        time+=200; tick();
        assertEquals(.41927,second.progress(),1e-12);
        assertEquals(DisplayAnimation.Speed.PAUSED,second.animation().speed());
        assertEquals(2,sync.clear(owner));
        assertTrue(late.isAlive());
        assertFalse(continuous.active());
        api.clear(owner);time++;tick();
        assertEquals(0,packs.virtual.size());
        assertEquals(0,displays.nativeDisplays.size());
    }

    @Test void syncMarkerOrderDirectionEndpointPauseCallbacksAndLimits() throws Exception {
        publish(dials());
        var sync=api.animationSync().orElseThrow();
        var clock=sync.create(owner,"events",Drivers.manual(.1));
        var display=dial();
        var member=clock.bind(display,Binding.loop("spin2"));
        var quarter=new AnimationTimeline.Marker(.5,"marker","quarter");
        var hits=new ArrayList<SyncBinding.Crossing>();
        member.onMarkers(List.of(quarter),hits::add);
        tick();
        clock.setPosition(2.3);
        for(int i=0;i<100;i++) { clock.snapshot(); display.point("tip").pose(); }
        assertTrue(hits.isEmpty());
        time++;tick();tick();
        assertEquals(List.of(.25,1.25,2.25),hits.stream().map(SyncBinding.Crossing::localCycles).toList());
        assertFalse(hits.stream().anyMatch(SyncBinding.Crossing::reverse));
        hits.clear();
        clock.driver().setPosition(.1);
        time++;tick();
        assertEquals(List.of(2.25,1.25,.25),hits.stream().map(SyncBinding.Crossing::localCycles).toList());
        assertTrue(hits.stream().allMatch(SyncBinding.Crossing::reverse));
        hits.clear();
        clock.seekCycles(2.3);
        clock.pause();
        time++;tick();
        assertTrue(hits.isEmpty());
        clock.resume();
        clock.seekCycles(0);
        var seam=new ArrayList<SyncBinding.Crossing>();
        var zero=member.onMarkers(List.of(new AnimationTimeline.Marker(0,"edge","a"),
            new AnimationTimeline.Marker(2,"edge","a")),seam::add);
        clock.setPosition(.25); time++;tick();
        clock.setPosition(1); time++;tick();
        assertEquals(1,hits.size());
        assertEquals(1,seam.size());
        zero.close();
        hits.clear();
        clock.seekCycles(0);
        var bounce=member.moveTo(clock,Binding.loop("spin2").boundary(Binding.Boundary.PING_PONG));
        bounce.onMarkers(List.of(quarter),hits::add);
        clock.setPosition(2.25); time++; tick();
        assertEquals(List.of(.25,1.75,2.25),hits.stream().map(SyncBinding.Crossing::localCycles).toList());
        assertEquals(List.of(false,true,false),hits.stream().map(SyncBinding.Crossing::reverse).toList());
        hits.clear();
        clock.setPosition(1e10); time++; tick();
        assertEquals(256,hits.size());
        assertEquals(1,bounce.truncated());
        hits.clear();
        audience.clear();
        var end=bounce.onMarkers(List.of(quarter),event->clock.pause());
        clock.seekCycles(0); clock.setPosition(.3);
        time++; tick();
        assertEquals(1,hits.size());
        time++;tick();
        assertTrue(clock.snapshot().driver().paused());
        end.close();
        clock.close();display.close();
        assertEquals(0,displays.nativeDisplays.size());
    }

    private ArtifactStore.Build rotorPack() throws Exception {
        Path out=project.resolve("rotor");
        PackBuilder.build(Path.of("examples/runtime-extension"),out,vanilla(PackTarget.MC_26_3),null);
        return ArtifactStore.validate(out);
    }
    private void disable(RuntimeModules.Key... keys) {
        var enabled=EnumSet.copyOf(RuntimeModules.DEFAULTS.enabled());
        enabled.removeAll(Arrays.asList(keys));
        displays.modules(new RuntimeModules(enabled));
    }

    @Test void switchesRetirePerFeatureHandlesAndRestoreEachConnectionWithoutChangingOtherClocks() throws Exception {
        publish(rotorPack());
        var at=new Location(world,0,0,0);
        var rotor=api.placeNative(owner,at,"demo_rotor",DisplayAnimation.looping(0),1);
        var control=rotor.controller();
        var point=rotor.point("tip");
        var defaults=rotor.springs().values().iterator().next();
        var badge=rotor.attachItem("slot","tip",new Resource("badge"),ModelAttachment.Placement.IDENTITY);
        var extra=control.play(AnimationController.Track.loop("upper","lift"),AnimationController.Replay.RESTART,
            List.of(AnimationController.Channels.rotation("hinge",false)));
        var layer=rotor.appearance(owner,a,1,ViewerAppearance.action("lift"));
        var sync=api.animationSync().orElseThrow();
        var clock=sync.create(owner,"gate",Drivers.manual(.25));
        var binding=clock.bind(rotor,Binding.loop("spin"));
        tick();
        assertNotEquals(near.refs,far.refs);
        disable(RuntimeModules.Key.POINTS);
        assertFalse(point.valid());
        assertThrows(IllegalStateException.class,point::pose);
        assertThrows(UnsupportedOperationException.class,()->rotor.point("tip"));
        assertTrue(api.nativeSampler("demo_rotor").orElseThrow().boneNodes().isEmpty());
        assertTrue(binding.active() && layer.active() && extra.active() && badge.active() && defaults.active());
        time++; tick();
        disable(RuntimeModules.Key.LOOKS,RuntimeModules.Key.CHANNELS);
        assertFalse(layer.active() || extra.active() || point.valid());
        assertTrue(binding.active() && badge.active() && rotor.point("tip").valid());
        assertThrows(UnsupportedOperationException.class,()->rotor.appearance(owner,a,1,ViewerAppearance.action("lift")));
        assertThrows(UnsupportedOperationException.class,()->control.play(AnimationController.Track.loop("upper","lift"),
            AnimationController.Replay.RESTART,List.of(AnimationController.Channels.rotation("hinge",false))));
        time++; tick();
        assertEquals(near.refs,far.refs);
        assertTrue(near.refs.containsValue("badge"));
        disable(RuntimeModules.Key.SPRINGS,RuntimeModules.Key.MOUNTS,RuntimeModules.Key.SYNC);
        assertFalse(defaults.active() || badge.active() || clock.active() || binding.active());
        assertTrue(rotor.springs().isEmpty() && rotor.attachments().isEmpty() && rotor.isAlive());
        assertThrows(UnsupportedOperationException.class,()->rotor.spring("tab",BoneSpring.Settings.defaults()));
        assertThrows(UnsupportedOperationException.class,()->rotor.attachItem("slot","tip",new Resource("x"),ModelAttachment.Placement.IDENTITY));
        assertTrue(api.animationSync().isEmpty());
        assertFalse(sync.inspect(rotor,Binding.loop("spin")).supported());
        assertThrows(IllegalStateException.class,()->sync.create(owner,"gate",Drivers.manual()));
        time++;tick();
        assertFalse(near.refs.containsValue("badge"));
        disable();
        assertNotSame(sync,api.animationSync().orElseThrow());
        assertTrue(rotor.springs().values().iterator().next().active());
        assertFalse(defaults.active() || extra.active() || point.valid() || layer.active());
        assertTrue(control.play(AnimationController.Track.loop("upper","lift"),AnimationController.Replay.RESTART,
            List.of(AnimationController.Channels.rotation("hinge",false))).active());
        rotor.remove();
        time++;tick();
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
        assertEquals(0,displays.nativeDisplays.size());
    }

    @Test void moduleSupportMatchesApiAndWorldRemovalPreservesIndependentSync() throws Exception {
        publish(rotorPack());
        var at=new Location(world,0,0,0);
        var rotor=api.placeNative(owner,at,"demo_rotor",DisplayAnimation.looping(0),1);
        var clock=api.animationSync().orElseThrow().create(owner,"clock",Drivers.manual());
        var binding=clock.bind(rotor,Binding.loop("spin"));
        disable(RuntimeModules.Key.POINTS,RuntimeModules.Key.MOUNTS,RuntimeModules.Key.CHANNELS,
            RuntimeModules.Key.LOOKS,RuntimeModules.Key.SPRINGS,RuntimeModules.Key.SYNC);
        for(var f:List.of(ModelCoreService.Feature.BONE_POINTS,ModelCoreService.Feature.DYNAMIC_ATTACHMENTS,
                ModelCoreService.Feature.CHANNEL_MASKS,ModelCoreService.Feature.VIEWER_APPEARANCE,
                ModelCoreService.Feature.BONE_SPRINGS,ModelCoreService.Feature.ANIMATION_SYNC)) {
            assertFalse(api.features().contains(f));
            assertEquals(RuntimeSupport.Status.UNSUPPORTED,rotor.runtimeSupport(f).status());
            assertEquals(RuntimeSupport.Status.UNSUPPORTED,api.runtimeSupport("demo_rotor",ModelDisplay.Renderer.NATIVE,f).status());
        }
        assertFalse(binding.active());
        assertTrue(rotor.isAlive());
        disable();
        var next=api.animationSync().orElseThrow().create(owner,"clock",Drivers.manual());
        var current=next.bind(rotor,Binding.loop("spin"));
        disable(RuntimeModules.Key.WORLD);
        assertFalse(current.active() || rotor.isAlive());
        assertTrue(next.active());
        assertThrows(UnsupportedOperationException.class,()->api.placeNative(owner,at,"demo_rotor",DisplayAnimation.looping(0),1));
        assertEquals(0,displays.nativeDisplays.size());
        disable();
        var display=api.placeNative(owner,at,"demo_rotor",DisplayAnimation.looping(0),1);
        assertTrue(display.isAlive());
        disable(RuntimeModules.Key.API);
        assertFalse(next.active() || display.isAlive());
    }

    @Test void disablingSlotsReleasesBorrowedChildrenAndRetiresTransferredChildren() throws Exception {
        publish(rotorPack());
        var at=new Location(world,0,0,0);
        var rotor=api.placeNative(owner,at,"demo_rotor",DisplayAnimation.looping(0),1);
        var borrowed=api.placeNative(owner,at,"demo_base",DisplayAnimation.looping(0),1);
        var taken=api.placeNative(owner,at,"demo_base",DisplayAnimation.looping(0),1);
        var one=rotor.attachModel("borrowed","tip",borrowed,ModelAttachment.Ownership.BORROW,ModelAttachment.Placement.IDENTITY);
        var two=rotor.attachModel("taken","tip",taken,ModelAttachment.Ownership.TRANSFER,ModelAttachment.Placement.IDENTITY);
        tick();
        disable(RuntimeModules.Key.MOUNTS);
        assertFalse(one.active() || two.active() || taken.isAlive());
        assertTrue(rotor.isAlive() && borrowed.isAlive() && rotor.attachments().isEmpty());
        assertTrue(borrowed.move(new Location(world,1,0,0),0));
        disable();
        assertTrue(rotor.attachments().isEmpty());
        rotor.remove();borrowed.remove();
        assertEquals(0,displays.nativeDisplays.size());
    }

    @Test void runtimeSupportIsReadOnlyAndDistinguishesTransportAndResourceState() throws Exception {
        var build=rotorPack();
        publish(build);
        var backend=ModelDisplay.Renderer.NATIVE;
        var feature=ModelCoreService.Feature.DYNAMIC_ATTACHMENTS;
        assertTrue(api.runtimeSupport("demo_rotor",backend,feature).supported());
        assertTrue(api.runtimeSupport("demo_rotor",backend,ModelCoreService.Feature.BONE_SPRINGS).supported());
        assertEquals(RuntimeSupport.Status.MISSING_RESOURCE,
            api.runtimeSupport("demo_base",backend,ModelCoreService.Feature.CHANNEL_MASKS).status());
        assertEquals(RuntimeSupport.Status.MISSING_RESOURCE,
            api.runtimeSupport("absent",backend,feature).status());
        assertEquals(RuntimeSupport.Status.UNSUPPORTED,
            NativeDisplays.support(build.rigs().get("demo_base"),false,feature).status());
        assertEquals(0,wire.next);
        var display=api.placeNative(owner,new Location(world,0,0,0),"demo_rotor",DisplayAnimation.looping(0),1);
        assertTrue(display.runtimeSupport(feature).supported());
        assertTrue(display.runtimeSupport(feature,NativeDisplay.Representation.PARTS).supported());
        assertEquals(RuntimeSupport.Status.MISSING_RESOURCE,
            display.runtimeSupport(feature,NativeDisplay.Representation.RAY).status());
        display.remove();
        assertEquals(RuntimeSupport.Status.RETIRED,display.runtimeSupport(feature).status());
        assertEquals(RuntimeSupport.Status.RETIRED,display.runtimeSupport(feature,NativeDisplay.Representation.FRAMES).status());
        packs.waiting();
        assertEquals(RuntimeSupport.Status.NOT_READY,api.runtimeSupport("demo_rotor",backend,feature).status());
        api.close();
        assertEquals(RuntimeSupport.Status.RETIRED,api.runtimeSupport("demo_rotor",backend,feature).status());
    }

    @Test void privateResumeSeedsThePoseAndDoesNotReplayPastMarkers() throws Exception {
        publish(rotorPack());
        var shape=api.current().find("demo_rotor");
        time=200;
        var group=displays.nativeDisplays.resumeManaged("private",owner,new Location(world,0,0,0),
            shape,last.rigs().get(shape.id()),DisplayAnimation.looping(0),30);
        var hits=new ArrayList<AnimationController.Event>();
        group.controller().marker("half_turn",hits::add);
        group.packet.visible(a,true);
        tick();
        assertEquals(.75,group.progress(),1e-9);
        assertEquals(.75,group.bonePose("tip").phase(),1e-9);
        advance(29);
        assertTrue(hits.isEmpty());
        advance(1);
        assertEquals(1,hits.size());
        assertEquals(.5,group.progress(),1e-9);
        group.remove();
    }

    @Test void syncOnlyTakesTheRuntimeBaseAndKeepsItsOriginalMarkers() throws Exception {
        publish(rotorPack());
        var model=api.placeNative(owner,new Location(world,0,0,0),"demo_rotor",DisplayAnimation.looping(0),1);
        var control=model.controller();
        var events=new ArrayList<AnimationController.Event>();
        control.marker("half_turn",events::add);
        var upper=control.play(new AnimationController.Track("up","lift",AnimationController.Loop.HOLD,
            AnimationController.Blend.OVERRIDE,20,"",1,1,.5,false),AnimationController.Replay.RESTART,
            List.of(AnimationController.Channels.rotation("hinge",false)));
        var sync=api.animationSync().orElseThrow();
        assertFalse(sync.inspect(model,Binding.loop("lower")).supported());
        var group=sync.create(owner,"base",Drivers.manual(.1));
        var binding=group.bind(model,Binding.loop("spin").ratio(-.5));
        assertThrows(IllegalStateException.class,control::pause);
        assertThrows(IllegalStateException.class,()->control.stop("base",0));
        assertThrows(IllegalStateException.class,()->control.play(AnimationController.Track.loop("base","lift")));
        tick();
        group.setPosition(5.2);
        for(int i=0;i<4;i++){time++;tick();}
        assertEquals(3,events.size());
        assertEquals(List.of(-1L,-2L,-3L),events.stream().map(AnimationController.Event::cycle).toList());
        assertTrue(events.stream().allMatch(e->e.locator()!=null && Math.abs(e.locator().phase()-.5)<1e-10));
        assertEquals(.4,model.progress(),1e-12);
        assertEquals(.4,model.bonePose("tip").phase(),1e-12);
        assertEquals(.2,upper.playback().elapsed(),1e-12);
        assertEquals(2,control.snapshot().tracks().size());
        assertTrue(upper.active());
        group.seekCycles(-2);
        time++;tick();
        assertEquals(3,events.size());
        assertEquals(0,model.progress(),1e-12);
        binding.close();
        time++;tick();
        assertEquals(0,model.progress(),1e-12);
        assertTrue(upper.active());
        model.resume();time++;tick();
        assertEquals(.025,model.progress(),1e-12);
        assertEquals(0,control.snapshot().faults());
        group.close(); model.close();
        assertEquals(0,packs.virtual.size());
    }
    @Test void sharedMirrorsKeepOneSimulationAndOneEventStream() throws Exception {
        publish(rotorPack());
        var d=(NativeDisplays.Group)api.placeNative(owner,new Location(world,0,0,0),"demo_rotor",DisplayAnimation.looping(0),1);
        var tip=d.point("tip");
        assertEquals(BonePoint.Geometry.EMPTY,tip.geometry());
        var spring=d.springs().values().iterator().next();
        spring.drive(new BoneSpring.Axes(0,0,16));
        var arrivals=new ArrayList<AnimationController.Event>();
        d.controller().marker("half_turn",arrivals::add);
        var layer=new ViewerAppearance("","",null,List.of(new ViewerAppearance.Visibility("rotor",false,false)),Map.of());
        var l=d.appearance(owner,a,10,layer);
        var r=d.appearance(owner,b,10,layer);
        var badge=d.attachItem("badge","tip",new Resource("test:tip"),ModelAttachment.Placement.IDENTITY);
        assertEquals(1,d.looks.groups());
        tick();
        assertFalse(d.packet.watching());
        assertTrue(d.looks.watching());
        for(int i=1;i<=60;i++) {
            time++; tick();
            assertTrue(near.refs.containsValue("test:tip"));
            assertEquals(near.refs,far.refs);
            var expected=tip.pose();
            var previous=spring.state();
            var samples=d.bonePose.evaluations;
            for(int j=0;j<100;j++) {
                var m=new double[12];
                tip.matrix(BonePoint.Space.WORLD,m,0);
                assertEquals(expected.x(),m[3],1e-7);
            }
            assertEquals(samples,d.bonePose.evaluations);
            assertEquals(previous,spring.state());
            assertEquals(expected,d.bonePose(a,"tip"));
        }
        assertEquals(2,arrivals.size());
        assertTrue(spring.state().asleep());
        assertEquals(16,spring.state().degrees().z(),.02);
        var stable=spring.state().steps();
        l.update(ViewerAppearance.action("lift"),10);
        d.setBoneOverride("tab",BoneOverride.rotate(0,0,.1,1));
        var lifted=d.bonePose(a,"tip");
        d.clearBoneOverride("tab");
        assertNotEquals(lifted,d.bonePose(a,"tip"));
        spring.enabled(false);
        assertNotEquals(lifted,d.bonePose(a,"tip"));
        spring.enabled(true);
        d.pause();
        for(int i=0;i<5;i++) { time++; tick(); }
        assertEquals(stable,spring.state().steps());
        d.resume();
        time++;tick();
        assertTrue(spring.state().steps()>stable);
        time+=1000; tick();
        assertEquals(0,spring.state().degrees().z(),1e-10);
        var one=tip.pose();
        assertTrue(one.world().stream().allMatch(Double::isFinite));
        d.move(new Location(world,12,0,0),0);
        assertEquals(0,spring.state().degrees().z(),1e-10);
        l.close(); r.close();
        d.remove(); time++;tick();
        assertFalse(badge.active());
        assertFalse(tip.valid());
        assertFalse(spring.active());
        assertEquals(0,packs.virtual.size());
        assertEquals(0,displays.nativeDisplays.size());
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
    }

    @Test void aNewNestedChildInheritsAnExistingProjectionAndRollbackIsAtomic() throws Exception {
        publish(benchmarkPack(false,true));
        var base=actor();
        var different=base.appearance(owner,a,4,ViewerAppearance.action("attack"));
        var child=actor();
        var grand=actor();
        var p=ModelAttachment.Placement.IDENTITY;
        var link=base.attachModel("link","weapon_tip",child,ModelAttachment.Ownership.BORROW,p);
        var leaf=child.attachModel("leaf","weapon_tip",grand,ModelAttachment.Ownership.TRANSFER,p);
        var item=grand.attachItem("end","head",new Resource("test:nested"),p);
        assertThrows(IllegalArgumentException.class,()->grand.attachItem("end","head",new Resource(""),p));
        assertTrue(item.active());
        time++; tick();
        assertEquals(7,near.refs.size());
        assertEquals(7,far.refs.size());
        assertTrue(near.refs.containsValue("test:nested") && far.refs.containsValue("test:nested"));
        assertNotEquals(child.entityIds(a),child.entityIds(b));
        assertNotEquals(grand.entityIds(a),grand.entityIds(b));
        different.update(new ViewerAppearance("other","",null,List.of(),Map.of()),10);
        time++;tick();
        assertEquals(ModelAttachment.Status.MISSING_POINT,link.status(a));
        assertEquals(2,near.refs.size());
        assertEquals(7,far.refs.size());
        different.close();
        time++;tick();
        assertEquals(near.refs,far.refs);
        base.visible(a,false);
        time++; tick();
        assertTrue(near.refs.isEmpty());
        assertEquals(7,far.refs.size());
        link.close();
        time++;tick();
        assertEquals(5,near.refs.size());
        assertTrue(leaf.active());
        assertTrue(item.active());
        child.remove();
        assertFalse(grand.isAlive());
        assertFalse(item.active());
        base.remove(); time++;tick();
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
        assertEquals(0,displays.nativeDisplays.size());
        assertEquals(0,packs.virtual.size());
    }

    @Test void removedReplacementOnlyRevokesThatLayer() throws Exception {
        var build=benchmarkPack(false,true);
        publish(build);
        var base=actor();
        var low=base.appearance(owner,a,1,ViewerAppearance.action("attack"));
        var high=base.appearance(owner,a,5,new ViewerAppearance("other","",null,List.of(),Map.of()));
        tick();
        assertEquals("other",base.appearance(a).model());
        var path=project.resolve("legacy/pack/gallery.json");
        Files.writeString(path,json(List.of(list(Json.parse(Files.readString(path))).getFirst())));
        var out=project.resolve("next");
        PackBuilder.build(project.resolve("legacy"),out,vanilla(PackTarget.MC_26_3),null);
        publish(ArtifactStore.validate(out));
        time++; tick();
        assertTrue(base.isAlive());
        assertTrue(low.active());
        assertFalse(high.active());
        assertEquals("actor",base.appearance(a).model());
        assertEquals("attack",base.appearance(a).animation());
        assertTrue(near.refs.values().stream().noneMatch(id->id.contains("other")));
        low.close();
        base.remove(); time++;tick();
        assertEquals(0,displays.nativeDisplays.size());
    }

    /** The regular suite checks counters on a small workload. -PfullBenchmark=true
     * increases only the test fixture's quota and sample count. Wire retains real
     * packet fields but excludes connection encoding, sockets and client rendering. */
    @Test void runtimeAndSyncWorkload() throws Exception {
        boolean full=Boolean.getBoolean("modelcore.fullBenchmark");
        int warm=full?100:8,samples=full?320:40;
        config.set("native-motion.max-entities-total",4096);
        config.set("api.max-displays-total",4096);
        var external=new ExternalDisplays(owner,4096,packs);
        var preview=new WorldPreview(owner,packs,external.nativeDisplays);
        var clockPack=dials();
        var service=new ModelCoreServiceImpl(clockPack,null,external,packs);
        external.migrate(clockPack.catalog(),clockPack.rigs().keySet());
        packs.metadata(clockPack);
        var sync=service.animationSync().orElseThrow();
        var at=new Location(world,0,0,0);
        var buffer=new double[12];
        int[] calls={0},events={0};
        var query=new ArrayList<BonePoint>();
        var springs=new ArrayList<BoneSpring>();
        var crowd=new ArrayList<NativeDisplays.Group>();
        for(int viewers:new int[]{0,1,2}) {
            audience.clear();
            if(viewers>0) audience.add(a);
            if(viewers==2) audience.add(b);
            for(int n:full?new int[]{1,100,500,1000}:new int[]{1,100}) {
                if(viewers==1 && n!=100) continue;
                for(String mode:List.of("independent","sync","groups","points","extensions")) {
                    boolean grouped=mode.equals("groups");
                    boolean driven=mode.equals("sync") || grouped;
                    boolean extended=mode.equals("extensions");
                    if(!mode.equals("independent") && !driven && n!=100 || grouped && n<100) continue;
                    if(viewers==1 && !mode.equals("sync")) continue;
                    int expectedGroups=grouped?n/10:driven?1:0;
                    SyncGroup clock=null;
                    for(int i=0;i<n;i++) {
                        var d=(NativeDisplays.Group)service.placeNative(owner,at,"dial",DisplayAnimation.looping(0),1);
                        crowd.add(d);
                        if(driven) {
                            if(i==0 || grouped && i%10==0) {
                                clock=sync.create(owner,"bench"+i,Drivers.custom(input->{
                                    calls[0]++;
                                    return input.tick()/40.;
                                }));
                            }
                            var binding=clock.bind(d,Binding.loop("spin2"));
                            if(i==0) binding.onMarkers(List.of(new AnimationTimeline.Marker(.5,"test","quarter")),
                                event->events[0]++);
                        }
                        if(i%10==0 && (extended || mode.equals("points"))) query.add(d.point("tip"));
                        if(extended) {
                            springs.add(d.spring("pointer",BoneSpring.Settings.defaults()));
                            d.attachItem("badge","tip",new Resource("sample"),ModelAttachment.Placement.IDENTITY);
                            if(viewers>0) d.appearance(owner,a,1,ViewerAppearance.action("spin3"));
                        }
                    }
                    assertEquals(expectedGroups,sync.groups(owner).size());
                    var latency=new long[samples];
                    long packets=0,bytes=0,sends=0,poses=0,steps=0;
                    for(int i=-warm;i<samples;i++) {
                        if(i==0) {
                            poses=crowd.stream().mapToLong(d->d.bonePose.evaluations).sum();
                            steps=springs.stream().mapToLong(s->s.state().steps()).sum();
                            events[0]=calls[0]=0;
                        }
                        time++;
                        long start=System.nanoTime();
                        if(extended && i%10==0) {
                            var drive=new BoneSpring.Axes(0,0,i%20==0?10:-10);
                            for(var spring:springs) spring.drive(drive);
                        }
                        ModelCoreRuntime.tick(external,preview,packs.virtual);
                        for(var point:query) point.matrix(BonePoint.Space.WORLD,buffer,0);
                        if(i>=0) latency[i]=System.nanoTime()-start;
                        if(i>=0) for(var batch:wire.delivered.values()) sends+=batch.size();
                        for(var viewer:audience) for(var packet:wire.read(viewer)) if(i>=0) {
                            var data=assertInstanceOf(Data.class,packet);
                            packets++;
                            bytes+=12*Integer.bitCount(data.mask()&(DisplayPackets.TRANSLATION|DisplayPackets.SCALE))
                                +16*Integer.bitCount(data.mask()&(DisplayPackets.LEFT|DisplayPackets.RIGHT));
                            assertEquals(0,data.mask()&DisplayPackets.ITEM,"No steady-state item refresh");
                        }
                    }
                    assertEquals(expectedGroups*samples,calls[0]);
                    assertEquals(driven?samples/40:0,events[0]);
                    for(var g:sync.groups(owner)) {
                        var result=g.snapshot();
                        assertEquals(0,result.faults(),result::diagnostic);
                        assertEquals(warm+samples,result.evaluations());
                        assertEquals(grouped?10:n,result.members().size());
                        assertSame(result,g.snapshot());
                    }
                    poses=crowd.stream().mapToLong(d->d.bonePose.evaluations).sum()-poses;
                    steps=springs.stream().mapToLong(s->s.state().steps()).sum()-steps;
                    int mirrors=crowd.stream().mapToInt(d->d.looks==null?0:d.looks.groups()).sum();
                    int parts=external.nativeDisplays.size();
                    assertEquals(extended && viewers>0?n:0,mirrors);
                    assertEquals(viewers>0,packets>0);
                    if(viewers>0 && n==100) assertTrue(sends<=2L*samples,
                        "one bundle per disjoint connection per step, not one per instance");
                    if(extended) assertEquals((long)(viewers==0?query.size():n)*samples,steps);
                    if(viewers==0 && !extended) assertEquals((long)query.size()*samples,poses);
                    assertEquals(n,external.nativeDisplays.instances());
                    assertEquals(parts,service.clear(owner));
                    time++; ModelCoreRuntime.tick(external,preview,packs.virtual);
                    for(var viewer:audience) wire.read(viewer);
                    assertTrue(wire.delivered.isEmpty());
                    assertEquals(0,external.nativeDisplays.size());
                    assertEquals(0,external.nativeDisplays.size(owner.getName()));
                    assertEquals(0,packs.virtual.size());
                    assertTrue(sync.groups(owner).isEmpty());
                    assertTrue(springs.stream().noneMatch(BoneSpring::active));
                    Arrays.sort(latency);
                    System.out.printf(Locale.ROOT,
                        "runtimeBench mode=%s viewers=%d n=%d groups=%d warm=%d samples=%d p50=%.2f p95=%.2f p99=%.2f sources=%d poses=%d springs=%d steps=%d mirrors=%d parts=%d events=%d metadata=%d transformBytes=%d sends=%d remaining=0%n",
                        mode,viewers,n,expectedGroups,warm,samples,latency[samples/2-1]/1e3,
                        latency[(int)Math.ceil(.95*samples)-1]/1e3,latency[(int)Math.ceil(.99*samples)-1]/1e3,
                        calls[0],poses,springs.size(),steps,mirrors,parts,events[0],packets,bytes,sends);
                    springs.clear(); query.clear(); crowd.clear();
                }
            }
        }
    }

    @Test void controllerWorkload() throws Exception {
        var old=benchmarkPack(false);
        var active=benchmarkPack(true);
        for(int viewers:new int[]{0,2}) for(int n:new int[]{1,10,50,100}) for(int mode=0;mode<=2;mode++) {
            audience.clear();
            if(viewers==2) audience.addAll(List.of(a,b));
            publish(mode==0?old:active);
            var crowd=new ArrayList<NativeDisplay>();
            for(int i=0;i<n;i++) {
                var d=api.placeNative(owner,new Location(world,0,0,0),"actor",DisplayAnimation.looping(0),1);
                crowd.add(d);
                if(mode==2) {
                    var c=d.controller();
                    c.play(new AnimationController.Track("breath","breath",AnimationController.Loop.LOOP,
                        AnimationController.Blend.ADDITIVE,10,"upper",.5,1,0,false));
                    c.play(new AnimationController.Track("swing","attack",AnimationController.Loop.LOOP,
                        AnimationController.Blend.OVERRIDE,20,"arms",1,1,0,true));
                    c.marker("attack_hit",e->assertNotNull(e.locator()));
                }
            }
            assertTrue(displays.nativeDisplays.size()<=256);
            var latency=new long[320];
            long packets=0,bytes=0,submit=0;
            var before=new ArrayList<AnimationController.Snapshot>();
            long startWarm=System.nanoTime(),warm=0;
            for(int i=-100;i<latency.length;i++) {
                if(i==0) {
                    warm=System.nanoTime()-startWarm;
                    if(mode!=0) for(var d:crowd) before.add(d.controller().snapshot());
                }
                time++;
                long start=System.nanoTime();
                if(mode==2) {
                    var vars=Map.of("offset",(double)(i%20));
                    for(var d:crowd) d.controller().variables(vars);
                }
                ModelCoreRuntime.tick(displays,previews,packs.virtual);
                if(i>=0) latency[i]=System.nanoTime()-start;
                if(i>=0) for(var batch:wire.delivered.values()) submit+=batch.size();
                for(var viewer:audience) for(Object packet:wire.read(viewer)) if(i>=0) {
                    var data=assertInstanceOf(PacketDisplaysTest.Data.class,packet);
                    packets++;
                    bytes+=12*Integer.bitCount(data.mask()&(DisplayPackets.TRANSLATION|DisplayPackets.SCALE))
                        +16*Integer.bitCount(data.mask()&(DisplayPackets.LEFT|DisplayPackets.RIGHT));
                }
            }
            long evaluations=0,dirty=0,expressions=0,events=0;
            if(mode!=0) for(int i=0;i<n;i++) {
                var after=crowd.get(i).controller().snapshot();
                assertEquals(0,after.faults(),after::toString);
                evaluations+=after.evaluations()-before.get(i).evaluations();
                dirty+=after.dirtyBones()-before.get(i).dirtyBones();
                expressions+=after.expressions()-before.get(i).expressions();
                events+=after.events()-before.get(i).events();
            }
            assertEquals(mode==2?96L*n:0,events);
            assertEquals(viewers>0,packets>0);
            Arrays.sort(latency);
            System.out.printf(Locale.ROOT,
                "actorBench mode=%d viewers=%d n=%d warmMs=%.2f p50=%.2f p95=%.2f p99=%.2f eval=%d dirty=%d expr=%d events=%d packets=%d transformBytes=%d sends=%d%n",
                mode,viewers,n,warm/1e6,latency[159]/1e3,latency[303]/1e3,latency[316]/1e3,evaluations,
                dirty,expressions,events,packets,bytes,submit);
            crowd.forEach(NativeDisplay::remove);
            tick();
            assertEquals(0,displays.nativeDisplays.size());
            assertEquals(0,packs.virtual.size());
        }
    }
    private Path actorPack() throws Exception {
        var out=project.resolve("actor-output");
        PackBuilder.build(Path.of("examples/actor"),out,PackBuilder.Options.defaults(),null);
        publish(ArtifactStore.validate(out));
        return out;
    }
    private NativeDisplays.Group actor() {
        return (NativeDisplays.Group)api.display(owner,new Location(world,0,0,0),"actor",
            ModelDisplay.Renderer.NATIVE,DisplayAnimation.looping(0),1);
    }
    private static AnimationHost input(double speed,double health) {
        return new AnimationHost(speed,0,health,20,true,false,false,false,false,0,0,false);
    }
    private static double head(NativeDisplay d) {
        var m=d.bonePose("head").local();
        return Math.toDegrees(Math.atan2(m.get(4),m.get(0)));
    }
    private void advance(int count) { for(int i=0;i<count;i++) { time++; tick(); } }

    @Test void parameterizedPotMovesTheClickVolumeOffTheBowl() throws Exception {
        var root=Path.of("examples/roles");
        var out=project.resolve("pot-pack");
        PackBuilder.build(root,out,PackBuilder.Options.defaults(),null);
        publish(ArtifactStore.validate(out));
        var config=TemplateConfig.load(root.resolve("templates.yml"));
        var role=api.role("pot",config.role("pot","blueprints/machines/pot.geo.json")).orElseThrow();
        var state=role.parametersState().set("progress",1);
        try(var d=api.placeNative(owner,new Location(world,0,0,0),"pot",DisplayAnimation.looping(0),1);
            var view=state.project(d)) {
            for(boolean open:List.of(false,true,false)) {
                state.set("lid_open",open);
                assertEquals(Map.of(),view.apply());
                advance(1);
                var bowl=d.bonePose(role.slots().get("bowl").node());
                var ray=new PartRay(new Location(world,bowl.x(),bowl.y()+2,bowl.z(),0,90));
                var hits=new TreeMap<Double,String>();
                for(var part:role.regions()) {
                    d.point(part.node()).matrix(BonePoint.Space.WORLD,ray.pose,0);
                    var t=ray.intersect(part,4);
                    if(Double.isFinite(t)) hits.put(t,part.id());
                }
                assertEquals(open?"contents":"lid",hits.firstEntry().getValue(),hits::toString);
            }
        }
    }

    @Test void roleMappingsDriveOneLogicalActionAndMachineLayersOnBothTransports() throws Exception {
        var root=Path.of("examples/roles");
        var out=project.resolve("role-pack");
        PackBuilder.build(root,out,PackBuilder.Options.defaults(),null);
        var build=ArtifactStore.validate(out);
        publish(build);
        var templates=new TemplateRegistry(owner);
        templates.install(new TemplateRegistry.State(TemplateConfig.load(root.resolve("templates.yml")),Map.of()));
        api=new ModelCoreServiceImpl(build,null,displays,packs,null,templates);
        assertTrue(api.features().contains(ModelCoreService.Feature.MODEL_ROLES));
        assertTrue(api.runtimeSupport("pot",ModelDisplay.Renderer.NATIVE,ModelCoreService.Feature.MODEL_ROLES).supported());
        var bad=api.role("pot",map("role","example:test","slots",map("hook",
            map("required",true,"point","absent")))).orElseThrow();
        assertFalse(bad.ready());
        assertThrows(IllegalArgumentException.class,bad::parametersState);
        assertTrue(api.model("pot").isPresent());
        var physical=new HashSet<String>();
        for(String worker:List.of("maid_a","maid_b","maid_c")) {
            var role=api.role(worker).orElseThrow();
            assertEquals(role,api.role(worker+".native").orElseThrow());
            assertTrue(role.ready(),role.issues()::toString);
            assertEquals(2,role.regions().size());
            var clip=role.actions().get("work.harvest");
            physical.add(clip.clip());
            assertEquals(.55,clip.cuePhase().orElseThrow(),1e-6);
            assertEquals(worker.equals("maid_c"),clip.fallback());
            x[1]=4; x[2]=35;
            audience.remove(b);
            var d=api.placeNative(owner,new Location(world,0,0,0),worker,DisplayAnimation.looping(0),1);
            var tool=role.attach(d,"main_hand",new Resource("tool"));
            assertEquals(role.slots().get("main_hand").placement(),tool.placement());
            var markers=new ArrayList<AnimationController.Event>();
            d.controller().marker("impact",markers::add);
            var active=role.play(d,"work.harvest",true).orElseThrow();
            advance(4);
            var next=api.role(worker.equals("maid_b")?"maid_a":"maid_b").orElseThrow();
            try(var look=d.appearance(owner,a,2,new ViewerAppearance(next.modelId(),
                    next.actions().get("work.harvest").clip(),null,List.of(),Map.of()))) {
                assertEquals(next.physicalId(),d.appearance(a).model());
                audience.add(b);
                x[2]=5;
                advance(4);
                assertEquals(.4,active.playback().phase(),1e-6);
            }
            x[1]=35;
            advance(5);
            assertEquals(1,d.geometry(a).level());
            assertEquals(0,d.geometry(b).level());
            assertTrue(d.point(tool.node()).valid());
            assertEquals(.65,active.playback().phase(),1e-6);
            advance(12);
            assertEquals(clip.fallback()?0:1,markers.size());
            d.remove();
            tick();
        }
        assertEquals(Set.of("harvest","hoe_use","swing"),physical);

        var machine=api.role("pot").orElseThrow();
        assertEquals(2,machine.regions().size());
        var state=machine.parametersState().set("progress",.65).set("lid_open",true)
            .item("contents",new Resource("food"));
        assertThrows(IllegalArgumentException.class,()->state.set("progress",Double.NaN));
        assertThrows(IllegalArgumentException.class,()->state.set("lid_open",.1));
        var frame=state.frame();
        assertEquals("fill",frame.action());
        assertEquals(.65,frame.phase());
        assertEquals("food",frame.items().get("bowl").toString());
        ((Resource)frame.items().get("bowl")).path="changed";
        assertEquals("food",state.frame().items().get("bowl").toString());
        assertEquals(.65,new MenuPreview.Page("pot").frame(frame).phase());
        var pot=api.placeNative(owner,new Location(world,0,0,0),"pot",DisplayAnimation.looping(0),1);
        assertTrue(state.inspect(pot,NativeDisplay.Representation.PARTS).supported());
        assertEquals(RuntimeSupport.Status.MISSING_RESOURCE,state.inspect(pot,NativeDisplay.Representation.FRAMES).status());
        var start=pot.bonePose("lid");
        try(var view=state.project(pot)) {
            assertEquals(Map.of(),view.apply());
            advance(1);
            var opened=pot.bonePose("lid");
            assertNotEquals(start.local(),opened.local());
            assertEquals(4.3,pot.bonePose("contents").model().get(7),1.e-5);
            var attachment=pot.attachments().get("bowl");
            assertTrue(attachment.active());
            assertTrue(near.refs.containsValue("food"));
            assertTrue(far.refs.containsValue("food"));
            assertEquals(Map.of(),view.apply());
            assertSame(attachment,pot.attachments().get("bowl"));
            state.set("lid_open",false).set("progress",1).item("contents",null);
            assertEquals(Map.of(),view.apply());
            advance(1);
            assertEquals(start.local(),pot.bonePose("lid").local());
            assertEquals(5,pot.bonePose("contents").model().get(7),1.e-5);
            assertFalse(attachment.active());
            state.set("steaming",false);
            try(var handle=view.show(owner,a,10)) {
                assertTrue(pot.appearance(a).hiddenNodes().contains(machine.slots().get("steam").node()));
                assertTrue(pot.appearance(b).hiddenNodes().isEmpty());
            }
            assertEquals(0,pot.controller().snapshot().events());
        }
        assertTrue(pot.attachments().isEmpty());
        assertTrue(pot.controller().snapshot().tracks().stream().noneMatch(t->t.key().startsWith("modelcore:parameter/")));
        pot.remove();
        var ray=api.place(owner,new Location(world,0,0,0),"pot",DisplayAnimation.looping(0),1);
        try(var view=state.project(ray)) {
            assertEquals(RuntimeSupport.Status.APPROXIMATE,state.inspect(ray,NativeDisplay.Representation.RAY).status());
            state.set("progress",.65);
            assertTrue(view.apply().containsKey("lid_open"));
            assertEquals(.65,ray.animation().phase());
            assertEquals(machine.actions().get("fill").index(),ray.animation().animation());
        }
        ray.remove();
        tick();
        assertEquals(0,packs.virtual.size());
    }

    @Test void actorMotionAndMixedLocatorReachParts() throws Exception {
        var out=actorPack();
        var one=actor();
        var two=actor();
        var first=one.controller();
        var second=two.controller();
        var hits=new ArrayList<AnimationController.Event>();
        first.marker("attack_hit",hits::add);
        var sounds=new ArrayList<AnimationController.Event>();
        first.subscribe("sound","swing",sounds::add);
        one.host(input(1,10)); two.host(input(1,20));
        first.variables(Map.of("offset",5.));
        assertThrows(IllegalArgumentException.class,()->first.variables(Map.of("offset",2.,"stride",9.)));
        advance(5);
        assertEquals(25,head(one),1e-5);
        assertEquals(40,head(two),1e-5);
        assertEquals(.25,one.progress(),1e-9);
        assertEquals("walk",first.snapshot().states().get("locomotion"));
        assertEquals(0,one.geometry(a).level());
        assertEquals(1,one.geometry(b).level());
        assertFalse(near.poses.isEmpty());
        var before=new TreeMap<>(near.poses);
        first.trigger("attack");
        advance(3);
        one.representation(a,NativeDisplay.Representation.RAY);
        assertEquals(NativeDisplay.Representation.PARTS,one.representation(a));
        first.pause(); second.pause();
        var at=first.snapshot().seconds();
        advance(2);
        assertEquals(at,first.snapshot().seconds());
        x[1]=35; x[2]=4;
        first.variables(Map.of("offset",6.));
        advance(1);
        assertEquals(26,head(one),1e-5);
        assertEquals(40,head(two),1e-5);
        first.resume(); second.resume();
        advance(4);
        assertTrue(hits.isEmpty());
        assertEquals(1,sounds.size());
        var logical=first.snapshot();
        publish(ArtifactStore.validate(out));
        for(int i=0;i<10;i++) { tick(); one.bonePose("weapon_tip"); }
        assertEquals(logical,first.snapshot());
        advance(1);
        assertEquals(1,hits.size(),first.snapshot()::toString);
        var event=hits.getFirst();
        assertEquals(.4,event.seconds());
        assertEquals(4,event.locator().model().get(3),1e-5);
        assertEquals(1,one.geometry(a).level());
        assertEquals(0,one.geometry(b).level());
        assertNotEquals(before,near.poses);
        assertTrue(near.refs.values().stream().anyMatch(path->path.startsWith("native_lod/actor.native/")));
        assertTrue(far.refs.values().stream().anyMatch(path->path.startsWith("native_motion/actor.native/")));
        advance(2);
        assertEquals("empty",first.snapshot().states().get("action"));
        assertEquals(.75,one.progress(),1e-8);
        assertEquals(one.bonePose("left_leg"),two.bonePose("left_leg"));
        assertEquals(one.bonePose("right_leg"),two.bonePose("right_leg"));
        assertEquals(0,first.snapshot().faults(),first.snapshot()::toString);
        assertEquals(0,second.snapshot().faults());
        one.remove(); two.remove(); tick();
        assertEquals(0,packs.virtual.size());
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
        assertThrows(IllegalStateException.class,first::snapshot);
    }
    @Test void actorClockIsIndependentOfAudienceAndDisconnect() throws Exception {
        actorPack();
        for(int count:new int[]{0,1,2,10}) {
            audience.clear();
            x=new double[Math.max(count+1,3)];
            for(int i=1;i<=count;i++) {
                x[i]=i%2==0?35:4;
                audience.add(player(i));
            }
            var d=actor();
            var c=d.controller();
            var hits=new ArrayList<AnimationController.Event>();
            c.marker("attack_hit",hits::add);
            c.trigger("attack");
            advance(4);
            if(count>0) {
                var old=audience.removeFirst();
                packs.virtual.forget(old,false);
                displays.nativeDisplays.forgetViewer(old);
                audience.add(player(1));
            }
            advance(3);
            assertTrue(hits.isEmpty());
            advance(1);
            assertEquals(1,hits.size(),c.snapshot()::toString);
            d.pause(); advance(2); d.resume();
            advance(6);
            assertEquals(1,hits.size());
            assertEquals(0,c.snapshot().faults());
            d.remove(); tick();
            assertEquals(0,packs.virtual.size());
            wire.delivered.clear();
        }
    }
    @Test void actorStateInterruptAndEventSubsteps() throws Exception {
        actorPack();
        audience.clear();
        var d=actor();
        var c=d.controller();
        var hits=new ArrayList<AnimationController.Event>();
        c.marker("attack_hit",hits::add);
        for(double speed:new double[]{0,.16,.12,.09,.07}) {
            d.host(input(speed,20)); advance(1);
            assertEquals(speed==0 || speed==.07?"idle":"walk",c.snapshot().states().get("locomotion"));
        }
        c.force("locomotion","run",0);
        advance(1); assertEquals("run",c.snapshot().states().get("locomotion"));
        c.release("locomotion");
        assertEquals("idle",c.snapshot().states().get("locomotion"));
        for(String interrupt:List.of("hurt","death")) {
            c.reset(); c.trigger("attack"); advance(7);
            c.trigger(interrupt); advance(2);
            assertTrue(hits.isEmpty());
            assertEquals(interrupt.equals("death")?"dead":"hurt",
                c.snapshot().states().get(interrupt.equals("death")?"life":"action"));
        }
        c.reset(); c.speed(2); c.trigger("attack");
        advance(3); assertTrue(hits.isEmpty()); advance(1);
        assertEquals(1,hits.size());
        c.reset(); c.trigger("attack"); advance(7);
        d.move(new Location(world,2,0,0),0);
        var rotation=new org.joml.Quaternionf().rotateY((float)Math.PI/2);
        d.transform(new org.joml.Vector3f(),rotation,1,0);
        d.runtime.advance(.15,input(0,20));
        assertEquals(2,hits.size());
        var event=hits.getLast();
        assertEquals(4,event.locator().model().get(3),1e-5);
        assertEquals(2./3,event.locator().x(),1e-5);
        assertEquals(-.25,event.locator().z(),1e-5);
        assertEquals(5,d.bonePose("weapon_tip").model().get(3),1e-5);
        d.remove();
    }
    @Test void actorApiHandlesAndCallbackRetirement() throws Exception {
        actorPack();
        var d=actor();
        var c=d.controller();
        c.stopAll(0);
        var track=new AnimationController.Track("manual","attack",AnimationController.Loop.LOOP,
            AnimationController.Blend.OVERRIDE,20,"arms",1,1,0,true);
        var hits=new ArrayList<AnimationController.Event>();
        var ends=new ArrayList<AnimationController.Termination>();
        c.marker("attack_hit",hits::add);
        c.onEnd(ends::add);
        var old=c.play(track);
        assertSame(old,c.play(track,AnimationController.Replay.IGNORE));
        var live=c.play(track);
        old.close();
        assertFalse(old.active());
        assertTrue(live.active());
        live.seek(.2); live.seek(.46);
        advance(2); assertTrue(hits.isEmpty());
        live.seek(.35); live.speed(2); advance(1);
        assertEquals(1,hits.size());
        live.pause(); advance(2); live.resume();
        live.seek(.35); live.stop(.2); advance(4);
        assertEquals(1,hits.size());
        assertEquals(2,ends.size());
        c.play(track);
        var subscription=c.marker("attack_hit",event->d.remove());
        c.marker("attack_hit",event->fail("Listener after close"));
        advance(8);
        assertFalse(d.isAlive());
        subscription.close();
        assertEquals(3,ends.size());
        assertEquals(AnimationController.End.DESTROYED,ends.getLast().reason());
        assertEquals(0,displays.nativeDisplays.size());
    }
    @Test void actorMaskIsVisualAndEventPermissionIsExplicit() throws Exception {
        actorPack();
        var d=actor();
        var c=d.controller();
        c.stopAll(0);
        var hits=new ArrayList<AnimationController.Event>();
        c.marker("attack_hit",hits::add);
        for(boolean allow:List.of(false,true)) {
            var track=new AnimationController.Track("masked","attack",AnimationController.Loop.ONCE,
                AnimationController.Blend.OVERRIDE,20,"upper",1,1,0,allow);
            c.play(track);
            advance(8);
            assertEquals(allow?1:0,hits.size());
            // "upper" excludes the whole right arm. Both step and event must use the actual mixed hand.
            assertEquals(0,d.bonePose("weapon_tip").model().get(3),1e-5);
            if(allow) assertEquals(0,hits.getFirst().locator().model().get(3),1e-5);
        }
        d.remove(); tick();
    }
    @Test void actorExpressionsCacheOnlyTheirOwnNonTimeDependencies() throws Exception {
        actorPack();
        var d=actor();
        var c=d.controller();
        c.stopAll(0);
        c.play(AnimationController.Track.loop("manual","breath"));
        d.host(input(0,20)); advance(1);
        var snapshot=c.snapshot();
        assertEquals(40,head(d),1e-5);
        c.variables(Map.of("tilt",4.0));
        d.host(input(3,20)); advance(2);
        assertEquals(snapshot.expressions(),c.snapshot().expressions());
        d.host(input(3,10)); advance(1);
        assertEquals(20,head(d),1e-5);
        assertEquals(snapshot.expressions()+1,c.snapshot().expressions());
        c.variables(Map.of("offset",6.0));
        advance(2);
        assertEquals(26,head(d),1e-5);
        assertEquals(snapshot.expressions()+2,c.snapshot().expressions());
        d.host(new AnimationHost(3,0,10,0,true,false,false,false,false,0,0,false));
        advance(1);
        assertEquals(26,head(d),1e-5);
        assertEquals(1,c.snapshot().faults());
        assertTrue(c.snapshot().diagnostic().contains("head"),c.snapshot()::toString);
        d.host(input(0,20)); advance(1);
        assertEquals(46,head(d),1e-5);
        d.remove(); tick();
    }
    @Test void controllerRecoversRayAndKeepsTheOriginalLoopPhase() throws Exception {
        gallery.put("runtime_animation",map("enabled",true,"markers",map("idle",List.of(map("time",.4,"id","beat")))));
        publish(ArtifactStore.validate(compile("controller-ray",PackBuilder.Options.defaults())));
        var d=attach();
        var c=d.controller();
        var beats=new ArrayList<AnimationController.Event>();
        c.marker("beat",beats::add);
        d.representation(a,NativeDisplay.Representation.RAY);
        advance(2);
        assertEquals(NativeDisplay.Representation.RAY,d.representation(a));
        assertEquals(1,near.refs.size());
        String instance=RuntimeDiagnosis.selector(d.entityIds().getFirst());
        var alternate=displays.nativeDisplays.diagnose(a,Set.of(d.modelId()),instance);
        assertNotNull(alternate);
        assertEquals(NativeDisplay.Representation.RAY,alternate.preferred());
        assertEquals(NativeDisplay.Representation.RAY,alternate.representation());
        assertEquals(RuntimeDiagnosis.Fallback.NONE,alternate.fallback());
        assertEquals(RuntimeDiagnosis.Fact.YES,alternate.delivered());
        var overlay=c.play(AnimationController.Track.loop("overlay","walk"));
        advance(4);
        assertEquals(NativeDisplay.Representation.PARTS,d.representation(a));
        assertEquals(NativeDisplay.Representation.RAY,d.preferredRepresentation(a));
        assertTrue(near.refs.size()>1);
        var fallback=displays.nativeDisplays.diagnose(a,Set.of(d.modelId()),instance);
        assertNotNull(fallback);
        assertEquals(NativeDisplay.Representation.RAY,fallback.preferred());
        assertEquals(NativeDisplay.Representation.PARTS,fallback.representation());
        assertEquals(RuntimeDiagnosis.Fallback.DYNAMIC,fallback.fallback());
        assertEquals(RuntimeDiagnosis.Fact.YES,fallback.delivered());
        overlay.stop(.1);
        advance(3);
        assertEquals(NativeDisplay.Representation.RAY,d.representation(a));
        assertEquals(1,near.refs.size());
        assertEquals(.45,d.progress(),1e-8);
        assertEquals(1,beats.size());
        assertThrows(IllegalStateException.class,()->d.play(DisplayAnimation.looping(1)));
        d.remove(); tick();
        assertTrue(near.refs.isEmpty());
    }
    @Test void numericLoopSleepsWithoutStalingReadOnlyQueries() throws Exception {
        gallery.put("runtime_animation",map("enabled",true));
        publish(ArtifactStore.validate(compile("sleep",PackBuilder.Options.defaults())));
        audience.clear();
        var d=attach();
        var c=d.controller();
        advance(5);
        var stamp=c.snapshot();
        assertEquals(.25,d.progress(),1e-9);
        assertTrue(stamp.evaluations()<=1,stamp::toString);
        var bone=d.bonePose("body");
        assertEquals(.125,bone.local().get(7),1e-6);
        assertEquals(bone,d.bonePose("body"));
        assertEquals(stamp,c.snapshot());
        audience.add(a);
        advance(2);
        assertEquals(.35,d.progress(),1e-9);
        assertFalse(near.refs.isEmpty());
        d.remove();
    }
    @Test void actorFinishesAtSubstepAndContinuesIntoTheNextState() throws Exception {
        actorPack();
        var d=actor();
        var c=d.controller();
        c.trigger("attack");
        var hits=new ArrayList<AnimationController.Event>();
        c.marker("attack_hit",hits::add);
        assertTrue(d.runtime.advance(.7,input(1,20)));
        assertEquals(1,hits.size());
        assertEquals("empty",c.snapshot().states().get("action"));
        assertEquals(.7,d.progress(),1e-8);
        assertTrue(c.snapshot().tracks().stream().noneMatch(t->t.key().equals("action")));
        d.remove();
    }
    @Test void equivalentMaterialFollowsGeometryLockAndResetsHysteresis() throws Exception {
        var painted=new LinkedHashMap<>(gallery);
        painted.put("id","painted");
        painted.put("lighting","emissive");
        Files.writeString(project.resolve("pack/gallery.json"),json(List.of(gallery,painted)));
        Path out=project.resolve("paint");
        PackBuilder.build(project,out,PackBuilder.Options.defaults(),null);
        publish(ArtifactStore.validate(out));
        var display=attach();
        x[1]=35; x[2]=4;
        var layer=display.appearance(owner,a,2,new ViewerAppearance("painted","",null,List.of(),Map.of()));
        tick();
        assertEquals(2,display.geometry(a).level());
        display.geometryLevel(0);
        tick();
        assertEquals(ModelDisplay.Geometry.Reason.FORCED,display.geometry(a).reason());
        assertEquals(0,display.geometry(a).level());
        assertEquals(57,near.faces(out));
        assertEquals(0,display.geometry(b).level());
        x[1]=13;
        tick();
        display.geometryLevel(-1);
        tick();
        assertEquals(1,display.geometry(a).level());
        assertEquals(33,near.faces(out));
        assertEquals(ModelDisplay.Geometry.Reason.DISTANCE,display.geometry(a).reason());
        layer.close();
        display.remove();
        tick();
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
    }
    @Test void selectedMotionWithTwoClientsAndReload() throws Exception {
        var out=compile("dual",PackBuilder.Options.defaults());
        publish(ArtifactStore.validate(out));
        assertEquals(List.of("idle","walk"),last.catalog().get(0).clips());
        var display=attach();
        assertThrows(UnsupportedOperationException.class,display::controller);
        var retired=new ArrayList<NativeDisplay.Reason>();
        display.onRetire(retired::add);
        tick();
        assertEquals(3,near.refs.size());
        assertEquals(near.refs.keySet(),far.refs.keySet());
        assertEquals(near.poses,far.poses);
        assertEquals(57,near.faces(out));
        assertEquals(22,far.faces(out));
        assertTrue(near.refs.containsValue("native_motion/pilot.native/0"));
        assertTrue(far.refs.containsValue("native_lod/pilot.native/2/0"));
        var ids=display.entityIds();
        display.playAnimation("walk");
        time=5;
        display.pause();
        x[1]=35; x[2]=4;
        tick();
        assertEquals(.25,display.progress(),1e-6);
        assertEquals(22,near.faces(out));
        assertEquals(57,far.faces(out));
        assertEquals(near.poses,far.poses);
        assertEquals(1,display.geometry(a).switches());
        for(int level:new int[]{0,1,2,-1}) {
            display.geometryLevel(level);
            tick();
            assertEquals(level<0?2:level,display.geometry(a).level());
            assertEquals(level<0?0:level,display.geometry(b).level());
            assertEquals(display.geometry(a).faces(),near.faces(out));
            assertEquals(display.geometry(b).faces(),far.faces(out));
        }
        display.geometryLevel(0);
        x[1]=13; // forced 0 would normally hold up to 14 blocks
        tick();
        display.geometryLevel(-1);
        tick();
        assertEquals(33,near.faces(out));
        x[1]=35;
        x[0]=34;
        tick();
        assertEquals(57,near.faces(out));
        assertEquals(22,far.faces(out));
        assertEquals(ids,display.entityIds());
        display.representation(b,NativeDisplay.Representation.RAY);
        tick();
        assertEquals(List.of("pilot"),List.copyOf(far.refs.values()));
        assertEquals(ModelDisplay.Geometry.Reason.OTHER_REPRESENTATION,display.geometry(b).reason());
        display.setBoneOverride("arm",BoneOverride.rotate(0,1,0,1));
        tick();
        assertEquals(NativeDisplay.Representation.RAY,display.preferredRepresentation(b));
        assertEquals(NativeDisplay.Representation.PARTS,display.representation(b));
        assertEquals(22,far.faces(out));
        display.clearBoneOverrides();
        tick();
        assertEquals(List.of("pilot"),List.copyOf(far.refs.values()));
        assertEquals(.25,display.progress(),1e-6);
        display.representation(b,NativeDisplay.Representation.PARTS);
        tick();
        assertEquals(22,far.faces(out));
        assertEquals(3,displays.nativeDisplays.size());
        var other=attach();
        other.play(display.animation());
        var head=other.bonePose("head");
        var sibling=other.bonePose("arm");
        display.setBoneOverride("head",BoneOverride.rotate(0,1,0,1));
        time=10;
        tick();
        assertNotEquals(head,display.bonePose("head"));
        assertEquals(head,other.bonePose("head"));
        assertEquals(sibling,display.bonePose("arm"));
        assertEquals(sibling,other.bonePose("arm"));
        assertEquals(6,displays.nativeDisplays.size());
        var controlled=display.bonePose("head");
        publish(ArtifactStore.validate(out));
        tick();
        assertEquals(controlled,display.bonePose("head"));
        assertEquals(ids,display.entityIds());
        assertTrue(retired.isEmpty());
        display.clearBoneOverrides();
        assertEquals(head,display.bonePose("head"));
        display.setBoneOverride("arm",BoneOverride.rotate(0,1,0,1));
        assertNotEquals(other.bonePose("hand_tip"),display.bonePose("hand_tip"));
        display.visible(a,false);
        tick();
        assertEquals(3,near.refs.size());
        assertEquals(6,far.refs.size());
        display.visible(a,true);
        tick();
        assertEquals(6,near.refs.size());
        other.remove();
        gallery.put("runtime_bones",List.of("arm"));
        publish(ArtifactStore.validate(compile("changed",PackBuilder.Options.defaults())));
        tick();
        assertFalse(display.isAlive());
        display.remove();
        assertEquals(List.of(NativeDisplay.Reason.RESOURCE_CHANGED),retired);
        assertEquals(0,displays.nativeDisplays.size());
        assertEquals(0,packs.virtual.size());
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
    }

    private static PackBuilder.Options vanilla(PackTarget target) {
        return new PackBuilder.Options(2,900,java.time.Duration.ofMinutes(2),512L<<20,null,
            PackBuilder.Profile.NATIVE_ONLY,target);
    }
    @Test void idleOnlyAndNativeTargets() throws Exception {
        gallery.remove("native_variant");
        gallery.put("backend","native");
        gallery.remove("animations");
        gallery.put("native_motion",true);
        for(boolean motion:new boolean[]{true,false}) {
            if(!motion) {
                gallery.remove("runtime_bones");
                gallery.remove("runtime_locators");
                gallery.remove("native_motion");
                gallery.put("animation","static");
            }
            for(var target:List.of(PackTarget.MC_1_21_5,PackTarget.MC_1_21_11,PackTarget.MC_26_3,PackTarget.MC_26_4_1)) {
                Path out=compile("pure-"+motion+"-"+target.client(),vanilla(target));
                var build=ArtifactStore.validate(out,target);
                var row=obj(((List<?>)Json.parse(Files.readString(out.resolve("models-report.json")))).getFirst());
                var report=sub(row,"import");
                if(motion) {
                    assertEquals(List.of("idle"),report.get("selected"));
                    assertEquals(List.of("walk","attack"),report.get("skipped"));
                    assertEquals(1,integer(report.get("parsed_count")));
                    assertEquals(1,integer(report.get("bound")));
                } else assertEquals(0,integer(report.get("parsed_count")));
                assertEquals(List.of(57,33,22),build.lods().get("pilot").levels().stream().map(NativeLod.Level::faces).toList());
                assertEquals(motion,build.rigs().containsKey("pilot"));
                if(target==PackTarget.MC_26_3 && !motion) {
                    publish(build);
                    var display=api.display(owner,host.getLocation(),"pilot",ModelDisplay.Renderer.NATIVE,
                        DisplayAnimation.looping(0),1);
                    tick();
                    assertEquals(57,near.faces(out));
                    assertEquals(22,far.faces(out));
                    display.geometryLevel(1);
                    tick();
                    assertEquals(33,near.faces(out));
                    display.remove();
                    tick();
                    assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
                }
            }
        }
    }
    @Test void enclosedGeometryDoesNotLeaveAnEmptyElementOrShiftTheHead() throws Exception {
        Path file=project.resolve("pack/pilot.geo.json");
        var data=obj(Json.parse(Files.readString(file)));
        var bones=rows(obj(rows(data,"minecraft:geometry").getFirst()),"bones");
        var body=obj(bones.get(1));
        rows(body,"cubes").add(map("origin",List.of(-3,2,-1),"size",List.of(1,1,1),"uv",List.of(0,0)));
        Files.writeString(file,json(data));
        gallery.remove("native_variant");
        gallery.put("backend","native");
        gallery.put("native_motion",true);
        for(var target:List.of(PackTarget.MC_1_21_5,PackTarget.MC_26_3)) {
            var out=compile("enclosed-"+target.client(),vanilla(target));
            var build=ArtifactStore.validate(out,target);
            var row=obj(((List<?>)Json.parse(Files.readString(out.resolve("models-report.json")))).getFirst());
            var levels=rows(sub(row,"geometry_lod"),"levels");
            assertEquals(11,integer(obj(levels.getFirst()).get("cubes")));
            assertEquals(10,integer(obj(levels.getFirst()).get("exported_cubes")));
            assertEquals(List.of(57,33,22),build.lods().get("pilot").levels().stream().map(NativeLod.Level::faces).toList());
            assertEquals(3,build.rigs().get("pilot").groups());
            try(var zip=new ZipFile(out.resolve(PackBuilder.PACK).toFile())) {
                for(var entry:Collections.list(zip.entries())) {
                    if(!entry.getName().startsWith("assets/modelcore/models/item/")) continue;
                    try(var input=zip.getInputStream(entry)) {
                        var model=obj(Json.parse(new String(input.readAllBytes(),UTF_8)));
                        for(Object cube:rows(model,"elements")) assertFalse(sub(obj(cube),"faces").isEmpty());
                    }
                }
            }
        }
    }
    @Test void motionTrafficIsIndependentOfTheGeometryChoice() throws Exception {
        var out=compile("crowd",PackBuilder.Options.defaults());
        publish(ArtifactStore.validate(out));
        var crowd=new ArrayList<NativeDisplay>();
        for(int count:new int[]{1,10,25,50,100}) {
            while(crowd.size()<count) crowd.add(attach());
            for(var d:crowd) d.playAnimation("walk");
            int[] baseline=null;
            for(int level:new int[]{0,-1}) {
                for(var d:crowd) d.geometryLevel(level);
                for(int i=0;i<40;i++) { time++; tick(); }
                assertEquals(3*count,near.refs.size());
                assertEquals(3*count,far.refs.size());
                assertEquals(level==0?0:2,crowd.getFirst().geometry(b).level());
                var costs=new long[5];
                var stats=new int[4]; // near and far metadata, transform payload bytes, transport submissions
                for(int run=0;run<costs.length;run++) {
                    for(int i=0;i<160;i++) {
                        time++;
                        long start=System.nanoTime();
                        ModelCoreRuntime.tick(displays,previews,packs.virtual);
                        costs[run]+=System.nanoTime()-start;
                        for(var batch:wire.delivered.values()) stats[3]+=batch.size();
                        for(var viewer:audience) for(Object packet:wire.read(viewer)) {
                            var data=assertInstanceOf(PacketDisplaysTest.Data.class,packet);
                            int mask=data.mask();
                            assertEquals(0,mask&DisplayPackets.ITEM);
                            stats[viewer==a?0:1]++;
                            // Only float components. Exclude IDs, serializers, timing, bundles and compression.
                            stats[2]+=12*Integer.bitCount(mask&(DisplayPackets.TRANSLATION|DisplayPackets.SCALE))
                                +16*Integer.bitCount(mask&(DisplayPackets.LEFT|DisplayPackets.RIGHT));
                        }
                    }
                }
                assertTrue(stats[0]>0 && stats[1]>0 && stats[2]>0);
                if(level==0) baseline=stats;
                else assertArrayEquals(baseline,stats);
                Arrays.sort(costs);
                System.out.printf(Locale.ROOT,
                    "pilot n=%d level=%d ticks=800 near=%d far=%d transformBytes=%d sends=%d median_us/tick=%.2f%n",
                    count,level,stats[0],stats[1],stats[2],stats[3],costs[2]/160000d);
            }
        }
        crowd.forEach(NativeDisplay::remove);
        tick();
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
        assertEquals(0,displays.nativeDisplays.size());
    }

    @Test void incompatibleActionOnlyPageRetiresItsLayerWithoutDroppingTheBase() throws Exception {
        gallery.remove("animation");
        gallery.remove("native_variant");
        gallery.put("animations","all");
        gallery.put("backend","native");
        gallery.put("native_motion",true);
        gallery.put("clip_page_size",16);
        var actions=map();
        for(int i=1;i<=17;i++) actions.put(String.format(Locale.ROOT,"turn_%02d",i),map(
            "loop",true,"animation_length",1,"bones",map("body",map("position",List.of(0,i/16.,0)))));
        Path animation=project.resolve("pack/pilot.animation.json");
        Files.writeString(animation,json(map("animations",actions)));
        var opt=vanilla(PackTarget.MC_26_3);
        var initial=ArtifactStore.validate(compile("two-pages",opt));
        publish(initial);
        var display=attach();
        var low=display.appearance(owner,a,1,ViewerAppearance.action("turn_02"));
        var high=display.appearance(owner,a,5,ViewerAppearance.action("turn_17"));
        var other=display.appearance(owner,b,5,ViewerAppearance.action("turn_17"));
        tick();
        assertEquals("pilot.p2",display.appearance(a).model());
        publish(ArtifactStore.validate(project.resolve("two-pages")));
        assertTrue(high.active() && other.active());
        actions.put("turn_17",map("loop",true,"animation_length",1,
            "bones",map("body",map("position",List.of(0,3,0)))));
        Files.writeString(animation,json(map("animations",actions)));
        var next=ArtifactStore.validate(compile("changed-page",opt));
        assertEquals(initial.rigVersions().get("pilot"),next.rigVersions().get("pilot"));
        assertNotEquals(initial.rigVersions().get("pilot.p2"),next.rigVersions().get("pilot.p2"));
        publish(next);
        time++; tick();
        assertTrue(display.isAlive());
        assertTrue(low.active());
        assertFalse(high.active());
        assertFalse(other.active());
        assertEquals("turn_02",display.appearance(a).animation());
        assertEquals("turn_01",display.appearance(b).animation());
        assertTrue(near.refs.values().stream().noneMatch(id->id.contains(".p2")));
        assertTrue(far.refs.values().stream().noneMatch(id->id.contains(".p2")));
        display.remove(); time++; tick();
        assertEquals(0,displays.nativeDisplays.size());
    }

    @Test void lastActionOfEightNativePages() throws Exception {
        gallery.remove("animation");
        gallery.remove("native_variant");
        gallery.put("animations","all");
        gallery.put("backend","native");
        gallery.put("native_motion",true);
        gallery.put("clip_page_size",16);
        var clips=map();
        for(int i=1;i<=120;i++) clips.put(String.format(Locale.ROOT,"action_%03d",i),map(
            "loop",true,"animation_length",1,"bones",map("body",map("position",List.of(0,i/16.,0)))));
        Files.writeString(project.resolve("pack/pilot.animation.json"),json(map("animations",clips)));
        Path out=compile("pages",vanilla(PackTarget.MC_26_3));
        publish(ArtifactStore.validate(out));
        assertEquals(120,api.actions("pilot").size());
        assertEquals(8,api.actions("pilot.p8").size());
        var display=attach();
        var ids=display.entityIds();
        tick();
        var first=display.bonePose("arm");
        display.playAnimation("action_017");
        tick();
        assertNotEquals(first.model(),display.bonePose("arm").model());
        display.setBoneOverride("head",BoneOverride.rotate(0,1,0,1));
        display.playAnimation("ACTION_120");
        tick();
        assertEquals("pilot.p8",display.modelId());
        assertEquals(7,display.animation().animation());
        assertTrue(far.refs.containsValue("native_lod/pilot.p8/2/0"));
        assertTrue(near.refs.containsValue("native_motion/pilot.p8/0"));
        assertEquals(22,far.faces(out));
        assertEquals(1,display.boneOverrides().size());
        time=6;
        display.pause();
        time=15;
        assertEquals(.3,display.progress(),1e-6);
        assertThrows(IllegalArgumentException.class,()->display.playAnimation("action_121"));
        publish(ArtifactStore.validate(out));
        tick();
        assertEquals(.3,display.progress(),1e-6);
        assertEquals(ids,display.entityIds());
        display.resume();
        time++;
        assertEquals(.35,display.progress(),1e-6);
        display.playAnimation("action_001");
        display.clearBoneOverrides();
        tick();
        assertEquals(first,display.bonePose("arm"));
        assertEquals(ids,display.entityIds());
        assertTrue(near.refs.containsValue("native_motion/pilot/0"));
        display.remove();
        tick();
        assertTrue(near.refs.isEmpty() && far.refs.isEmpty());
        assertEquals(0,displays.nativeDisplays.size());
    }

    @Test void retargetsTwoRigsWithReferenceCorrectionAndUnmappedAttachments() throws Exception {
        var out=project.resolve("retarget-pack");
        PackBuilder.build(Path.of("examples/retargeting"),out,PackBuilder.Options.defaults(),null);
        publish(ArtifactStore.validate(out));
        var source=api.nativeSampler("walker").orElseThrow();
        var target=api.nativeSampler("longstride").orElseThrow();
        var cache=new Retargeting.Cache();
        var rest=new Retargeting.Reference(0,0);
        var axes=new BoneOverride.Rotation(0,0,0,1);
        var same=new LinkedHashMap<String,Retargeting.Joint>();
        var mapped=new LinkedHashMap<String,Retargeting.Joint>();
        for(var pair:Map.of("head","Face","arm_l","Left","arm_r","Right","leg_l","LegL","leg_r","LegR").entrySet()) {
            same.put(pair.getKey(),Retargeting.Joint.rotation(pair.getKey(),pair.getKey()));
            mapped.put(pair.getKey(),Retargeting.Joint.rotation(pair.getKey(),pair.getValue()));
        }
        same.put("root",new Retargeting.Joint("hips","hips",true,true,true,1,false,axes));
        mapped.put("root",new Retargeting.Joint("hips","Pelvis",true,false,true,1.5,false,axes));
        var first=cache.bind(source,rest,source,rest,same);
        var second=cache.bind(source,rest,target,rest,mapped);
        assertSame(second,cache.bind(source,rest,target,rest,mapped));
        assertEquals(Retargeting.Status.READY,second.status());
        var original=source.bones();
        var identity=first.cursor();
        var translated=second.cursor();
        var origin=new Location(world,0,0,0);
        try(var d=api.placeNative(owner,origin,"walker",DisplayAnimation.paused(0,0),1);
            var t=api.placeNative(owner,origin,"longstride",DisplayAnimation.paused(0,0),1)) {
            var hat=t.bonePose("Hat").local();
            var left=t.bonePose("Left").local();
            var restSource=d.bonePose("foot_l").model();
            var restTarget=t.bonePose("ShoeL").model();
            double maxError=0,maxFoot=0;
            for(int clip=0;clip<3;clip++) for(int i=0;i<=8;i++) {
                double phase=i/8.;
                original.sample(clip,phase,new double[]{1,0,0,0,0,1,0,0,0,0,1,0});
                d.setBoneOverrides(identity.sample(clip,phase));
                var changes=translated.sample(clip,phase);
                t.setBoneOverrides(changes);
                advance(1);
                for(String node:List.of("head","grip","foot_l","arm_r")) {
                    var x=original.point(node).pose().model();
                    var y=d.bonePose(node).model();
                    for(int j=0;j<12;j++) maxError=Math.max(maxError,Math.abs(x.get(j)-y.get(j)));
                }
                var shoe=t.bonePose("ShoeL").model();
                var foot=original.point("foot_l").pose().model();
                for(int j:new int[]{3,7,11}) maxFoot=Math.max(maxFoot,Math.abs(shoe.get(j)-restTarget.get(j)-1.5*(foot.get(j)-restSource.get(j))));
                if(clip==2 && i==4) {
                    var arm=t.bonePose("Left").local();
                    assertNotEquals(left,arm);
                    assertEquals(left.get(0),arm.get(0),1e-6,"bind roll retained under local X swing");
                    assertEquals(1,Math.abs(arm.get(9)),1e-6);
                }
                if(i==0) assertEquals(left.get(4),t.bonePose("Left").local().get(4),1e-6);
                for(int j=0;j<12;j++) assertEquals(hat.get(j),t.bonePose("Hat").local().get(j),1e-6);
            }
            System.out.printf(Locale.ROOT,"retarget phases=27 maxMatrixError=%.9f footReferenceErrorPx=%.9f%n",maxError,maxFoot);
            assertTrue(maxError<1e-5);
            assertTrue(maxFoot<1e-5);
            assertThrows(IllegalArgumentException.class,()->identity.sample(0,Double.NaN));
            var mirror=new Retargeting.Joint("hips","Pelvis",true,false,true,1.5,true,axes);
            var mirrored=cache.bind(source,rest,target,rest,Map.of("root",mirror)).cursor().sample(1,.5);
            assertEquals(-translated.sample(1,.5).get("bone:Pelvis").translation().x(),
                mirrored.get("bone:Pelvis").translation().x(),1e-6);
            assertNull(mirrored.get("bone:Pelvis").rotation());
        }
        mapped.put("optional",new Retargeting.Joint("extra","Left",false,true,false,1,false,axes));
        assertEquals(Retargeting.Status.PARTIAL,cache.bind(source,rest,target,rest,mapped).status());
        mapped.put("required",Retargeting.Joint.rotation("missing","Left"));
        var broken=cache.bind(source,rest,target,rest,mapped);
        assertEquals(Retargeting.Status.UNAVAILABLE,broken.status());
        assertThrows(IllegalStateException.class,broken::cursor);
        cache.clear();
    }

    @Test void nativeConstraintsSeparateViewerPosesAndRestoreCurrentMotion() throws Exception {
        var out=project.resolve("constraint-pack");
        PackBuilder.build(Path.of("examples/retargeting"),out,PackBuilder.Options.defaults(),null);
        publish(ArtifactStore.validate(out));
        try(var d=api.placeNative(owner,new Location(world,0,0,0),"walker",DisplayAnimation.looping(0),1)) {
            d.constraints(BoneConstraints.of(new BoneConstraints.Copy("arm_l","head"),
                new BoneConstraints.LookAt("head",1,0,1),
                new BoneConstraints.Limit("head",BoneSpring.Axes.all(-20),BoneSpring.Axes.all(20))));
            advance(1);
            double expected=Math.sin(Math.toRadians(20));
            assertEquals(expected,d.bonePose("arm_l").local().get(2),1e-6);
            assertThrows(IllegalArgumentException.class,()->d.constraints(BoneConstraints.of(
                new BoneConstraints.Copy("head","arm_l"),new BoneConstraints.Copy("arm_l","head"))));
            assertEquals(expected,d.bonePose("head").local().get(2),1e-6);
            var left=ViewerAppearance.pose(BoneConstraints.of(new BoneConstraints.LookAt("head",1,0,0)));
            var right=ViewerAppearance.pose(BoneConstraints.of(new BoneConstraints.LookAt("head",-1,0,0)));
            x[2]=6;
            try(var one=d.appearance(owner,a,4,left); var two=d.appearance(owner,b,4,right)) {
                advance(2);
                assertEquals(1,d.bonePose(a,"head").local().get(2),1e-6);
                assertEquals(-1,d.bonePose(b,"head").local().get(2),1e-6);
                assertEquals(expected,d.bonePose("head").local().get(2),1e-6);
                assertFalse(near.poses.isEmpty());
                assertFalse(far.poses.isEmpty());
                assertTrue(Collections.disjoint(near.poses.keySet(),far.poses.keySet()));
                try(var high=d.appearance(owner,a,8,right)) {
                    assertEquals(-1,d.bonePose(a,"head").local().get(2),1e-6);
                }
                d.setBoneOverride("arm_r",BoneOverride.rotate(0,0,1,1));
                assertEquals(1,d.bonePose(a,"arm_r").local().get(4),1e-6);
                assertEquals(1,d.bonePose(a,"head").local().get(2),1e-6);
            }
            assertEquals(expected,d.bonePose(a,"head").local().get(2),1e-6);
            assertEquals(expected,d.bonePose(b,"head").local().get(2),1e-6);
            d.constraints(BoneConstraints.NONE);
            var restored=d.bonePose("head");
            var cursor=api.nativeSampler("walker").orElseThrow().bones();
            cursor.sample(0,d.progress(),new double[]{1,0,0,0,0,1,0,0,0,0,1,0});
            assertEquals(cursor.point("head").pose().local(),restored.local());
            d.constraints(BoneConstraints.of(new BoneConstraints.LookAt("head",0,0,0)));
            assertEquals(restored.local(),d.bonePose("head").local());
            d.constraints(BoneConstraints.of(new BoneConstraints.TwoBone("arm_l","grip",3,4,0,0,false)));
            assertEquals(-1,d.bonePose("grip").local().get(0),1e-6);
            d.constraints(BoneConstraints.of(new BoneConstraints.TwoBone("arm_l","grip",3,4,3,4,false)));
            assertEquals(0,d.bonePose("grip").local().get(0),1e-6);
            assertEquals(1,d.bonePose("arm_l").local().get(0),1e-6);
            d.constraints(BoneConstraints.of(new BoneConstraints.TwoBone("arm_l","grip",3,4,60,80,true)));
            assertEquals(1,d.bonePose("grip").local().get(0),1e-6);
            assertEquals(.6,d.bonePose("arm_l").local().get(0),1e-6);
            d.constraints(BoneConstraints.of(new BoneConstraints.Limit("arm_r",
                new BoneSpring.Axes(-180,-180,170),new BoneSpring.Axes(180,180,-170))));
            assertEquals(Math.cos(Math.toRadians(170)),d.bonePose("arm_r").local().get(0),1e-6);
            var view=d.appearance(owner,a,1,left);
            var nativeGroups=displays.nativeDisplays;
            var original=nativeGroups.modules;
            var flags=EnumSet.copyOf(original.enabled());
            flags.remove(RuntimeModules.Key.POINTS);
            nativeGroups.modules=new RuntimeModules(flags);
            nativeGroups.extensions(original);
            assertFalse(view.active());
            assertThrows(UnsupportedOperationException.class,()->d.constraints(BoneConstraints.NONE));
            var disabled=nativeGroups.modules;
            nativeGroups.modules=original;
            nativeGroups.extensions(disabled);
            assertEquals(1,d.bonePose("arm_r").local().get(4),1e-6);
        }
        assertThrows(IllegalArgumentException.class,()->new BoneConstraints.TwoBone("a","b",0,2,0,0,false));
        assertThrows(IllegalArgumentException.class,()->new BoneConstraints.LookAt("a",Double.NaN,0,0));
        var wheel=new BoneConstraints.Suspension(2.5,3);
        assertEquals(0,wheel.sample(1,0,false));
        assertTrue(wheel.sample(9,.05,false)>0);
        assertEquals(-2.5,wheel.sample(-5,1e6,false));
        assertEquals(0,wheel.sample(0,.01,true));
        assertThrows(IllegalArgumentException.class,()->wheel.sample(1,Double.NaN,false));
    }

    @Test void realTrailRoverUsesAuthoredSteeringSeatAndPrivateComponents() throws Exception {
        publish(TrailRoverFixture.load(project));
        String id="trail_rover";
        var info=api.worldModel(id,ModelDisplay.Renderer.NATIVE).orElseThrow();
        var rig=api.nativeSampler(id).orElseThrow();
        int idle=info.animationIndex("idle"),left=info.animationIndex("wheel_left");
        int right=info.animationIndex("wheel_right"),door=info.animationIndex("door_left");
        var rest=new Retargeting.Reference(idle,0);
        var cache=new Retargeting.Cache();
        var steering=cache.bind(rig,rest,rig,rest,Map.of(
            "left",Retargeting.Joint.rotation("steer_l","steer_l"),
            "right",Retargeting.Joint.rotation("steer_r","steer_r"),
            "wheel",Retargeting.Joint.rotation("steering_wheel","steering_wheel"))).cursor();
        var hinge=cache.bind(rig,rest,rig,rest,Map.of(
            "door",Retargeting.Joint.rotation("door_l","door_l"))).cursor();
        x[2]=5;
        try(var d=api.placeNative(owner,new Location(world,0,0,0,180,0),id,DisplayAnimation.looping(idle),1)) {
            d.constraints(BoneConstraints.of(new BoneConstraints.Limit("steer_l",
                BoneSpring.Axes.all(-30),BoneSpring.Axes.all(30)),
                new BoneConstraints.Limit("steer_r",BoneSpring.Axes.all(-30),BoneSpring.Axes.all(30))));
            advance(2);
            var seat=d.bonePose("seat_driver");
            var edits=new LinkedHashMap<>(steering.sample(left,1));
            edits.putAll(hinge.sample(door,1));
            for(String wheel:List.of("wheel_fl","wheel_fr","wheel_rl","wheel_rr"))
                edits.put(wheel,new BoneOverride(BoneOverride.Mode.REPLACE,new BoneOverride.Translation(0,.5,0),
                    new BoneOverride.Rotation(-1,0,0,1),1.08));
            d.setBoneOverrides(edits);
            advance(2);
            double steer=d.bonePose("steer_l").local().get(2);
            double angle=d.bonePose("door_l").local().get(2);
            double column=d.bonePose("steering_wheel").local().get(4);
            assertTrue(Math.abs(steer)>.2);
            assertTrue(Math.abs(angle)>.85);
            assertTrue(Math.abs(column)>.5);
            assertEquals(-1.08,d.bonePose("wheel_fl").local().get(9),1e-5);
            d.setBoneOverrides(steering.sample(right,1));
            advance(1);
            assertTrue(steer*d.bonePose("steer_l").local().get(2)<0);
            assertTrue(column*d.bonePose("steering_wheel").local().get(4)<0);
            assertTrue(d.move(new Location(world,0,0,3,180,0),1));
            advance(2);
            assertEquals(3,d.bonePose("seat_driver").z()-seat.z(),.03);
            System.out.printf(Locale.ROOT,"trail rigParts=%d left=%.4f column=%.4f hinge=%.4f driver=[%.4f,%.4f,%.4f]%n",
                rig.parts().size(),steer,column,angle,seat.x(),seat.y(),seat.z());
            try(var l=Components.isolate(d,owner,a,10,Components.Query.tree("door_l"));
                var r=Components.isolate(d,owner,b,10,Components.Query.tree("wheel_fl"))) {
                advance(2);
                assertTrue(l.active() && r.active());
                assertTrue(d.appearance(a).hiddenNodes().contains("bone:wheel_fl"));
                assertTrue(d.appearance(b).hiddenNodes().contains("bone:door_l"));
                assertFalse(d.appearance(a).hiddenNodes().contains("bone:door_l"));
                assertFalse(d.appearance(b).hiddenNodes().contains("bone:wheel_fl"));
                long visibleA=near.poses.values().stream().filter(t->t.getScale().lengthSquared()>0).count();
                long visibleB=far.poses.values().stream().filter(t->t.getScale().lengthSquared()>0).count();
                System.out.printf("trail isolatedParts=%d/%d packetParts=%d/%d%n",visibleA,visibleB,near.poses.size(),far.poses.size());
                assertEquals(1,visibleA);
                assertEquals(1,visibleB);
                d.setBoneOverrides(hinge.sample(door,0));
                advance(2);
                assertEquals(0,d.bonePose(a,"door_l").local().get(2),1e-5);
            }
            advance(2);
            assertEquals(Set.of(),d.appearance(a).hiddenNodes());
            assertEquals(Set.of(),d.appearance(b).hiddenNodes());
            assertEquals(rig.parts().size(),near.poses.size());
        }
        advance(1);
        assertTrue(near.poses.isEmpty() && far.poses.isEmpty());
    }
}

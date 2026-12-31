package lab.modelcore;

import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import lab.modelcore.api.Binding;
import lab.modelcore.api.BindingRequest;
import lab.modelcore.api.BoneOverride;
import lab.modelcore.api.BoneSpring;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.Drivers;
import lab.modelcore.api.NativeDisplay;
import lab.modelcore.compiler.NativeRig;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import static org.junit.jupiter.api.Assertions.*;
import static lab.modelcore.api.NativeDisplay.Representation.*;

/** The real scheduler with simulated Bukkit entities. No server or network required. */
@Isolated
final class NativePlaybackTest {
    private long now;
    private int locations,writes,changed,starts,bounds,teleports,durations;
    private final YamlConfiguration config=new YamlConfiguration();
    private final Plugin plugin=proxy(Plugin.class,(p,m,a)->switch(m.getName()) {
        case "isEnabled" -> true;
        case "getConfig" -> config;
        case "getLogger" -> java.util.logging.Logger.getLogger("NativePlaybackTest");
        default -> throw new AssertionError(m);
    });
    private final NativeDisplays displays=new NativeDisplays(plugin,new PackPublisher(plugin),null);
    private final World world=proxy(World.class,(p,m,a)->switch(m.getName()) {
        case "getGameTime" -> now;
        case "isChunkLoaded" -> true;
        case "getPlayersSeeingChunk" -> this.seen;
        case "equals" -> p==a[0];
        default -> throw new AssertionError(m);
    });
    private final Player first=player(1),second=player(2);
    private Set<Player> seen=Set.of(first,second);

    private static <T> T proxy(Class<T> type,InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},handler));
    }
    private Player player(int id) {
        UUID uuid=new UUID(0,id);
        return proxy(Player.class,(p,m,a)->switch(m.getName()) {
            case "getWorld" -> world;
            case "getUniqueId" -> uuid;
            case "canSee","isOnline","isChunkSent" -> true;
            case "showEntity","hideEntity" -> null;
            case "hashCode" -> uuid.hashCode();
            case "equals" -> p==a[0];
            case "getLocation" -> {
                locations++;
                Location at=a==null?new Location(world,0,0,0):(Location)a[0];
                at.setWorld(world);
                at.setX(id);
                yield at;
            }
            default -> throw new AssertionError(m);
        });
    }
    private final class Part implements InvocationHandler {
        final UUID id=UUID.randomUUID();
        Vector3f translation=new Vector3f();
        Quaternionf rotation=new Quaternionf();
        float x,pitch;
        int ticks,teleport;
        public Object invoke(Object p,Method m,Object[] a) {
            return switch(m.getName()) {
                case "getTrackedBy" -> seen;
                case "getUniqueId" -> id;
                case "isValid" -> true;
                case "remove" -> null;
                case "getPitch" -> pitch;
                case "getInterpolationDuration" -> ticks;
                case "setInterpolationDuration" -> { ticks=(int)a[0]; yield null; }
                case "getInterpolationDelay" -> 0;
                case "setInterpolationDelay" -> { assertEquals(0,a[0]); starts++; yield null; }
                case "getTeleportDuration" -> teleport;
                case "setTeleportDuration" -> { durations++; teleport=(int)a[0]; yield null; }
                case "teleport" -> { teleports++; pitch=((Location)a[0]).getPitch(); yield true; }
                case "getViewRange" -> 1f;
                case "setViewRange","setDisplayHeight","setDisplayWidth" -> { bounds++; yield null; }
                case "setTransformation" -> {
                    // 26.3 CraftDisplay/SynchedEntityData retain a component when it
                    // changes. Mutating that instance before publication loses the update.
                    assertEquals(x,translation.x(),"published translation was mutated");
                    var transform=(Transformation)a[0];
                    rotation=transform.getLeftRotation();
                    var next=transform.getTranslation();
                    writes++;
                    if(!next.equals(translation)) { changed++; translation=next; x=next.x(); }
                    yield null;
                }
                default -> throw new AssertionError(m);
            };
        }
    }

    private static NativeRig rig() {
        var bytes=ByteBuffer.allocate(3*(8+28*4));
        for(int key=0;key<3;key++) {
            bytes.putDouble(key*.5);
            for(int group=0;group<4;group++) {
                bytes.putFloat(group<2 && key==1?1:0);
                for(int j=0;j<5;j++) bytes.putFloat(0);
                bytes.putFloat(1);
            }
        }
        String track=Base64.getEncoder().encodeToString(bytes.array());
        // The third group is stationary within every clip but has a new
        // bind-relative position when switching to the last clip.
        for(int key=0;key<3;key++) bytes.putFloat(key*(8+28*4)+8+2*28,.5f);
        String alternate=Base64.getEncoder().encodeToString(bytes.array());
        return NativeRig.read(Map.of("input_cubes",4,"animations",List.of("a","b","c"),
            "native_motion",Map.of("version",2,"parts",List.of(List.of(0),List.of(1),List.of(2),List.of(3)),
                "tracks",List.of(track,track,alternate))));
    }
    private static Object field(Object target,String name) throws Exception {
        var f=target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }
    @Test void poseFrameSharesOnlyMatchingParentsAndNeverOverwritesPublishedTransforms() {
        var frame=new lab.modelcore.render.motion.NativePoseFrame();
        var rig=rig();
        var offset=new Vector3f();
        var rotation=new Quaternionf();
        assertFalse(frame.prepare(rig,0,.5,1,offset,rotation));
        var values=frame.value(0);
        rig.pose(0,0,.5,values);
        var initial=frame.snapshot(1,offset,rotation,values,0,true);
        frame.markComplete();
        var original=new Vector3f(initial.getTranslation());
        assertTrue(frame.prepare(rig,0,.5,1,offset,rotation));
        assertSame(initial,frame.transform(0));
        var override=frame.snapshot(3,new Vector3f(9,0,0),rotation,values,0,false);
        assertNotSame(override,initial);
        assertSame(initial,frame.transform(0));
        offset.add(2,0,0);
        assertTrue(frame.prepare(rig,0,.5,1,offset,rotation));
        assertTrue(frame.complete());
        assertNull(frame.transform(0));
        var shifted=frame.snapshot(1,offset,rotation,values,0,true);
        assertEquals(new Vector3f(original).add(offset),shifted.getTranslation());
        assertEquals(original,initial.getTranslation());
        rotation.rotateY(.1f);
        assertTrue(frame.prepare(rig,0,.5,1,offset,rotation));
        assertNull(frame.transform(0));
        assertFalse(frame.prepare(rig,1,.5,1,offset,rotation));
        assertFalse(frame.complete());
        frame.clear();
        assertFalse(frame.prepare(rig,1,.5,1,offset,rotation));
    }
    private static void setField(Object target,String name,Object value) throws Exception {
        var f=target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target,value);
    }
    @SuppressWarnings("unchecked")
    private NativeDisplay create(NativeRig rig,float scale) throws Exception {
        return create(rig,scale,2);
    }
    @SuppressWarnings("unchecked")
    private NativeDisplay create(NativeRig rig,float scale,double seconds) throws Exception {
        // Skip only the spawn path, which requires a real server's item registry.
        var type=Class.forName("lab.modelcore.NativeDisplays$Group");
        var ctor=type.getDeclaredConstructors()[0];
        ctor.setAccessible(true);
        var motion=new Catalog.Motion(seconds,"loop");
        var model=new Catalog.Model("pet","Pet",null,List.of("a","b","c"),1,List.of(motion,motion,motion));
        var g=(NativeDisplay)ctor.newInstance(displays,"owner",new Location(world,0,0,0),model,
            rig,DisplayAnimation.looping(0),scale);
        ((Set<NativeDisplay>)field(displays,"groups")).add(g);
        var parts=(List<DisplayPart>)field(g,"entities");
        for(int i=0;i<rig.groups();i++) parts.add(new DisplayPart(proxy(ItemDisplay.class,new Part())));
        var reset=type.getDeclaredMethod("reset");
        reset.setAccessible(true);
        reset.invoke(g);
        return g;
    }
    private Part part(Object part) { return (Part)Proxy.getInvocationHandler(((DisplayPart)part).real); }
    private static Field server;
    @BeforeAll static void installMainThread() throws Exception {
        var field=Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        assertNull(field.get(null));
        field.set(null,proxy(Server.class,(p,m,a)->{
            if(m.getName().equals("isPrimaryThread")) return true;
            throw new AssertionError(m);
        }));
        server=field;
    }
    @AfterAll static void restoreServer() throws Exception { if(server!=null) server.set(null,null); }

    @Test void springFeedsTheRealPartAndLocatorOncePerTick(@TempDir Path dir) throws Exception {
        var rig=NativeBonePoseTest.build(dir).rigs().get("pet");
        var g=(NativeDisplays.Group)create(rig,1);
        var spring=g.spring("arm",BoneSpring.Settings.defaults());
        var tip=g.point("tip");
        spring.drive(new BoneSpring.Axes(0,90,0));
        now=1; displays.tick();
        var step=spring.state();
        assertEquals(1,step.steps());
        assertTrue(step.degrees().y()>0 && step.degrees().y()<30);
        assertTrue(tip.pose().z()<0);
        for(int i=0;i<100;i++) { displays.tick(); tip.pose(); }
        assertEquals(step,spring.state());
        for(int i=2;i<=60;i++) { now=i; displays.tick(); }
        assertTrue(spring.state().asleep());
        assertEquals(30,spring.state().degrees().y(),1e-8);
        assertEquals(-.5,tip.pose().z(),1e-8);
        assertEquals(Math.sin(Math.PI/12),part(g.entities.get(2)).rotation.y,1e-6);
        g.pause();
        spring.drive(new BoneSpring.Axes(0,-15,0));
        now++; displays.tick();
        assertEquals(30,spring.state().degrees().y(),1e-8);
        g.resume();
        now++; displays.tick();
        assertTrue(spring.state().degrees().y()<30);
        now+=500; displays.tick();
        assertEquals(0,tip.pose().z(),1e-8);
        now++; displays.tick();
        assertTrue(g.move(new Location(world,12,1,0),0));
        assertEquals(0,tip.pose().z(),1e-8);
        var replacement=g.spring("arm",BoneSpring.Settings.defaults());
        spring.close();
        assertTrue(replacement.active());
        replacement.enabled(false);
        assertFalse(g.controlled());
        replacement.close();
        assertTrue(g.springs().isEmpty());
        assertThrows(IllegalArgumentException.class,()->g.spring("tip",BoneSpring.Settings.defaults()));
        assertThrows(IllegalArgumentException.class,()->new BoneSpring.Axes(0,Double.NaN,0));
    }

    @Test void compiledSiblingPartsAndSecondDisplayStayAtBaselineWhilePaused(@TempDir Path dir) throws Exception {
        var build=NativeBonePoseTest.build(dir);
        var rig=build.rigs().get("pet");
        var a=(NativeDisplays.Group)create(rig,1);
        var b=(NativeDisplays.Group)create(rig,1);
        now=10;
        a.pause();
        b.pause();
        assertEquals(.25,a.progress(),1e-9);
        assertEquals(a.bonePose("head"),b.bonePose("head"));
        var baseline=b.bonePose("head");
        var body=a.bonePose("body");
        var arm=a.bonePose("arm");
        a.setBoneOverride("head",BoneOverride.rotate(0,1,0,1));
        assertNotEquals(baseline,a.bonePose("head"));
        assertEquals(baseline,b.bonePose("head"));
        assertEquals(body,a.bonePose("body"));
        assertEquals(arm,a.bonePose("arm"));
        var left=a.entities;
        var right=b.entities;
        for(int i:new int[]{0,2}) {
            assertEquals(part(right.get(i)).rotation,part(left.get(i)).rotation);
            assertEquals(part(right.get(i)).translation,part(left.get(i)).translation);
        }
        assertNotEquals(part(right.get(1)).rotation,part(left.get(1)).rotation);
        a.setBoneOverride("arm",BoneOverride.rotate(0,1,0,1));
        assertEquals(-1,a.bonePose("tip").z(),1e-6);
        assertEquals(0,b.bonePose("tip").z(),1e-6);
        a.clearBoneOverride("head");
        assertEquals(baseline,a.bonePose("head"));
        assertEquals(part(right.get(1)).rotation,part(left.get(1)).rotation);
        assertEquals(-1,a.bonePose("tip").z(),1e-6);
        now=90;
        assertEquals(.25,a.progress(),1e-9);
        a.resume();
        b.resume();
        now=100;
        displays.tick();
        a.clearBoneOverrides();
        assertEquals(.5,a.progress(),1e-9);
        assertEquals(b.bonePose("tip"),a.bonePose("tip"));
        assertEquals(b.bonePose("head"),a.bonePose("head"));
        assertTrue(a.boneOverrides().isEmpty());
        assertThrows(IllegalArgumentException.class,()->a.setBoneOverrides(Map.of(
            "arm",BoneOverride.rotate(0,1,0,1),"hand",BoneOverride.rotate(0,1,0,1))));
        assertTrue(a.boneOverrides().isEmpty());
        assertEquals(b.bonePose("tip"),a.bonePose("tip"));
    }

    private static final class Resource extends ItemStack {
        final String path;
        Resource(String path) { this.path=path; }
        @Override public String toString() { return path; }
        @Override public boolean equals(Object other) { return other instanceof Resource item && path.equals(item.path); }
        @Override public int hashCode() { return path.hashCode(); }
    }

    @SuppressWarnings("unchecked")
    private static void seedFrames(NativeDisplays displays,int count) throws Exception {
        // Only substitute Bukkit's item registry. NativeViews selects the frame and routes the packets.
        var cache=(Map<Object,ItemStack>)field(field(displays,"items"),"cache");
        var key=Class.forName("lab.modelcore.NativeViews$Items$Key").getDeclaredConstructors()[0];
        key.setAccessible(true);
        for(int i=0;i<count;i++)
            cache.put(key.newInstance("pet",0,i),new Resource("native_frames/pet/0@"+i));
    }

    private static List<String> spawned(List<Object> packets) {
        var created=new HashSet<Integer>();
        var result=new ArrayList<String>();
        for(var packet:packets) {
            if(packet instanceof PacketDisplaysTest.Add add) assertTrue(created.add(add.id()));
            if(packet instanceof PacketDisplaysTest.Data data && created.remove(data.id()))
                result.add(((Resource)data.state().item()).path);
        }
        assertTrue(created.isEmpty(),"every spawn needs metadata");
        return result;
    }

    @Test void namedProgressBindsAQuantizedLoopAndReleasesTheClock(@TempDir Path dir) throws Exception {
        var build=NativeBonePoseTest.build(dir);
        var wire=new PacketDisplaysTest().new Wire();
        var packs=new PackPublisher(plugin,wire,Resource::new);
        packs.metadata(build);
        var external=new ExternalDisplays(plugin,8,packs);
        var service=new ModelCoreServiceImpl(build,null,external,packs);
        var manager=external.nativeDisplays;
        seedFrames(manager,build.frames().get("pet").frameCount(0));
        var model=build.catalog().get(build.catalog().find("pet"));
        var d=manager.place("owner",plugin,new Location(world,0,0,0),model,build.rigs().get("pet"),DisplayAnimation.looping(0),1);
        var role=service.role("pet",Map.of("role","example:gauge","actions",Map.of("gauge",Map.of("clips",List.of("walk"))),
            "parameters",Map.of("progress",Map.of("type","progress","action","gauge")))).orElseThrow();
        var state=role.parametersState().set("progress",.75);
        Runnable tick=()->{ packs.virtual.begin(); external.animationSync.tick(); manager.tick(); packs.virtual.flush(); };
        try(var projection=state.projectLoop(d,service.animationSync().orElseThrow(),plugin,"meter","progress")) {
            d.representation(first,FRAMES);
            assertEquals(Map.of(),projection.apply());
            tick.run();
            assertEquals(List.of("native_frames/pet/0@15"),spawned(wire.read(first)));
            assertEquals(3,spawned(wire.read(second)).size());
            state.set("progress",.45);
            assertEquals(Map.of(),projection.apply());
            now++;tick.run();
            assertEquals(.45,d.progress(),1e-8);
            assertEquals(.45,state.frame().phase(),1e-8);
            assertTrue(wire.read(first).stream().anyMatch(p->p instanceof PacketDisplaysTest.Data data &&
                (data.mask()&DisplayPackets.ITEM)!=0 && data.state().item().toString().endsWith("@9")));
        }
        assertTrue(external.animationSync.groups(plugin).isEmpty());
        d.remove();
    }

    @Test void synchronizedFramePreferenceUsesMappedPhaseWithoutResendingAnIndex(@TempDir Path dir) throws Exception {
        var build=NativeBonePoseTest.build(dir);
        var wire=new PacketDisplaysTest().new Wire();
        var packs=new PackPublisher(plugin,wire,Resource::new);
        packs.metadata(build);
        var external=new ExternalDisplays(plugin,8,packs);
        var manager=external.nativeDisplays;
        seedFrames(manager,build.frames().get("pet").frameCount(0));
        var model=build.catalog().get(build.catalog().find("pet"));
        var d=manager.place("owner",plugin,new Location(world,0,0,0),model,build.rigs().get("pet"),DisplayAnimation.looping(0),1);
        Runnable tick=()->{ packs.virtual.begin(); external.animationSync.tick(); manager.tick(); packs.virtual.flush(); };
        d.representation(first,FRAMES);
        var binding=Binding.loop(model.clips().getFirst()).ratio(-.5);
        var plan=external.animationSync.inspect(d,binding,FRAMES);
        var feature=lab.modelcore.api.ModelCoreService.Feature.ANIMATION_SYNC;
        var approx=d.runtimeSupport(feature,FRAMES);
        assertEquals(lab.modelcore.api.RuntimeSupport.Status.APPROXIMATE,approx.status());
        assertFalse(approx.supported());
        assertTrue(d.runtimeSupport(feature,PARTS).supported());
        assertTrue(plan.supported());
        assertFalse(plan.exact());
        assertEquals(.05,plan.phaseStep(),1e-8);
        var group=external.animationSync.create(plugin,"frame",Drivers.manual(.5));
        var member=group.bind(d,binding);
        tick.run();
        assertEquals(.75,d.progress(),1e-12);
        assertEquals(FRAMES,d.representation(first));
        assertEquals(List.of("native_frames/pet/0@15"),spawned(wire.read(first)));
        assertEquals(3,spawned(wire.read(second)).size());
        group.seekCycles(.48);
        now++;tick.run();
        assertTrue(wire.read(first).isEmpty(),"same frame index");
        group.setPosition(.6);
        now++;tick.run();
        assertTrue(wire.read(first).stream().anyMatch(p->p instanceof PacketDisplaysTest.Data update &&
            (update.mask()&DisplayPackets.ITEM)!=0 && update.state().item().toString().endsWith("@14")));
        member.close();
        assertEquals(.7,d.progress(),1e-12);
        now+=200;tick.run();
        assertEquals(.7,d.progress(),1e-12);
        assertEquals(PARTS,d.representation(first));
        d.play(DisplayAnimation.looping(0));
        assertEquals(FRAMES,d.representation(first));
        group.close();d.remove();
        assertEquals(0,manager.size("owner"));
    }

    @Test void explicitPartsLayerSurvivesTheFirstFramePreference(@TempDir Path dir) throws Exception {
        var build=NativeBonePoseTest.build(dir);
        var wire=new PacketDisplaysTest().new Wire();
        var packs=new PackPublisher(plugin,wire,Resource::new);
        packs.metadata(build);
        var manager=new ExternalDisplays(plugin,8,packs).nativeDisplays;
        seedFrames(manager,build.frames().get("pet").frameCount(0));
        var model=build.catalog().get(build.catalog().find("pet"));
        var d=manager.place("owner",plugin,new Location(world,0,0,0),model,build.rigs().get("pet"),DisplayAnimation.looping(0),1);
        Runnable tick=()->{ packs.virtual.begin(); manager.tick(); packs.virtual.flush(); };
        var force=d.appearance(plugin,first,10,new lab.modelcore.api.ViewerAppearance("","",PARTS,List.of(),Map.of()));
        d.representation(first,FRAMES);
        tick.run();
        assertEquals(PARTS,d.representation(first));
        assertEquals(3,spawned(wire.read(first)).size());
        force.close(); now=10; tick.run();
        assertEquals(FRAMES,d.representation(first));
        assertEquals(List.of("native_frames/pet/0@5"),spawned(wire.read(first)));
        var changed=d.appearance(plugin,first,1,lab.modelcore.api.ViewerAppearance.action(model.clips().getFirst()));
        now++; tick.run();
        assertEquals(PARTS,d.representation(first));
        assertEquals(3,spawned(wire.read(first)).size());
        d.visible(first,false); changed.close(); wire.read(first);
        now++;tick.run();
        assertTrue(wire.read(first).isEmpty());
        d.visible(first,true);now++;tick.run();
        assertEquals(1,spawned(wire.read(first)).size());
        d.remove(); assertEquals(0,manager.size("owner"));
    }

    @Test void overridesRestoreFramesAtTheCurrentPhaseWithoutRevealingHiddenParts(@TempDir Path dir) throws Exception {
        var build=NativeBonePoseTest.build(dir);
        var wire=new PacketDisplaysTest().new Wire();
        var packs=new PackPublisher(plugin,wire,Resource::new);
        packs.metadata(build);
        var manager=new ExternalDisplays(plugin,4,packs).nativeDisplays;
        seedFrames(manager,build.frames().get("pet").frameCount(0));
        var model=build.catalog().get(build.catalog().find("pet"));
        var rig=build.rigs().get("pet");
        var g=manager.place("owner",plugin,new Location(world,0,0,0),model,rig,DisplayAnimation.looping(0),1);
        Runnable tick=()->{ packs.virtual.begin(); manager.tick(); packs.virtual.flush(); };
        var parts=java.util.stream.IntStream.range(0,rig.groups()).mapToObj(i->NativeRig.path("pet",i)).toList();
        g.setBoneOverride("head",BoneOverride.rotate(0,1,0,1));
        g.representation(first,FRAMES);
        assertEquals(4,manager.size("owner"));
        assertEquals(FRAMES,g.preferredRepresentation(first));
        assertEquals(PARTS,g.representation(first),"an override predating the first view also forces parts");
        tick.run();
        assertEquals(parts,spawned(wire.read(first)));
        assertEquals(parts,spawned(wire.read(second)));

        now=10;
        g.clearBoneOverrides();
        tick.run();
        assertEquals(FRAMES,g.representation(first));
        assertEquals(PARTS,g.representation(second));
        var restored=wire.read(first);
        assertEquals(3,assertInstanceOf(PacketDisplaysTest.Remove.class,restored.getFirst()).ids().length);
        assertEquals(List.of("native_frames/pet/0@5"),spawned(restored));
        assertTrue(spawned(wire.read(second)).isEmpty());

        g.setBoneOverride("arm",BoneOverride.rotate(0,1,0,1));
        tick.run();
        var forced=wire.read(first);
        assertEquals(1,assertInstanceOf(PacketDisplaysTest.Remove.class,forced.getFirst()).ids().length);
        assertEquals(parts,spawned(forced));
        g.pause();
        g.clearBoneOverride("arm");
        tick.run();
        assertEquals(PARTS,g.representation(first),"paused clips stay on parts");
        assertEquals(FRAMES,g.preferredRepresentation(first));
        assertTrue(spawned(wire.read(first)).isEmpty());
        g.visible(first,false);
        assertEquals(3,assertInstanceOf(PacketDisplaysTest.Remove.class,wire.read(first).getFirst()).ids().length);
        now=90;
        g.resume();
        tick.run();
        assertTrue(wire.read(first).isEmpty(),"resuming must not reveal a hidden viewer");
        now=92;
        g.visible(first,true);
        tick.run();
        assertEquals(List.of("native_frames/pet/0@6"),spawned(wire.read(first)));
        g.remove();
        assertEquals(0,manager.size("owner"));
        assertEquals(1,assertInstanceOf(PacketDisplaysTest.Remove.class,wire.read(first).getFirst()).ids().length);
        assertFalse(g.isAlive());
    }

    @SuppressWarnings("unchecked")
    @Test void lastRetirementReleasesRigSampledDuringPacketFlush() throws Exception {
        var rig=rig();
        var group=(NativeDisplays.Group)create(rig,1);
        // create() bypasses the server item registry and the initial quota reservation.
        var count=NativeDisplays.class.getDeclaredField("count");
        count.setAccessible(true);
        count.setInt(displays,rig.groups());
        ((Map<String,Integer>)field(displays,"charges")).put(group.owner,rig.groups());
        displays.tick();
        var target=group.farPose.apply(0);
        assertNotNull(target);
        assertSame(target,group.farPose.apply(0));
        var cache=field(displays,"distantFrame");
        assertSame(rig,field(cache,"rig"));
        group.remove();
        assertEquals(0,displays.size());
        assertEquals(0,displays.size(group.owner));
        assertNull(field(cache,"rig"));
        assertNull(((Transformation[])field(cache,"transforms"))[0]);
    }

    @Test void shortCyclesKeepTheirPeaks() throws Exception {
        var rig=rig();
        var g=create(rig,1,.2);
        var p=part(((List<?>)field(g,"entities")).getFirst());
        for(boolean far:new boolean[]{false,true}) {
            assertTrue(g.move(new Location(world,far?35:0,0,0),1));
            for(var speed:List.of(DisplayAnimation.Speed.NORMAL,DisplayAnimation.Speed.DOUBLE)) {
                g.play(new DisplayAnimation(0,speed,DisplayAnimation.Playback.LOOP,0));
                int peaks=0;
                float last=0;
                for(int i=0;i<40;i++) {
                    now++; displays.tick();
                    if(p.x>.999f && last<.999f) peaks++;
                    last=p.x;
                }
                assertEquals(speed==DisplayAnimation.Speed.DOUBLE?20:10,peaks,far+" "+speed);
            }
        }
        g.play(new DisplayAnimation(0,DisplayAnimation.Speed.DOUBLE,DisplayAnimation.Playback.ONCE,0));
        now++; displays.tick();
        assertEquals(1,p.x,1e-6);
        now++; displays.tick();
        assertEquals(0,p.x,1e-6);
        g.play(DisplayAnimation.looping(0));
        seen=Set.of();
        now+=3; displays.tick();
        seen=Set.of(first);
        now+=3; g.visible(first,true); displays.tick();
        assertEquals(1,p.x,1e-6);
    }

    @Test void invisibleParentIsAppliedOnWakeEvenIfPaused() throws Exception {
        var g=create(rig(),1);
        var p=part(((List<?>)field(g,"entities")).getFirst());
        seen=Set.of();
        now=2; displays.tick();
        int before=writes;
        for(int i=1;i<=20;i++) g.transform(new Vector3f(i,0,0),new Quaternionf(),1,1);
        g.pause();
        assertEquals(before,writes);
        seen=Set.of(first);
        now=30; g.visible(first,true); displays.tick();
        assertEquals(20.1f,p.x,1e-5);
        assertEquals(0,p.ticks);
    }

    private static NativeRig pulse(float end) {
        var track=ByteBuffer.allocate(5*(8+28));
        for(double t:new double[]{0,.025,.05,.5,1}) {
            track.putDouble(t).putFloat(t==.025?1:t==1?end:0);
            for(int j=0;j<5;j++) track.putFloat(0);
            track.putFloat(1);
        }
        var bytes=Base64.getEncoder().encodeToString(track.array());
        return NativeRig.read(Map.of("input_cubes",1,"animations",List.of("test"),
            "native_motion",Map.of("version",2,"parts",List.of(List.of(0)),"tracks",List.of(bytes))));
    }

    @Test void firstPeakAfterOpenLoopSeamAndWakeSurvivesLookAhead() throws Exception {
        var display=create(pulse(.5f),1,2);
        var part=part(((List<?>)field(display,"entities")).getFirst());
        for(int i=1;i<=41;i++) { now=i; displays.tick(); }
        assertEquals(1,part.x,1e-6,"peak after an open seam");
        seen=Set.of();
        now=43; displays.tick();
        seen=Set.of(first);
        now=80; display.visible(first,true); displays.tick();
        assertEquals(0,part.x,1e-6);
        now=81; displays.tick();
        assertEquals(1,part.x,1e-6,"peak after waking from sleep");
    }

    @Test void narrowNonUniformTurnSurvivesAndSmoothArcsKeepCadence() throws Exception {
        var rig=pulse(0);
        assertEquals(1,rig.sampleTicks(0,0,40,4));
        assertEquals(4,rig.sampleTicks(0,.25,40,4));
        var display=create(rig,1,2);
        var part=part(((List<?>)field(display,"entities")).getFirst());
        for(int i=0;i<3;i++) {
            // After the first cycle the interpolated target is published a tick ahead.
            float peak=part.x;
            now=i*40+1;
            displays.tick();
            assertEquals(1,Math.max(peak,part.x),1e-6);
            now++;
            displays.tick();
            assertEquals(0,part.x,1e-6);
            for(int j=3;j<=40;j++) { now++; displays.tick(); }
        }
    }

    @Test void movingCrowd() throws Exception {
        var rig=rig();
        var crowd=new NativeDisplay[100];
        for(int i=0;i<crowd.length;i++) crowd[i]=create(rig,1);
        writes=0;
        var target=new Location(world,0,0,0);
        for(int t=1;t<=400;t++) {
            now=t;
            target.setX(t*.001);
            for(var g:crowd) assertTrue(g.move(target,2));
            displays.tick();
        }
        assertEquals(160000,teleports);
        assertEquals(400,durations);
        assertEquals(0,bounds);
        assertEquals(400,locations);
        assertEquals(40000,writes);
        assertEquals(writes,changed);
        assertEquals(writes,starts);
        writes=0;
        for(var g:crowd) { g.pause(); g.resume(); g.play(DisplayAnimation.looping(1)); }
        assertEquals(200,writes,"only moving parts change on pause");
        var queue=(Queue<?>)((Map<?,?>)field(displays,"schedules")).get(world);
        assertEquals(crowd.length,queue.size());
    }

    @Test @SuppressWarnings("unchecked")
    void packetCrowdWaitsForAnActualViewerThenSpawnsAtCurrentPhase() throws Exception {
        var rig=rig();
        var wire=new PacketDisplaysTest().new Wire();
        var network=new PacketDisplays(plugin,new PackPublisher(plugin),wire);
        var groups=(Set<NativeDisplays.Group>)field(displays,"groups");
        var motion=new Catalog.Motion(2,"loop");
        var model=new Catalog.Model("pet","Pet",null,List.of("a","b","c"),1,List.of(motion,motion,motion));
        seen=Set.of();
        for(int i=0;i<100;i++) {
            var group=displays.new Group("owner",new Location(world,0,0,0),model,
                rig,DisplayAnimation.looping(0),1);
            groups.add(group);
            group.packet=network.create(group.at,(part,reason)->fail(reason.name()),group::wake);
            group.packet.motion(48,2);
            for(int index=0;index<rig.groups();index++) group.entities.add(group.packet.add(null,null));
            group.reset();
            group.packet.track();
        }
        assertEquals(0,groups.stream().flatMap(g->g.entities.stream()).filter(e->e.getTransformation()!=null).count());
        assertTrue(((Map<?,?>)field(displays,"schedules")).isEmpty());
        for(int t=1;t<=10;t++) {
            now=t;
            for(var group:groups) {
                group.move(new Location(world,t*.1,0,0),1);
                if(t==5) group.play(DisplayAnimation.looping(2));
                if(t==7) group.transform(new Vector3f(1,0,0),new Quaternionf(),1,1);
            }
            network.begin(); displays.tick(); network.flush();
        }
        assertTrue(wire.delivered.isEmpty());
        assertEquals(0,groups.stream().flatMap(g->g.entities.stream()).filter(e->e.getTransformation()!=null).count());
        now=15;
        seen=Set.of(first,second);
        network.begin(); displays.tick(); network.flush();
        for(var viewer:seen) {
            var packets=wire.read(viewer);
            assertEquals(800,packets.size());
            var transforms=Collections.newSetFromMap(new IdentityHashMap<Transformation,Boolean>());
            for(int i=0;i<packets.size();i+=8) {
                assertEquals(1,((PacketDisplaysTest.Add)packets.get(i)).at().getX());
                var active=((PacketDisplaysTest.Data)packets.get(i+1)).state();
                var stationary=((PacketDisplaysTest.Data)packets.get(i+5)).state();
                assertEquals(1.5f,active.transform().getTranslation().x(),1e-6);
                assertEquals(1.5f,stationary.transform().getTranslation().x(),1e-6);
                for(int j=1;j<8;j+=2) transforms.add(((PacketDisplaysTest.Data)packets.get(i+j)).state().transform());
            }
            assertEquals(4,transforms.size(),"synchronized initial poses share immutable transformations");
        }
        assertEquals(2,locations);
        // A partial look-ahead sample at the same phase must not lend stale stationary values
        // to a full snapshot. Clip 2 has a different stationary pose from clip 0.
        var iterator=groups.iterator();
        var firstGroup=iterator.next();
        var secondGroup=iterator.next();
        firstGroup.animation=DisplayAnimation.looping(0);
        firstGroup.draw(.25,2,false);
        secondGroup.animation=DisplayAnimation.looping(0);
        secondGroup.draw(.25,0,true);
        assertEquals(1,secondGroup.entities.get(2).getTransformation().getTranslation().x(),1e-6);
        assertEquals(1.5f,firstGroup.entities.get(2).getTransformation().getTranslation().x(),1e-6);
    }

    @Test void stationaryPartFollowsClipAndParentChanges() throws Exception {
        var rig=rig();
        assertEquals(2,displays.info(rig).movingEntities());
        var display=create(rig,1);
        var parts=(List<?>)field(display,"entities");
        var stationary=part(parts.get(2));
        writes=0;
        display.play(DisplayAnimation.looping(2));
        assertEquals(1,writes);
        assertEquals(.5f,stationary.x);
        display.transform(new Vector3f(2,0,0),new Quaternionf(),3,4);
        assertEquals(3.5f,stationary.x);
        assertEquals(4,stationary.ticks);
        int sent=writes;
        display.transform(new Vector3f(2,0,0),new Quaternionf(),3,4);
        assertEquals(sent,writes);
        now=1;
        display.transform(new Vector3f(2,0,0),new Quaternionf(),3,0);
        assertEquals(0,stationary.ticks,"an explicit snap interrupts the same parent target");
        assertEquals(3.5f,stationary.x);
        assertEquals(sent+2,writes,"only moving parts need a new target");
        display.transform(new Vector3f(2,0,0),new Quaternionf(0,1,0,0),3,4);
        assertEquals(.5f,stationary.x);
        assertEquals(4,stationary.ticks);
        display.play(DisplayAnimation.looping(0));
        assertEquals(2f,stationary.x);
        assertEquals(0,stationary.ticks);
    }

    @Test void repeatedParentSnapsKeepPlaying() throws Exception {
        var display=create(rig(),1);
        var parts=(List<?>)field(display,"entities");
        var moving=part(parts.getFirst());
        display.transform(new Vector3f(2,0,0),new Quaternionf(),1,4);
        for(int i=1;i<=5;i++) {
            now=i;
            display.transform(new Vector3f(2,0,0),new Quaternionf(),1,0);
            displays.tick();
        }
        assertEquals(2,moving.ticks);
        assertEquals(2.35f,moving.x);
    }

    @Test void wakeAtCurrentPoseAndPreserveParent() throws Exception {
        var rig=rig();
        var a=create(rig,1);
        var b=create(rig,2);
        var parts=(List<?>)field(a,"entities");
        var scaled=(List<?>)field(b,"entities");
        var firstPart=part(parts.getFirst());
        var scaledPart=part(scaled.getFirst());
        now=2; displays.tick();
        assertEquals(.2f,firstPart.x);
        assertEquals(.4f,scaledPart.x);
        seen=Set.of();
        now=4; displays.tick();
        seen=Set.of(first);
        now=8; a.visible(first,true); displays.tick();
        assertEquals(.4f,firstPart.x);
        assertEquals(0,firstPart.ticks);
        a.pause();
        a.scale(3);
        assertEquals(1.2f,firstPart.x);
        now=10; a.resume();
        assertEquals(.2,a.progress());
        assertTrue(a.move(new Location(world,1,0,2,0,10),2));
        assertTrue(bounds>0);
        assertEquals(.4f,scaledPart.x,"other instance keeps its own transform");
    }

    @Test void publicSyncApiDrivesTwoIndependentNativeDisplaysFromOneSnapshot() throws Exception {
        var a=(NativeDisplays.Group)create(rig(),1);
        var b=(NativeDisplays.Group)create(rig(),1);
        // The reflection-created fixtures skip NativeDisplays.place(), so attach
        // the real source owner that the production ownership check expects.
        setField(a,"source",plugin);
        setField(b,"source",plugin);

        var sync=new AnimationSyncImpl(displays);
        var group=sync.create(plugin,"native-runtime",Drivers.timeCyclesPerSecond(1));
        var first=group.bind(a,Binding.loop("a"));
        var second=group.bind(b,Binding.loop("a").ratio(-.5));
        writes=0;

        now=5;
        sync.tick();
        assertEquals(.25,a.progress(),1e-12);
        assertEquals(.875,b.progress(),1e-12);
        assertEquals(.25,first.phase(),1e-12);
        assertEquals(.875,second.phase(),1e-12);
        var snapshot=group.snapshot();
        assertEquals(2,snapshot.members().size());
        assertEquals(snapshot.driver().sequence(),first.sequence());
        assertEquals(first.sequence(),second.sequence());
        assertTrue(writes>0,"the synchronized snapshot must reach Native PARTS transforms");

        now=10;
        group.pause();
        sync.tick();
        assertEquals(.25,a.progress(),1e-12);
        assertEquals(.875,b.progress(),1e-12);

        group.resume();
        group.setRate(-1);
        now=20;
        sync.tick();
        assertEquals(.75,a.progress(),1e-12);
        assertEquals(.125,b.progress(),1e-12);

        group.close();
        assertTrue(a.isAlive());
        assertTrue(b.isAlive());
        assertFalse(first.active());
        assertFalse(second.active());
    }

    @Test void batchBindingValidatesBeforeChangingAnyNativeDisplay() throws Exception {
        var a=(NativeDisplays.Group)create(rig(),1);
        var b=(NativeDisplays.Group)create(rig(),1);
        setField(a,"source",plugin);
        setField(b,"source",plugin);
        var sync=new AnimationSyncImpl(displays);
        var group=sync.create(plugin,"batch-runtime",Drivers.manual());

        assertThrows(IllegalArgumentException.class,()->group.bindAll(List.of(
            new BindingRequest(a,Binding.loop("a")),
            new BindingRequest(b,Binding.loop("missing")))));
        assertTrue(group.bindings().isEmpty());
        assertEquals(0,a.progress(),1e-12);
        assertEquals(0,b.progress(),1e-12);

        var bound=group.bindAll(List.of(
            new BindingRequest(a,Binding.loop("a")),
            new BindingRequest(b,Binding.loop("a").ratio(-.5))));
        assertEquals(2,bound.size());
        assertEquals(2,group.bindings().size());
        group.close();
    }

    @Test void inspectReportsNativeCapabilityWithoutChangingTheDisplay() throws Exception {
        var display=(NativeDisplays.Group)create(rig(),1);
        setField(display,"source",plugin);
        var sync=new AnimationSyncImpl(displays);
        var supported=sync.inspect(display,Binding.loop("a"));
        assertTrue(supported.supported());
        assertEquals("a",supported.clip());
        assertEquals(2,supported.clipSeconds(),1e-12);
        assertTrue(supported.exact());
        assertEquals(0,supported.phaseStep(),1e-12);
        assertEquals(0,display.progress(),1e-12);

        var unsupported=sync.inspect(display,Binding.loop("missing"));
        assertFalse(unsupported.supported());
        assertTrue(unsupported.reason().toLowerCase(Locale.ROOT).contains("unknown"));
        assertEquals(0,display.progress(),1e-12);
    }

    @Test void directDriverControlsRefreshPublishedSnapshotWithoutSampling() throws Exception {
        var display=(NativeDisplays.Group)create(rig(),1);
        setField(display,"source",plugin);
        var calls=new int[1];
        var driver=Drivers.custom(input -> {
            calls[0]++;
            return input.previous().position()+.25;
        });
        var sync=new AnimationSyncImpl(displays);
        var group=sync.create(plugin,"direct-driver",driver);
        var binding=group.bind(display,Binding.loop("a"));
        assertEquals(0,calls[0]);

        driver.setData(Map.of("weight",2.0));
        var afterData=group.snapshot();
        assertEquals(0,calls[0],"setData must not evaluate the custom source");
        assertEquals(afterData.driver().controlVersion(),driver.snapshot().controlVersion());

        driver.replace(input -> {
            calls[0]++;
            return input.previous().position()+.5;
        });
        var afterReplace=group.snapshot();
        assertEquals(0,calls[0],"replace must not evaluate the replacement at the call site");
        assertEquals(afterReplace.driver().controlVersion(),driver.snapshot().controlVersion());

        now=1;
        sync.tick();
        assertEquals(1,calls[0]);
        assertEquals(.5,binding.localCycles(),1e-12);
        group.close();
    }

    @Test void emptySyncGroupKeepsItsLogicalClockWhenJoiningAnOlderWorld() throws Exception {
        var display=(NativeDisplays.Group)create(rig(),1);
        setField(display,"source",plugin);
        var sync=new AnimationSyncImpl(displays);
        var group=sync.create(plugin,"empty-clock",Drivers.timeCyclesPerSecond(1));

        sync.tick();
        sync.tick();
        assertEquals(.05,group.snapshot().driver().position(),1e-12);

        now=674010;
        var binding=group.bind(display,Binding.loop("a"));
        assertEquals(.05,binding.localCycles(),1e-12,
            "joining applies the current empty-group pose before the next tick");
        sync.tick();
        assertEquals(.05,binding.localCycles(),1e-12,"world age must not count as elapsed group time");
        now+=9;
        sync.tick();
        assertEquals(.5,binding.localCycles(),1e-12,"future ticks use the bound world's time deltas");
        group.close();
    }
}

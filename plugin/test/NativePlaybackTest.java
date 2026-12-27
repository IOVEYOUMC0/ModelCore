package lab.modelcore;

import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.util.*;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.NativeDisplay;
import lab.modelcore.compiler.NativeRig;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.parallel.Isolated;
import static org.junit.jupiter.api.Assertions.*;

/** The real scheduler with simulated Bukkit entities. No server or network required. */
@Isolated
final class NativePlaybackTest {
    private long now;
    private int locations,writes,changed,starts,bounds,teleports,durations;
    private final YamlConfiguration config=new YamlConfiguration();
    private final Plugin plugin=proxy(Plugin.class,(p,m,a)->switch(m.getName()) {
        case "getConfig" -> config;
        case "getLogger" -> java.util.logging.Logger.getLogger("NativePlaybackTest");
        default -> throw new AssertionError(m);
    });
    private final NativeDisplays displays=new NativeDisplays(plugin,new PackPublisher(plugin),null);
    private final World world=proxy(World.class,(p,m,a)->switch(m.getName()) {
        case "getGameTime" -> now;
        case "isChunkLoaded" -> true;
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
            case "canSee" -> true;
            case "showEntity","hideEntity" -> null;
            case "hashCode" -> uuid.hashCode();
            case "equals" -> p==a[0];
            case "getLocation" -> {
                locations++;
                Location at=(Location)a[0];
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
        float x,pitch;
        int ticks,teleport;
        public Object invoke(Object p,Method m,Object[] a) {
            return switch(m.getName()) {
                case "getTrackedBy" -> seen;
                case "getUniqueId" -> id;
                case "isValid" -> true;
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
                    var next=((Transformation)a[0]).getTranslation();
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
}

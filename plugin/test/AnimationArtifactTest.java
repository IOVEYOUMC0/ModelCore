package lab.modelcore;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import javax.imageio.ImageIO;
import lab.modelcore.api.*;
import lab.modelcore.pack.PackBuilder;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import static lab.modelcore.PacketDisplaysTest.proxy;
import static lab.modelcore.api.AnimationController.*;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

/** Every clip occupies slot zero, so the real catalog and page lookup must both work. */
@Isolated
final class AnimationArtifactTest {
    @TempDir Path project;
    private Field server;
    private long tick;
    private final World world=proxy(World.class,(p,m,a)->switch(m.getName()) {
        case "getGameTime" -> tick;
        case "getUID" -> new UUID(1,1);
        case "getName" -> "test";
        case "getPlayersSeeingChunk" -> List.of();
        case "isChunkLoaded" -> true;
        case "hashCode" -> 1;
        case "equals" -> p==a[0];
        default -> throw new AssertionError(m);
    });
    private final YamlConfiguration config=new YamlConfiguration();
    private final Plugin owner=proxy(Plugin.class,(p,m,a)->switch(m.getName()) {
        case "getConfig" -> config;
        case "isEnabled" -> true;
        case "getName" -> "AnimationTest";
        case "namespace" -> "animationtest";
        case "getLogger" -> java.util.logging.Logger.getAnonymousLogger();
        case "getServer" -> Bukkit.getServer();
        default -> throw new AssertionError(m);
    });
    private static final class Resource extends ItemStack {}
    private final PackPublisher packs=new PackPublisher(owner,new PacketDisplaysTest().new Wire(),ref->new Resource());
    private final ExternalDisplays displays=new ExternalDisplays(owner,32,packs);
    private ArtifactStore.Build active;

    @BeforeEach void install() throws Exception {
        var field=Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        assertNull(field.get(null));
        field.set(null,proxy(Server.class,(p,m,a)->switch(m.getName()) {
            case "isPrimaryThread" -> true;
            case "getMinecraftVersion" -> "26.3";
            case "getWorld" -> world;
            default -> throw new AssertionError(m);
        }));
        server=field;
        var dir=Files.createDirectory(project.resolve("models"));
        var image=new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB);
        assertTrue(ImageIO.write(image,"png",dir.resolve("signal.png").toFile()));
        Files.writeString(dir.resolve("signal.geo.json"),"""
            {"minecraft:geometry":[{"bones":[
              {"name":"root","pivot":[0,0,0],"locators":{"tip":[0,0,0]},
               "cubes":[{"origin":[-1,0,-1],"size":[2,2,2],"uv":[0,0]}]}
            ]}]}
            """);
        var clips=map("base",lift(4),"drive",lift(12),"sway",lift(20));
        Files.writeString(dir.resolve("signal.animation.json"),json(map("animations",clips)));
    }
    @AfterEach void restore() throws Exception {
        if(server!=null) server.set(null,null);
    }
    private static Map<String,Object> lift(int speed) {
        var position=map("0",List.of(0,0,0),"1",List.of(0,speed,0));
        return map("loop",true,"animation_length",1,"bones",map("root",map("position",position)));
    }
    private ArtifactStore.Build compile(String name,double time) throws Exception {
        return compile(name,time,true);
    }
    private ArtifactStore.Build compile(String name,double time,boolean runtimeEnabled) throws Exception {
        var marker=map("time",time,"id","hit","locator","tip");
        var runtime=map("enabled",true,"markers",map("drive",List.of(marker)));
        var options = new LinkedHashMap<String,Object>(map("backend","native","native_motion",true,
            "animations","all","clip_page_size",1));
        if(runtimeEnabled) options.put("runtime_animation",runtime);
        Files.writeString(project.resolve("models/signal.ui.json"),json(options));
        var out=project.resolve(name);
        PackBuilder.build(project,out,new PackBuilder.Options(1,900,Duration.ofMinutes(1),256L<<20,
            project.resolve("cache"),PackBuilder.Profile.NATIVE_ONLY),null);
        return ArtifactStore.validate(out);
    }
    private void publish(ArtifactStore.Build next) {
        packs.metadata(next);
        if(active!=null) displays.nativeDisplays.migrate(active,next);
        active=next;
    }
    private NativeDisplay place() {
        var api=new ModelCoreServiceImpl(active,null,displays,packs);
        return api.placeNative(owner,new Location(world,0,0,0),"signal",DisplayAnimation.looping(0),1);
    }
    private void advance(int steps) {
        for(int i=0;i<steps;i++) {
            tick++;
            displays.nativeDisplays.tick();
        }
    }
    private static Track track(String clip,Blend blend,int priority,double weight) {
        return new Track(clip,clip,Loop.LOOP,blend,priority,"",weight,1,0,true);
    }

    @Test void threePagesMixOnOneBoneAndItsMarkerLocatorWithoutReplacingTheDisplay() throws Exception {
        publish(compile("mix",.4));
        assertEquals(Set.of("signal","signal.p2","signal.p3"),active.rigs().keySet());
        for(String id:active.rigs().keySet()) assertEquals(1,active.rigs().get(id).runtimeAnimation().clips());
        var display=place();
        var ids=display.entityIds();
        var c=display.controller();
        c.stopAll(0);
        var hits=new ArrayList<Event>();
        c.marker("hit",hits::add);
        c.play(track("base",Blend.WEIGHTED,0,.25));
        var drive=c.play(track("drive",Blend.WEIGHTED,0,.75));
        var sway=c.play(track("sway",Blend.ADDITIVE,1,.5));
        advance(8);
        assertEquals(3,c.snapshot().tracks().size());
        // At t=.4 the weighted velocity is .25*4+.75*12=10, plus .5*20 additive.
        assertEquals(8,display.bonePose("root").model().get(7),1e-8);
        assertEquals(1,hits.size());
        assertEquals(drive.generation(),hits.getFirst().playback());
        assertEquals(8,hits.getFirst().locator().model().get(7),1e-8);
        sway.stop(0);
        advance(1);
        assertEquals(4.5,display.bonePose("root").model().get(7),1e-8);
        drive.stop(0);
        advance(1);
        assertEquals(.5,display.bonePose("root").model().get(7),1e-8);
        assertEquals(ids,display.entityIds());
        assertEquals("signal",display.modelId());
        assertEquals(0,c.snapshot().faults());
        display.remove();
        assertEquals(0,displays.nativeDisplays.controllers());
    }

    @Test void changingOnlyMarkerTimeRetiresOldVoicesAndMovesTheActualCallback() throws Exception {
        var cold=compile("cold",.4);
        publish(cold);
        var display=place();
        var controller=display.controller();
        var reasons=new ArrayList<NativeDisplay.Reason>();
        display.onRetire(reasons::add);
        var hits=new ArrayList<Event>();
        controller.marker("hit",hits::add);
        controller.play(Track.loop("base","drive"));
        advance(7);
        assertTrue(hits.isEmpty());
        var same=compile("same",.4);
        assertTrue(cold.sameArtifacts(same));
        publish(same);
        assertTrue(display.isAlive());
        advance(1);
        assertEquals(List.of(.4),hits.stream().map(Event::seconds).toList());
        assertEquals(4.8,hits.getFirst().locator().model().get(7),1e-8);

        var changed=compile("changed",.6);
        assertEquals(cold.pack(),changed.pack());
        assertFalse(cold.sameArtifacts(changed));
        publish(changed);
        assertFalse(display.isAlive());
        assertEquals(List.of(NativeDisplay.Reason.RESOURCE_CHANGED),reasons);
        assertThrows(IllegalStateException.class,controller::snapshot);
        var next=place();
        var fresh=next.controller();
        fresh.marker("hit",hits::add);
        fresh.play(Track.loop("base","drive"));
        advance(11);
        assertEquals(1,hits.size(),"the old marker must not fire on tick 8");
        advance(1);
        assertEquals(List.of(.4,.6),hits.stream().map(Event::seconds).toList());
        assertEquals(7.2,hits.getLast().locator().model().get(7),1e-8);
        advance(1);
        assertEquals(2,hits.size());
        next.remove();
        assertEquals(0,displays.nativeDisplays.controllers());
    }

    @Test void serviceEntryPublishesAnimationSyncAndPlacesRealNativeDisplays() throws Exception {
        publish(compile("service-sync",.4,false));
        var service=new ModelCoreServiceImpl(active,null,displays,packs);
        assertTrue(service.features().contains(ModelCoreService.Feature.ANIMATION_SYNC));
        var sync=service.animationSync().orElseThrow();
        var first=service.placeNative(owner,new Location(world,0,0,0),"signal",
            DisplayAnimation.looping(0),1);
        var second=service.placeNative(owner,new Location(world,2,0,0),"signal",
            DisplayAnimation.looping(0),1);
        var group=sync.create(owner,"service-sync",Drivers.timeCyclesPerSecond(1));
        group.bindAll(List.of(
            new BindingRequest(first,Binding.loop("base")),
            new BindingRequest(second,Binding.loop("base").ratio(-1))));

        tick=5;
        ModelCoreRuntime.tick(displays,null,null);
        assertEquals(.25,first.progress(),1e-12);
        assertEquals(.75,second.progress(),1e-12);
        assertEquals(2,group.snapshot().members().size());

        group.close();
        assertTrue(first.isAlive());
        assertTrue(second.isAlive());
        assertEquals(2,service.clear(owner));
        assertFalse(first.isAlive());
        assertFalse(second.isAlive());
    }
}

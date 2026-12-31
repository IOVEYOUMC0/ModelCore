package lab.modelcore;

import io.papermc.paper.threadedregions.scheduler.*;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.logging.Logger;
import lab.modelcore.api.*;
import lab.modelcore.pack.PackBuilder;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import static lab.modelcore.PacketDisplaysTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Dispatch through the public API. Each scheduler owns a disjoint set of live reads.
 * This deterministic ownership simulation does not emulate a Folia server. */
@Isolated
final class RegionalRuntimeTest {
    private static final class Resource extends ItemStack {
        final String path;
        Resource(String path) { this.path=path; }
        @Override public boolean equals(Object other) { return other instanceof Resource r && path.equals(r.path); }
        @Override public int hashCode() { return path.hashCode(); }
    }

    private Field server;
    private final YamlConfiguration config=new YamlConfiguration();
    private final Plugin plugin=proxy(Plugin.class,(p,m,a)->switch(m.getName()) {
        case "getConfig" -> config;
        case "getName" -> "Regions";
        case "namespace" -> "regions";
        case "getLogger" -> Logger.getAnonymousLogger();
        case "isEnabled" -> true;
        case "getServer" -> Bukkit.getServer();
        default -> throw new AssertionError(m);
    });
    private long time;
    private final ThreadLocal<Actor> current=new ThreadLocal<>();
    private final World world=proxy(World.class,(p,m,a)->switch(m.getName()) {
        case "getGameTime" -> { assertNotNull(current.get()); yield time; }
        case "getUID" -> new UUID(1,1);
        case "isChunkLoaded" -> {
            assertNotNull(current.get());
            assertEquals(current.get().at.getBlockX()>>4,a[0],"queried a foreign chunk");
            assertEquals(current.get().at.getBlockZ()>>4,a[1]);
            yield true;
        }
        case "equals" -> p==a[0];
        case "hashCode" -> System.identityHashCode(p);
        default -> throw new AssertionError(m);
    });
    private final Actor host=new Actor(0,0),a=new Actor(1,4),b=new Actor(2,35),anchor=new Actor(-1,512);
    private final PacketDisplaysTest.Wire wire=new PacketDisplaysTest().new Wire();
    private final PackPublisher packs=new PackPublisher(plugin,wire,Resource::new);
    private RegionalRuntime runtime;
    private ModelCoreService api;

    @SuppressWarnings("unchecked")
    private final class Actor {
        final Location at;
        final Entity entity;
        boolean reject;
        int scheduled,cancelled;
        Runnable tick,retired;

        Actor(int n,int x) {
            at=new Location(world,x,0,0);
            var id=new UUID(0,n);
            var scheduler=proxy(EntityScheduler.class,(p,m,args)->{
                assertEquals("runAtFixedRate",m.getName());
                retired=(Runnable)args[2];
                return register((Consumer<ScheduledTask>)args[1]);
            });
            entity=proxy(n>0?Player.class.asSubclass(Entity.class):Entity.class,(p,m,args)->{
                if(m.getName().equals("getScheduler")) return scheduler;
                assertSame(this,current.get(),"read outside owner: "+m);
                return switch(m.getName()) {
                    case "getUniqueId" -> id;
                    case "isOnline","isValid","isChunkSent","isOnGround" -> true;
                    case "isInsideVehicle","isSneaking" -> false;
                    case "getWorld" -> at.getWorld();
                    case "getLocation" -> {
                        if(args==null) yield at.clone();
                        var loc=(Location)args[0];
                        loc.setWorld(at.getWorld());
                        loc.setX(at.getX()); loc.setY(at.getY()); loc.setZ(at.getZ());
                        yield loc;
                    }
                    default -> throw new AssertionError(m);
                };
            });
        }
        ScheduledTask register(Consumer<ScheduledTask> run) {
            if(reject) return null;
            scheduled++;
            var task=proxy(ScheduledTask.class,(p,m,args)->{
                assertEquals("cancel",m.getName());
                cancelled++;
                return null;
            });
            tick=()->own(()->run.accept(task));
            return task;
        }
        <T> T get(Supplier<T> action) {
            assertNull(current.get());
            current.set(this);
            try { return action.get(); } finally { current.remove(); }
        }
        void own(Runnable action) { get(()->{ action.run(); return null; }); }
        Player player() { return (Player)entity; }
        void join() { own(()->packs.virtual.joined(player())); }
        List<Object> read() { return wire.read(player()); }
        void advance() { tick.run(); }
        NativeDisplay attach() {
            return get(()->(NativeDisplay)api.attach(plugin,entity,"pet",ModelDisplay.Renderer.NATIVE,
                DisplayAnimation.looping(0),1,EntityAttachment.FEET));
        }
    }

    @SuppressWarnings("unchecked")
    @BeforeEach void install(@TempDir Path dir,TestInfo info) throws Exception {
        var scheduler=proxy(RegionScheduler.class,(p,m,args)->{
            assertEquals("runAtFixedRate",m.getName());
            assertSame(world,args[1]);
            assertEquals(32,args[2]);
            return anchor.register((Consumer<ScheduledTask>)args[4]);
        });
        var field=Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        assertNull(field.get(null));
        field.set(null,proxy(Server.class,(p,m,args)->switch(m.getName()) {
            case "isPrimaryThread" -> current.get()!=null;
            case "getOnlinePlayers" -> List.of();
            case "getMinecraftVersion" -> "26.3";
            case "getRegionScheduler" -> scheduler;
            case "isOwnedByCurrentRegion" -> current.get()!=null && (args[0] instanceof Entity
                ? current.get().entity==args[0] : args[0]==current.get().at.getWorld()
                && (int)args[1]==current.get().at.getBlockX()>>4 && (int)args[2]==current.get().at.getBlockZ()>>4);
            default -> throw new AssertionError(m);
        }));
        server=field;
        boolean actor=info.getTags().contains("actor");
        ArtifactStore.Build build;
        if(actor) {
            Path out=dir.resolve("actor-output");
            PackBuilder.build(Path.of("examples/actor"),out,new PackBuilder.Options(
                1,900,Duration.ofMinutes(1),256L<<20,dir.resolve("cache")),null);
            build=ArtifactStore.validate(out);
        } else build=NativeBonePoseTest.build(dir);
        int limit=actor?build.rigs().get("actor.native").groups():6;
        config.set("api.max-displays-per-plugin",limit);
        packs.metadata(build);
        var service=new ModelCoreServiceImpl(build,null,new ExternalDisplays(plugin,limit,packs),packs);
        runtime=new RegionalRuntime(plugin,packs,service,()->wire);
        api=runtime.service;
    }
    @AfterEach void restore() throws Exception {
        try {
            if(runtime!=null) runtime.close();
            packs.virtual.close();
        } finally { if(server!=null) server.set(null,null); }
    }

    @Test void paperPreviewQueriesAreSafeOnTheRegionalOwner() {
        assertFalse(api.features().contains(ModelCoreService.Feature.PRIVATE_PREVIEW));
        assertFalse(api.features().contains(ModelCoreService.Feature.PLUGIN_RESOURCES));
        assertThrows(IllegalStateException.class,()->api.renderMode(a.player()));
        a.own(()->{
            assertEquals(ModelCoreService.MenuAvailability.DISABLED,
                api.menuAvailability(a.player(),"pet",ModelAccessProvider.ALLOW_ALL));
            assertEquals(RenderPlan.Mode.QUALITY,api.renderMode(a.player()));
            var plan=api.renderPlan(a.player(),"pet",SceneCapabilities.Target.WORLD,Components.Style.NONE);
            assertEquals(RenderPlan.Backend.UNAVAILABLE,plan.actual());
        });
    }

    @Test @Tag("actor") void actorMarkersBelongToTheHostEvenWhenViewersSampleAtDifferentRates() {
        var display=host.get(()->(NativeDisplay)api.attach(plugin,host.entity,"actor",ModelDisplay.Renderer.NATIVE,
            DisplayAnimation.looping(0),1,EntityAttachment.FEET));
        var controller=host.get(display::controller);
        var hits=new ArrayList<AnimationController.Event>();
        var sub=host.get(()->controller.marker("attack_hit",event->{
            assertSame(host,current.get());
            hits.add(event);
        }));
        assertThrows(IllegalStateException.class,sub::close);
        assertThrows(IllegalStateException.class,controller::snapshot);
        a.join(); b.join();
        for(int i=0;i<17;i++) {
            if(i==4) host.own(()->controller.trigger("attack"));
            host.at.add(.05,0,0);
            time++;
            host.advance();
            a.advance(); a.advance();
            if((i&1)==0) b.advance();
        }
        assertEquals(1,hits.size());
        assertEquals(.4,hits.getFirst().seconds());
        assertNotNull(hits.getFirst().locator());
        assertEquals("walk",host.get(()->controller.snapshot().states().get("locomotion")));
        assertTrue(a.read().stream().anyMatch(p->p instanceof Data d && d.state().item() instanceof Resource r
            && r.path.startsWith("native_motion/actor.native/")));
        assertTrue(b.read().stream().anyMatch(p->p instanceof Data d && d.state().item() instanceof Resource r
            && r.path.startsWith("native_lod/actor.native/")));
        host.own(sub::close);
        host.own(display::close);
        assertEquals(0,runtime.size());
        assertThrows(IllegalStateException.class,controller::snapshot);
    }

    @Test void ownerBoundApiAndTwoViewersFollowTheHostAcrossChunks() {
        assertFalse(api.supportsFolia());
        assertFalse(api.features().contains(ModelCoreService.Feature.ENTITY_REPLACEMENT));
        assertEquals(lab.modelcore.api.Components.Style.NONE,api.sceneCapabilities("pet",
            lab.modelcore.api.SceneCapabilities.Target.WORLD,lab.modelcore.api.PackState.LOADED,false,
            lab.modelcore.api.Components.Style.ISOLATE).actual());
        assertTrue(api.viewerBudget(a.player()).isEmpty());
        assertThrows(UnsupportedOperationException.class,()->api.bindEntity(plugin,null,"pet",null));
        assertThrows(IllegalStateException.class,()->api.attach(plugin,host.entity,"pet",ModelDisplay.Renderer.NATIVE,
            DisplayAnimation.looping(0),1,EntityAttachment.FEET));
        var display=host.attach();
        assertEquals(3,runtime.size());
        assertEquals(1,runtime.status().get("instances"));
        assertEquals(1,runtime.status().get("attached"));
        assertThrows(IllegalStateException.class,display::isAlive);
        host.own(()->{
            assertTrue(display.virtual());
            assertThrows(UnsupportedOperationException.class,()->display.onRetire(reason->fail()));
            assertFalse(display.supports(NativeDisplay.Representation.FRAMES));
            assertThrows(IllegalStateException.class,()->display.visible(a.player(),false));
        });
        a.join(); b.join();
        for(int i=0;i<2;i++) {
            time++;
            host.advance();
            assertTrue(wire.delivered.isEmpty());
            a.advance(); b.advance();
        }
        for(var viewer:List.of(a,b))
            assertEquals(3,viewer.read().stream().filter(Add.class::isInstance).count());
        var command=api.submit(display,live->{
            assertSame(host,current.get());
            live.pause();
        }).toCompletableFuture();
        assertFalse(command.isDone());
        host.at.setX(1024);
        time++;
        host.advance();
        assertTrue(command.isDone());
        assertFalse(command.isCompletedExceptionally());
        a.advance(); b.advance();
        host.advance();
        a.advance(); b.advance();
        for(var viewer:List.of(a,b))
            assertTrue(viewer.read().stream().anyMatch(p->p instanceof Add add && add.at().getX()==1024 ||
                p instanceof Jump jump && jump.at().getX()==1024));
        var replacement=new Actor(1,4);
        replacement.join();
        a.own(()->packs.virtual.quit(a.player()));
        a.advance();
        replacement.advance();
        host.advance();
        replacement.advance();
        assertEquals(1,a.cancelled);
        assertTrue(a.read().isEmpty());
        assertEquals(3,replacement.read().stream().filter(Add.class::isInstance).count());
        assertEquals(1,b.scheduled);
        host.retired.run();
        assertFalse(display.isAlive());
        assertEquals(3,runtime.size(),"retire callback only invalidates");
        runtime.sweep();
        assertEquals(0,runtime.size());
        assertEquals(1,host.cancelled);
        replacement.advance();
        assertEquals(1,replacement.read().stream().filter(Remove.class::isInstance).count());
        b.advance();
        assertEquals(0,runtime.status().get("ids"));
        assertEquals(1L,runtime.status().get("retired"));
    }

    @Test void rejectedOrRetiredHostNeverReadsAnotherRegionsEntity() {
        host.reject=true;
        assertThrows(IllegalStateException.class,host::attach);
        assertEquals(0,runtime.size());
        host.reject=false;
        var display=host.attach();
        assertTrue(host.get(display::isAlive));
        a.join();
        host.advance(); a.advance(); host.advance(); a.advance(); a.read();
        host.at.add(2,0,0);
        host.advance();
        a.advance();
        assertTrue(host.get(display::isAlive));
        assertEquals(3,a.read().stream().filter(Delta.class::isInstance).count(),"one move per Native part");
        host.retired.run();
        assertFalse(display.isAlive());
        runtime.sweep();
        assertEquals(1,host.cancelled);
        host.advance();
        a.advance();
        assertEquals(0,a.read().stream().filter(Delta.class::isInstance).count(),"late tasks cannot move the host");
    }

    @Test void refusalAndCrossWorldExitReleaseQuotaAndCancelCommands() {
        host.reject=true;
        assertThrows(IllegalStateException.class,host::attach);
        assertEquals(0,runtime.size());
        host.reject=false;
        var first=host.attach();
        var second=anchor.get(()->api.placeNative(plugin,anchor.at,"pet",DisplayAnimation.looping(0),1));
        assertEquals(6,runtime.size());
        assertThrows(IllegalStateException.class,host::attach);
        anchor.advance();
        anchor.own(()->assertThrows(UnsupportedOperationException.class,()->second.move(anchor.at.clone().add(16,0,0),0)));
        var futures=new ArrayList<CompletableFuture<Void>>();
        for(int i=0;i<64;i++) futures.add(api.submit(first,d->fail("stale mutation")).toCompletableFuture());
        assertTrue(api.submit(first,ModelDisplay::pause).toCompletableFuture().isCompletedExceptionally());
        assertEquals(64,runtime.status().get("waiting"));
        assertEquals(2L,runtime.status().get("rejected"));
        host.at.setWorld(proxy(World.class,(p,m,args)->{ throw new AssertionError(m); }));
        assertThrows(IllegalStateException.class,()->host.get(first::progress),
            "a caller on the destination owner cannot read the old world's clock before the next tick");
        host.advance();
        assertTrue(futures.stream().allMatch(Future::isCancelled));
        assertEquals(3,runtime.size());
        runtime.disabled(new PluginDisableEvent(plugin));
        assertFalse(second.isAlive());
        assertEquals(1,anchor.cancelled);
        assertEquals(0,runtime.size());
        assertTrue(api.submit(first,ModelDisplay::pause).toCompletableFuture().isCompletedExceptionally());
    }

    @Test void simultaneousRegionsCannotBothTakeTheLastReservation() throws Exception {
        var first=anchor.get(()->api.placeNative(plugin,anchor.at,"pet",DisplayAnimation.looping(0),1));
        var other=new Actor(-2,1024);
        var start=new CyclicBarrier(2);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var results=new ArrayList<Future<Boolean>>();
            for(var actor:List.of(host,other)) results.add(pool.submit(()->{
                start.await(5,TimeUnit.SECONDS);
                try { actor.attach(); return true; }
                catch(IllegalStateException exhausted) {
                    assertTrue(exhausted.getMessage().contains("budget"));
                    return false;
                }
            }));
            assertNotEquals(results.getFirst().get(10,TimeUnit.SECONDS),results.getLast().get(10,TimeUnit.SECONDS));
        }
        assertEquals(6,runtime.size());
        var chunk=proxy(org.bukkit.Chunk.class,(p,m,args)->switch(m.getName()) {
            case "getX" -> 32;
            case "getZ" -> 0;
            case "getWorld" -> world;
            default -> throw new AssertionError(m);
        });
        anchor.own(()->runtime.unload(new org.bukkit.event.world.ChunkUnloadEvent(chunk)));
        assertFalse(first.isAlive());
        assertEquals(3,runtime.size());
        assertEquals(3,api.clear(plugin));
        assertEquals(0,api.clear(plugin));
        assertEquals(0,runtime.size());
    }

    @Test void readyStateCannotBeBorrowedByAReplacementConnection() {
        packs.deploy(new PackPublisher.Delivery(UUID.randomUUID(),"revision",null));
        host.attach();
        a.join(); b.join();
        assertTrue(a.get(()->api.confirmPack(a.player(),"revision")));
        assertFalse(b.get(()->api.confirmPack(b.player(),"previous")));
        host.advance(); a.advance(); b.advance(); host.advance(); a.advance(); b.advance();
        assertEquals(3,a.read().stream().filter(Add.class::isInstance).count());
        assertTrue(b.read().isEmpty());
        var replacement=new Actor(1,4);
        replacement.join();
        replacement.advance(); host.advance(); replacement.advance();
        assertEquals(PackState.WAITING,replacement.get(()->api.packState(replacement.player())));
        assertTrue(replacement.read().isEmpty());
        a.own(()->packs.quit(new org.bukkit.event.player.PlayerQuitEvent(a.player(),
            (net.kyori.adventure.text.Component)null,org.bukkit.event.player.PlayerQuitEvent.QuitReason.DISCONNECTED)));
        assertTrue(replacement.get(()->api.confirmPack(replacement.player(),"revision")));
        replacement.advance(); host.advance(); replacement.advance();
        assertEquals(3,replacement.read().stream().filter(Add.class::isInstance).count());
    }

    @Test void staleTicksAndLateSpawnsCannotSurvivePublicationOrShutdown() {
        a.join();
        var old=host.attach();
        host.advance(); a.advance(); host.advance();
        var late=host.tick;
        runtime.publish(()->assertThrows(IllegalStateException.class,host::attach));
        late.run(); a.advance();
        assertTrue(a.read().isEmpty());
        assertEquals(0,runtime.size());
        assertFalse(old.isAlive());
        var now=host.attach();
        host.advance(); a.advance(); host.advance(); a.advance();
        assertEquals(3,a.read().stream().filter(Add.class::isInstance).count());
        runtime.close();
        host.advance(); a.advance();
        assertFalse(now.isAlive());
        assertEquals(0,runtime.size());
        assertThrows(IllegalStateException.class,api::models);
    }
}

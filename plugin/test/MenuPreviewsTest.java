package lab.modelcore;

import java.lang.reflect.Field;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.api.MenuPreview.*;
import lab.modelcore.composer.Json;
import lab.modelcore.pack.PackBuilder;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.inventory.*;
import org.bukkit.plugin.*;
import org.bukkit.scheduler.*;
import org.bukkit.event.server.PluginDisableEvent;
import lab.modelcore.pack.ResourceProject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import static lab.modelcore.PacketDisplaysTest.proxy;
import static lab.modelcore.api.ModelAccessProvider.ALLOW_ALL;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

@Isolated
class MenuPreviewsTest {
    private Field field;
    private MenuPreviews listener;
    private final List<Player> online=new ArrayList<>();
    private final ArrayDeque<Runnable> scheduled=new ArrayDeque<>();
    private final BukkitScheduler scheduler=proxy(BukkitScheduler.class,(p,m,a)->{
        if(!Set.of("runTask","runTaskLater").contains(m.getName())) throw new AssertionError(m);
        Runnable next=(Runnable)a[1];
        scheduled.add(next);
        return proxy(BukkitTask.class,(task,method,args)->{
            if(!method.getName().equals("cancel")) throw new AssertionError(method);
            scheduled.remove(next);
            return null;
        });
    });
    private final PluginManager manager=proxy(PluginManager.class,(p,m,a)->{
        if(!m.getName().equals("registerEvents")) throw new AssertionError(m);
        if(a[0] instanceof MenuPreviews menus) listener=menus;
        return null;
    });
    private final Server server=proxy(Server.class,(p,m,a)->switch(m.getName()) {
        case "isPrimaryThread" -> true;
        case "getPluginManager" -> manager;
        case "getScheduler" -> scheduler;
        case "getOnlinePlayers" -> online;
        default -> throw new AssertionError(m);
    });
    private final Plugin owner=proxy(Plugin.class,(p,m,a)->switch(m.getName()) {
        case "isEnabled" -> true;
        case "getServer" -> server;
        case "getName" -> "MenuClient";
        default -> throw new AssertionError(m);
    });
    @BeforeEach void install() throws Exception {
        var f=Bukkit.class.getDeclaredField("server");
        f.setAccessible(true);
        assertNull(f.get(null));
        f.set(null,server);
        field=f;
    }
    @AfterEach void restore() throws Exception { if(field!=null) field.set(null,null); }

    private static final class Icon extends ItemStack {
        final String name;
        Icon(String name) { this.name=name; }
        @Override public Icon clone() { return new Icon(name); }
    }
    private final class Client {
        Inventory top;
        final UUID id;
        final Player player;
        final InventoryView view;
        boolean allowed=true;
        Client(int key) {
            id=new UUID(0,key);
            player=proxy(Player.class,(p,m,a)->switch(m.getName()) {
                case "getUniqueId" -> id;
                case "isOnline" -> true;
                case "sendResourcePacks","removeResourcePacks" -> null;
                case "hasPermission" -> allowed;
                case "getOpenInventory" -> view();
                case "closeInventory" -> { change(null); yield null; }
                case "openInventory" -> { change((Inventory)a[0]); yield view(); }
                default -> throw new AssertionError(m);
            });
            view=proxy(InventoryView.class,(p,m,a)->switch(m.getName()) {
                case "getTopInventory" -> top;
                case "getPlayer" -> player;
                case "convertSlot" -> (int)a[0];
                default -> throw new AssertionError(m);
            });
        }
        InventoryView view() { return view; }
        void change(Inventory next) {
            if(top!=null) listener.closed(new InventoryCloseEvent(view));
            top=next;
        }
        Inventory chest(Render rendered) {
            var contents=new ItemStack[54];
            return proxy(Inventory.class,(p,m,a)->switch(m.getName()) {
                case "getLocation" -> null;
                case "getSize" -> 54;
                case "getViewers" -> p==top?List.of(player):List.of();
                case "getItem" -> contents[(int)a[0]];
                case "setItem" -> { contents[(int)a[0]]=(ItemStack)a[1]; yield null; }
                case "clear" -> { contents[(int)a[0]]=null; yield null; }
                default -> throw new AssertionError(m);
            });
        }
    }

    private final PackPublisher packs=new PackPublisher(owner);
    private ModelCoreService service(ArtifactStore.Build build) {
        var sessions=new PreviewSessions(owner,build.catalog(),packs,false);
        return new ModelCoreServiceImpl(build,sessions,null,packs);
    }
    private static final List<String> MODELS=List.of("post_fox","brass_skiff","tide_coffer");
    private ModelCoreService simple() {
        var metadata=new HashMap<String,ModelDetails>();
        for(String id:MODELS) metadata.put(id,new ModelDetails("native",Set.of("menu_thumbnail"),
            null,"hash","1.0",5,List.of()));
        return service(new ArtifactStore.Build(Catalog.defaults(),null,null,metadata,Map.of(),Map.of(),Map.of()));
    }

    private void press(Client client,int slot,ClickType type) {
        var event=new InventoryClickEvent(client.view,InventoryType.SlotType.CONTAINER,slot,type,InventoryAction.PICKUP_ALL);
        listener.click(event);
        assertTrue(event.isCancelled());
    }

    @Test void guardedClicksAreBoundedOrderedAndClosedOnlyOnce() {
        var api=simple();
        var a=new Client(1);
        var b=new Client(2);
        var closed=new ArrayList<String>();
        var actions=new ArrayList<Integer>();
        var guarded=api.openReadOnlyMenu(owner,a.player,new Page("post_fox"),ALLOW_ALL,a::chest,
            ReadOnlyMenu.Layout.bottomRow(),(page,slot)->{
                actions.add(slot);
                return slot==45?page.turn(15):page.zoom(1.25);
            },()->closed.add("a")).orElseThrow();
        var other=api.openReadOnlyMenu(owner,b.player,new Page("brass_skiff"),ALLOW_ALL,b::chest,
            ReadOnlyMenu.Layout.bottomRow(),(page,slot)->page,()->closed.add("b")).orElseThrow();
        var old=a.top;
        for(var type:List.of(ClickType.SHIFT_LEFT,ClickType.DOUBLE_CLICK,ClickType.RIGHT)) press(a,45,type);
        press(a,23,ClickType.LEFT);
        press(a,75,ClickType.LEFT);
        assertTrue(scheduled.isEmpty());
        press(a,45,ClickType.LEFT);
        press(a,46,ClickType.LEFT);
        assertSame(old,a.top);
        assertEquals(1,scheduled.size());
        scheduled.remove().run();
        assertNotSame(old,a.top);
        assertEquals(List.of(45,46),actions);
        assertEquals(15,guarded.page().camera().yaw());
        assertEquals(1.25,guarded.page().camera().scale());
        assertEquals(Camera.FRONT,other.page().camera());
        for(int i=0;i<34;i++) press(a,45,ClickType.LEFT);
        assertEquals(2,guarded.dropped());
        press(a,53,ClickType.LEFT);
        assertEquals(1,scheduled.size());
        scheduled.remove().run();
        assertNull(a.top);
        assertEquals(2,actions.size());
        assertFalse(guarded.update(new Page("tide_coffer")));
        guarded.close();
        assertEquals(List.of("a"),closed);
        assertTrue(other.isOpen());
        press(b,45,ClickType.LEFT);
        b.change(null);
        assertTrue(scheduled.isEmpty());
        assertFalse(other.isOpen());
        other.close();
        assertEquals(List.of("a","b"),closed);
    }

    @Test void guardedMenuReleasesAfterFailedCallbackAndRetiredPermission() {
        var a=new Client(1);
        var released=new int[1];
        var api=simple();
        var first=api.openReadOnlyMenu(owner,a.player,new Page("post_fox"),ALLOW_ALL,a::chest,
            ReadOnlyMenu.Layout.bottomRow(),(page,slot)->{ throw new IllegalStateException(); },()->released[0]++).orElseThrow();
        press(a,50,ClickType.LEFT);
        assertThrows(IllegalStateException.class,scheduled.remove()::run);
        assertFalse(first.isOpen());
        assertNull(a.top);
        var second=api.openReadOnlyMenu(owner,a.player,new Page("post_fox"),ALLOW_ALL,a::chest,
            ReadOnlyMenu.Layout.bottomRow(),(page,slot)->page.turn(10),()->released[0]++).orElseThrow();
        press(a,47,ClickType.LEFT);
        a.allowed=false;
        scheduled.remove().run();
        assertFalse(second.isOpen());
        assertEquals(2,released[0]);
        assertNull(a.top);
    }

    private Plugin sourceOwner(String name,Path dir) {
        return proxy(Plugin.class,(p,m,a)->switch(m.getName()) {
            case "getDataFolder" -> dir.toFile();
            case "getName" -> name;
            case "isEnabled" -> true;
            default -> throw new AssertionError(m);
        });
    }
    @Test void sourceOwnershipCoalescingConflictAndLatePublication(@TempDir Path dir) {
        var a=sourceOwner("alpha",dir);
        var b=sourceOwner("beta",dir);
        var withdrawn=new ArrayList<Set<String>>();
        var runs=new int[1];
        var registry=new SourceRegistry(owner,()->false,()->runs[0]++,withdrawn::add);
        var spec=ModelResources.Source.directory("alpha","res","1");
        var parent=registry.register(a,spec);
        assertSame(parent,registry.register(a,spec));
        var conflict=assertThrows(IllegalArgumentException.class,()->registry.register(b,spec));
        assertTrue(conflict.getMessage().contains("alpha") && conflict.getMessage().contains("beta"));
        var child=registry.register(b,ModelResources.Source.directory("beta","res","1").requires("alpha"));
        parent.requestBuild();
        child.requestBuild();
        assertEquals(1,scheduled.size());
        scheduled.remove().run();
        assertEquals(1,runs[0]);
        var first=registry.batch(true);
        first.content=Map.of("alpha",new ResourceProject.Content(Set.of("alpha:crusher"),Map.of("scenes/a.json","{}")),
            "beta",new ResourceProject.Content(Set.of("beta:crusher"),Map.of()));
        first.publish("v1");
        assertEquals("{}",parent.document("scenes/a.json").orElseThrow());
        assertEquals("v1",child.state().resourceVersion());
        registry.batch(true).finish("transport");
        assertEquals(ModelResources.Phase.FAILED,parent.state().phase());
        assertEquals("v1",parent.state().resourceVersion());
        var late=registry.batch(true);
        var next=registry.register(b,spec.replacing());
        assertFalse(late.current());
        late.publish("stale");
        late.finish(null);
        assertEquals(List.of(Set.of("alpha:crusher","beta:crusher")),withdrawn);
        assertEquals(ModelResources.Phase.RETIRED,parent.state().phase());
        assertTrue(parent.document("scenes/a.json").isEmpty());
        assertThrows(IllegalStateException.class,parent::requestBuild);
        parent.close();
        next.requestBuild();
        registry.disabled(new PluginDisableEvent(b));
        assertTrue(scheduled.isEmpty());
        assertTrue(registry.inputs().isEmpty());
        assertEquals(ModelResources.Phase.RETIRED,child.state().phase());
        registry.close();
        registry.close();
        assertThrows(IllegalStateException.class,()->registry.register(a,spec));
    }

    @Test void previewSpritesBelongToOneCatalogAndNeverCacheViewerColors() {
        var a=((ModelCoreServiceImpl)simple()).current();
        var b=((ModelCoreServiceImpl)simple()).current();
        var fox=a.models().get(a.index("post_fox"));
        var card=a.sprites().thumbnail(fox,1);
        assertSame(card,a.sprites().thumbnail(fox,1));
        assertNotEquals(card,a.sprites().thumbnail(fox,2));
        assertNotSame(card,b.sprites().thumbnail(fox,1));
        if(ModelImage.supported()) {
            var plain=a.sprites().sprite(fox);
            var painted=plain.color(net.kyori.adventure.text.format.NamedTextColor.RED);
            assertNotEquals(plain,painted);
            assertSame(plain,a.sprites().sprite(fox));
            assertNull(plain.color());
            assertNotSame(plain,b.sprites().sprite(fox));
        }
    }

    @Test void privateIconsAndOldCallbacksCannotLeakAcrossConnections() {
        var api=simple();
        var a=new Client(1);
        var b=new Client(2);
        var hat=new Icon("hat");
        var look=new ViewerAppearance("brass_skiff","",null,List.of(),Map.of("boots",false));
        var page=new Page("post_fox").tryOn(look,Map.of("hat",hat,"boots",new Icon("boots")));
        var one=api.openMenuPreview(owner,a.player,page,ALLOW_ALL,a::chest).orElseThrow();
        var two=api.openMenuPreview(owner,b.player,new Page("tide_coffer"),ALLOW_ALL,b::chest).orElseThrow();
        assertEquals(Mode.THUMBNAIL,one.render().portrait());
        assertEquals(Map.of("hat",45),one.render().icons());
        assertNotSame(hat,a.top.getItem(45));
        assertEquals("hat",((Icon)a.top.getItem(45)).name);
        assertNull(b.top.getItem(45));
        assertNotEquals(one.render().title(),two.render().title());
        assertTrue(api.openMenuPreview(owner,a.player,page,(player,id)->!id.equals("brass_skiff"),a::chest).isEmpty());
        assertTrue(one.isOpen());
        var stale=one;
        for(int i=0;i<12;i++) {
            var previous=one;
            one=one.turn(15).orElseThrow();
            assertNull(previous.inventory().getItem(45));
            assertTrue(previous.zoom(1.2).isEmpty());
            previous.close();
        }
        assertTrue(one.isOpen());
        one.close();
        var again=api.openMenuPreview(owner,a.player,new Page("post_fox"),ALLOW_ALL,a::chest).orElseThrow();
        assertTrue(stale.play("idle").isEmpty());
        stale.close();
        assertTrue(again.isOpen());
        assertTrue(two.isOpen());
        a.allowed=false;
        assertTrue(again.turn(30).isEmpty());
        listener.withdraw();
        assertNull(a.top);
        assertNull(b.top);
        assertFalse(two.isOpen());
    }

    @Test void sceneComponentsRoundTripPrivateMenus(@TempDir Path project) throws Exception {
        Assumptions.assumeTrue(ModelImage.supported());
        var build=TrailRoverFixture.load(project);
        var api=service(build);
        var id="trail_rover";
        var index=api.details(id).orElseThrow().components();
        var door=Components.Query.tree("rover_root/chassis/body/door_l");
        var wheel=Components.Query.tree("wheel_fl");
        assertEquals(Components.Style.OUTLINE,api.sceneCapabilities(id,SceneCapabilities.Target.MENU,
            PackState.LOADED,false,Components.Style.OUTLINE).actual());
        assertEquals(2,index.mask(door));
        var visual=new HashSet<Integer>();
        for(String part:List.of("panel","handle","glass","mirror")) {
            int mask=index.mask(Components.Query.visual(part));
            assertTrue(mask>=2048 && visual.add(mask));
            assertEquals(mask,index.mask(Components.Query.exact("@"+part)));
        }
        assertEquals(2,index.mask(Components.Query.exact("door_l")));
        assertThrows(IllegalArgumentException.class,()->index.mask(Components.Query.visual("glass").union(
            Components.Query.visual("handle"))));
        assertEquals(0,index.mask(Components.Query.visual("mirror").without("@mirror")));
        assertEquals(16,index.mask(wheel));
        assertEquals(18,index.mask(door.union(wheel).union(wheel)));
        assertTrue(index.mask(Components.Query.exact("body"))>=2048);
        var first=new Client(5); var second=new Client(6);
        var base=new Page(id).play("door_left");
        var a=base.highlight(door,Components.Style.OUTLINE);
        var b=base.highlight(wheel,Components.Style.TINT);
        var peer=api.openMenuPreview(owner,second.player,b,ALLOW_ALL,second::chest).orElseThrow();
        for(int n=0;n<100;n++) {
            var handle=api.openMenuPreview(owner,first.player,a,ALLOW_ALL,first::chest).orElseThrow();
            assertEquals(Mode.RAY,handle.render().portrait());
            assertEquals(Components.Style.OUTLINE,handle.render().actualStyle());
            assertEquals(Components.Style.TINT,peer.render().actualStyle());
            assertNotEquals(peer.render().title(),handle.render().title());
            assertSame(handle,handle.update(a).orElseThrow());
            var plain=handle.update(base).orElseThrow();
            assertNotEquals(handle.render().title(),plain.render().title());
            handle.close();
            assertTrue(plain.isOpen());
            plain.close(); plain.close();
            assertNull(first.top);
            assertTrue(peer.isOpen());
        }
        var missing=base.highlight(Components.Query.tree("missing"),Components.Style.TINT);
        var fallback=api.openMenuPreview(owner,first.player,missing,ALLOW_ALL,first::chest).orElseThrow();
        assertTrue(fallback.render().limitations().stream().anyMatch(s->s.contains("Missing")));
        assertThrows(UnsupportedOperationException.class,()->fallback.update(base.highlight(
            new Components.Highlight(Components.Query.tree("missing"),Components.Style.TINT,Components.Color.CYAN,true))));
        assertEquals(Components.Style.NONE,fallback.render().actualStyle());
        packs.costs.start(1);
        listener.sampleCosts(packs.costs);
        packs.costs.finishTick();
        assertEquals(2,packs.costs.row(new SceneCosts.Key("MenuClient",id,"ray","menu")).get(SceneCosts.Metric.INSTANCES));
        peer.close();
        assertTrue(listener.listening());
        fallback.close();
        assertFalse(listener.listening());
        for(int i=0;i<100;i++) {
            api.openMenuPreview(owner,first.player,a,ALLOW_ALL,first::chest).orElseThrow().close();
            assertFalse(listener.listening());
        }
        listener.withdraw();
        assertFalse(peer.isOpen()); assertFalse(fallback.isOpen());
    }

    @Test void independentClockedPortraitsDoNotResetPeersOrOverlap(@TempDir Path project) throws Exception {
        Assumptions.assumeTrue(ModelImage.supported());
        var directory=Path.of("examples/machine-plugin/src/main/resources").toAbsolutePath();
        var source=new ResourceProject.Input("workshop",directory,false,"modelcore",Set.of());
        var work=project.resolve("assembled");
        ResourceProject.assemble(project,work,List.of(source));
        var output=project.resolve("output");
        PackBuilder.build(work,output,PackBuilder.Options.defaults(),null);
        var build=ArtifactStore.validate(output);
        var api=service(build);
        String id="workshop:crusher";
        var model=api.model(id).orElseThrow();
        var info=api.details(id).orElseThrow();
        assertEquals("workshop__crusher",model.id());
        assertEquals("workshop__crusher.native",api.worldModel(id,ModelDisplay.Renderer.NATIVE).orElseThrow().id());
        assertTrue(info.capabilities().containsAll(Set.of("menu_clock","menu_phase","menu_viewports","component_selection")));
        assertEquals(new ModelDetails.MenuRegion(83,0,162,88),info.menuRegions().get("right"));
        var a=new Client(1);
        var clock=MenuClock.start(model.animationInfo(0).orElseThrow(),23994L);
        var left=new Page(id).play("working").viewport("left").clock(clock);
        var right=new Page(id).play("dark").viewport("right").turn(180)
            .clock(clock.rate(23996,MenuClock.Rate.BACK_HALF));
        var page=left.panels(right);
        var first=api.openMenuPreview(owner,a.player,page,ALLOW_ALL,a::chest).orElseThrow();
        assertEquals(2,first.render().activePreviews());
        assertSame(first,first.update(page).orElseThrow());
        var pause=page.clock(clock.rate(24006,MenuClock.Rate.PAUSED));
        var second=first.update(pause).orElseThrow();
        assertSame(right,second.page().panels().getFirst());
        assertNotEquals(first.render().title(),second.render().title());
        assertThrows(IllegalArgumentException.class,()->second.update(left.panels(left)));
        assertThrows(IllegalArgumentException.class,()->second.update(left.panels(right,right,right,right)));
        assertTrue(second.isOpen());
        var four=left.viewport("cell0").panels(left.viewport("cell1"),right.viewport("cell2"),right.viewport("cell3"));
        var quad=second.update(four.panel(1,right.viewport("cell2").turn(-45))).orElseThrow();
        assertEquals(4,quad.render().activePreviews());
        assertEquals(180,quad.page().panels().getLast().camera().yaw());
        var step=quad.update(left.clock(new MenuClock(40,100,.2,MenuClock.Rate.HALF,0,.75,false))).orElseThrow();
        assertTrue(step.render().limitations().contains("clock_manual_sample"));
        var aGear=step.update(left.highlight(Components.Query.exact("gear"),Components.Style.OUTLINE)).orElseThrow();
        assertEquals(Components.Style.OUTLINE,aGear.render().actualStyle());
        assertTrue(aGear.render().limitations().contains("clock_phase_6bit"));
        aGear.close();
        assertFalse(listener.listening());
    }

    @Test void viewportTitlesAndCameraRoundTrip(@TempDir Path project) throws Exception {
        Assumptions.assumeTrue(ModelImage.supported());
        var api=service(TrailRoverFixture.load(project));
        String model="trail_rover";
        assertEquals(List.of("fit","marker","accent","accent_marker","inset"),api.details(model).orElseThrow().menuViewports());
        var client=new Client(8);
        var door=Components.Query.tree("door_l");
        var base=new Page(model).viewport("fit");
        var handle=api.openMenuPreview(owner,client.player,base,ALLOW_ALL,client::chest).orElseThrow();
        var titles=new HashSet<>();
        for(int i=0;i<=7;i++) {
            handle=handle.update(base.focus(door,i/7.)).orElseThrow();
            assertEquals(Components.Style.NONE,handle.render().actualStyle());
            assertTrue(titles.add(handle.render().title()));
        }
        var off=handle.update(base.highlight(door,Components.Style.OUTLINE).viewport("accent_marker")).orElseThrow();
        assertEquals(Components.Style.OUTLINE,off.render().actualStyle());
        assertThrows(UnsupportedOperationException.class,()->off.update(off.page().focus(Components.Query.tree("wheel_fl"),1)));
        assertThrows(IllegalArgumentException.class,()->off.update(base.viewport("missing")));
        assertThrows(IllegalArgumentException.class,()->off.update(base.focus(null,1)));
        assertTrue(off.isOpen());
        off.close();
        assertFalse(listener.listening());
    }

    @Test void failedPackDismissesOnlyTheAffectedConnection() {
        var api=simple();
        var old=new Client(41);
        var a=new Client(41);
        var b=new Client(42);
        assertEquals(old.player.getUniqueId(),a.player.getUniqueId());
        assertNotSame(old.player,a.player);
        online.addAll(List.of(old.player,b.player));
        var delivery=PackPublisher.prepare(new PackPublisher.Published("1".repeat(40)),
            "http://127.0.0.1/ModelCore.zip","",false);
        packs.deploy(delivery);
        packs.status(new PlayerResourcePackStatusEvent(old.player,delivery.id(),
            PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED));
        assertTrue(packs.ready(old.player));
        online.set(0,a.player);
        packs.join(new PlayerJoinEvent(a.player,net.kyori.adventure.text.Component.empty()));
        assertFalse(packs.ready(old.player));
        assertFalse(packs.ready(a.player));
        var page=new Page("post_fox");
        assertTrue(api.openMenuPreview(owner,a.player,page,ALLOW_ALL,a::chest).isEmpty());
        for(var viewer:online) packs.status(new PlayerResourcePackStatusEvent(viewer,delivery.id(),
            PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED));
        var first=api.openMenuPreview(owner,a.player,page,ALLOW_ALL,a::chest).orElseThrow();
        var peer=api.openMenuPreview(owner,b.player,page,ALLOW_ALL,b::chest).orElseThrow();
        var unrelated=UUID.randomUUID();
        for(var event:List.of(new PlayerResourcePackStatusEvent(a.player,unrelated,
                PlayerResourcePackStatusEvent.Status.FAILED_RELOAD),
                new PlayerResourcePackStatusEvent(old.player,delivery.id(),PlayerResourcePackStatusEvent.Status.FAILED_RELOAD),
                new PlayerResourcePackStatusEvent(old.player,unrelated,PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED),
                new PlayerResourcePackStatusEvent(a.player,unrelated,PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED))) {
            packs.status(event);
            listener.packStatus(event);
            assertTrue(packs.ready(a.player));
            assertTrue(first.isOpen());
            first=first.turn(15).orElseThrow();
            assertTrue(packs.ready(b.player));
            assertTrue(peer.isOpen());
        }
        var quit=new PlayerQuitEvent(old.player,net.kyori.adventure.text.Component.empty(),
            PlayerQuitEvent.QuitReason.DISCONNECTED);
        packs.quit(quit);
        listener.quit(quit);
        assertTrue(packs.ready(a.player));
        assertTrue(first.isOpen());
        var foreign=new PlayerResourcePackStatusEvent(a.player,unrelated,PlayerResourcePackStatusEvent.Status.FAILED_DOWNLOAD);
        packs.status(foreign);
        listener.packStatus(foreign);
        var refreshed=first.update(new Page("brass_skiff")).orElseThrow();
        assertFalse(first.isOpen());
        assertTrue(refreshed.isOpen());
        assertSame(refreshed.inventory(),a.top);
        assertTrue(packs.ready(b.player));
        assertTrue(peer.isOpen());
        var failed=new PlayerResourcePackStatusEvent(a.player,delivery.id(),
            PlayerResourcePackStatusEvent.Status.FAILED_RELOAD);
        packs.status(failed);
        listener.packStatus(failed);
        assertFalse(packs.ready(a.player));
        assertFalse(refreshed.isOpen());
        assertNull(a.top);
        assertTrue(packs.ready(b.player));
        assertTrue(peer.isOpen());
        peer.close();
        assertFalse(listener.listening());
    }

    @Test void reuseAndRollbackWhileDownloadingCannotAdmitOldReceipts() {
        var a=new Client(21);
        var b=new Client(22);
        online.addAll(List.of(a.player,b.player));
        var url="http://127.0.0.1/ModelCore.zip";
        var one=new PackPublisher.Published("a".repeat(40));
        var two=new PackPublisher.Published("b".repeat(40));
        var begin=PackPublisher.prepare(one,url,"",false);
        var middle=PackPublisher.prepare(two,url,"",false);
        var end=PackPublisher.prepare(one,url,"",false);
        var versioned=PackPublisher.prepare(two,url+"?sha1={sha1}","",false);
        assertEquals("sha1="+two.hash(),versioned.request().packs().getFirst().uri().getQuery());
        assertNotEquals(begin.id(),end.id());
        packs.deploy(begin);
        packs.status(new PlayerResourcePackStatusEvent(a.player,begin.id(),PlayerResourcePackStatusEvent.Status.ACCEPTED));
        packs.deploy(end);
        assertEquals(PackState.DOWNLOADING,packs.state(a.player));
        packs.deploy(middle);
        packs.status(new PlayerResourcePackStatusEvent(a.player,middle.id(),PlayerResourcePackStatusEvent.Status.DOWNLOADED));
        packs.deploy(end);
        for(var old:List.of(begin,middle)) {
            packs.status(new PlayerResourcePackStatusEvent(a.player,old.id(),PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED));
            assertEquals(PackState.SENT,packs.state(a.player));
        }
        packs.status(new PlayerResourcePackStatusEvent(a.player,end.id(),PlayerResourcePackStatusEvent.Status.DECLINED));
        packs.status(new PlayerResourcePackStatusEvent(a.player,end.id(),PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED));
        assertEquals(PackState.DECLINED,packs.state(a.player));
        packs.status(new PlayerResourcePackStatusEvent(b.player,end.id(),PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED));
        assertTrue(packs.ready(b.player));
        packs.join(new PlayerJoinEvent(a.player,net.kyori.adventure.text.Component.empty()));
        packs.status(new PlayerResourcePackStatusEvent(a.player,end.id(),PlayerResourcePackStatusEvent.Status.FAILED_DOWNLOAD));
        assertEquals(PackState.FAILED,packs.state(a.player));
        assertTrue(packs.ready(b.player));
    }

    @Test void aPolicyClosingThePageCannotReopenIt() {
        var api=simple();
        var a=new Client(4);
        var page=new Page("post_fox");
        var session=api.openMenuPreview(owner,a.player,page,(p,id)->{
            if(a.top!=null) a.change(null);
            return true;
        },a::chest).orElseThrow();
        assertTrue(session.update(page).isEmpty());
        assertFalse(session.isOpen());
        assertNull(a.top);
        packs.waiting();
        assertTrue(api.openMenuPreview(owner,a.player,page,ALLOW_ALL,a::chest).isEmpty());
    }

    @Test void guardedIconsCannotCollectOrMergeRealItems() {
        var viewer=new Client(5);
        var page=new Page("post_fox").tryOn(ViewerAppearance.action(""),Map.of("tool",new Icon("spade")));
        var session=simple().openMenuPreview(owner,viewer.player,page,ALLOW_ALL,viewer::chest).orElseThrow();
        for(var action:List.of(InventoryAction.MOVE_TO_OTHER_INVENTORY,InventoryAction.COLLECT_TO_CURSOR,
                InventoryAction.PICKUP_ALL)) {
            int slot=action==InventoryAction.PICKUP_ALL?45:64;
            var click=new InventoryClickEvent(viewer.view,InventoryType.SlotType.CONTAINER,slot,
                action==InventoryAction.MOVE_TO_OTHER_INVENTORY?ClickType.SHIFT_LEFT:ClickType.LEFT,action);
            listener.click(click);
            assertTrue(click.isCancelled(),action::name);
        }
        session.close();
    }

    @Test void compiledWayfarersAndThreePageStrategies(@TempDir Path root) throws Exception {
        var source=Path.of("blueprints/wayfarers");
        var models=Files.createDirectories(root.resolve("blueprints"));
        for(String id:MODELS) for(String suffix:List.of(".bbmodel",".ui.json"))
            Files.copy(source.resolve(id+suffix),models.resolve(id+suffix));
        var options=new PackBuilder.Options(2,900,Duration.ofMinutes(2),384L<<20,null);
        var old=root.resolve("plain");
        PackBuilder.build(root,old,options,null);
        for(String id:MODELS) {
            var file=models.resolve(id+".ui.json");
            var config=new LinkedHashMap<>(obj(Json.parse(Files.readString(file))));
            config.put("menu_thumbnail",true);
            Files.writeString(file,json(config));
        }
        var out=root.resolve("thumbs");
        PackBuilder.build(root,out,options,null);
        var build=ArtifactStore.validate(out);
        var api=service(build);
        var viewer=new Client(9);
        long delta=Files.size(out.resolve(PackBuilder.PACK))-Files.size(old.resolve(PackBuilder.PACK));
        assertTrue(delta>0);
        assertTrue(build.details().get("post_fox").capabilities().containsAll(Set.of("menu_thumbnail","menu_phase")));
        var gallery=new Page("post_fox").gallery(Layout.LEFT,Strategy.ALL_DYNAMIC,MODELS);
        packs.preferences.select(viewer.player,RenderPlan.Mode.PERFORMANCE);
        var lean=api.openMenuPreview(owner,viewer.player,gallery,ALLOW_ALL,viewer::chest).orElseThrow();
        assertEquals(1,lean.render().activePreviews());
        packs.preferences.select(viewer.player,RenderPlan.Mode.COMPATIBILITY);
        var compatible=lean.update(gallery).orElseThrow();
        assertEquals(0,compatible.render().activePreviews());
        assertEquals(Mode.THUMBNAIL,compatible.render().portrait());
        assertTrue(compatible.render().limitations().contains("manual_compatibility_static_only"));
        assertEquals(RenderPlan.Backend.THUMBNAIL,api.renderPlan(viewer.player,"post_fox",
            SceneCapabilities.Target.MENU,Components.Style.OUTLINE).actual());
        assertEquals(RenderPlan.Backend.UNAVAILABLE,api.renderPlan(viewer.player,"post_fox",
            SceneCapabilities.Target.WORLD,Components.Style.NONE).actual());
        packs.preferences.forget(viewer.player);
        var first=api.openMenuPreview(owner,viewer.player,new Page("post_fox").play("walk"),
            ALLOW_ALL,viewer::chest).orElseThrow();
        var frozen=first.update(new ModelParameters.Frame("tide_coffer","open",.65,
            Map.of("contents",new Icon("dish")),List.of())).orElseThrow();
        assertEquals(Mode.RAY,frozen.render().portrait());
        assertEquals(.65,frozen.page().phase());
        assertEquals("dish",((Icon)viewer.top.getItem(45)).name);
        assertNotEquals(first.render().title(),frozen.render().title());
        var missing=frozen.play("unknown").orElseThrow();
        assertEquals(Mode.THUMBNAIL,missing.render().portrait());
        assertTrue(missing.render().limitations().contains("unknown_or_ambiguous_clip:unknown"));
        assertTrue(api.openMenuPreview(owner,viewer.player,new Page("post_fox.native"),ALLOW_ALL,viewer::chest)
            .orElseThrow().render().limitations().contains("ray_unavailable:post_fox.native"));
        var times=new long[Strategy.values().length][500];
        for(int i=-100;i<500;i++) for(var strategy:Strategy.values()) {
            var page=new Page("post_fox").gallery(Layout.RIGHT,strategy,MODELS);
            long start=System.nanoTime();
            var current=api.openMenuPreview(owner,viewer.player,page,ALLOW_ALL,viewer::chest).orElseThrow();
            if(i>=0) times[strategy.ordinal()][i]=System.nanoTime()-start;
            assertEquals(switch(strategy) {
                case ALL_DYNAMIC -> 4;
                case THUMBNAILS -> 0;
                case SELECTED_DYNAMIC -> 1;
            },current.render().activePreviews());
            assertFalse(current.render().cards().contains(Mode.UNAVAILABLE));
        }
        for(var strategy:Strategy.values()) {
            var data=times[strategy.ordinal()];
            Arrays.sort(data);
            System.out.printf(Locale.ROOT,"Menu %s: mock server open n=500 median=%.2f us p95=%.2f us, pack delta=%d B%n",
                strategy,data[249]/1000.,data[474]/1000.,strategy==Strategy.ALL_DYNAMIC?0:delta);
        }
        listener.retire();
    }
}

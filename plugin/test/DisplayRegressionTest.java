package lab.modelcore;

import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import lab.modelcore.PreviewViews.View;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.ModelCoreService;
import lab.modelcore.api.ModelDetails;
import lab.modelcore.api.ModelDisplay;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent.Status;
import static lab.modelcore.PacketDisplaysTest.proxy;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.DisplayPackets.*;
import static org.junit.jupiter.api.Assertions.*;

class DisplayRegressionTest {
    @TempDir Path root;
    final YamlConfiguration config=new YamlConfiguration();
    final Plugin plugin=(Plugin)Proxy.newProxyInstance(Plugin.class.getClassLoader(),new Class<?>[]{Plugin.class},
        (p,m,a)->switch(m.getName()) {
            case "getDataFolder" -> root.toFile();
            case "getConfig" -> config;
            case "getName" -> "ModelCore";
            case "namespace" -> "modelcore";
            case "getLogger" -> java.util.logging.Logger.getAnonymousLogger();
            default -> throw new AssertionError(m);
        });

    @Test void generatedCatalogCannotSkipReceiptWithExternalPackManager() throws Exception {
        Files.writeString(root.resolve("models.tsv"),"manual");
        Path generated=Files.createDirectory(root.resolve("generated"));
        Files.writeString(generated.resolve("models.tsv"),"partial");
        config.set("converter.resource-pack.url","");
        assertFalse(ModelCoreStorage.needsValidation(plugin));
        assertEquals(root.resolve("models.tsv"),ModelCoreStorage.activeCatalog(plugin));
        config.set("converter.enabled",true);
        assertTrue(ModelCoreStorage.needsValidation(plugin));
        assertThrows(java.io.IOException.class,()->ArtifactStore.validate(generated));
        assertEquals("manual",Files.readString(root.resolve("models.tsv")));
    }

    @Test void readingItemComponentsDoesNotGrantInventoryWrites() {
        config.set("display-transport","bukkit");
        var runtime=new ModelCoreRuntime(plugin);
        var items=new ItemCommand(runtime);
        var router=new ModelCoreCommand(new PreviewCommand(runtime),null,null,items);
        var permissions=new HashSet<>(Set.of(ModelCorePermissions.ITEM));
        var messages=new ArrayList<String>();
        var player=proxy(Player.class,(p,m,a)->switch(m.getName()) {
            case "hasPermission" -> permissions.contains(a[0]);
            case "sendMessage" -> {
                messages.add(((net.kyori.adventure.text.TextComponent)a[0]).content());
                yield null;
            }
            default -> throw new AssertionError("Denied commands must not reach player state: "+m);
        });
        assertEquals(List.of("component","image","ce"),items.complete(player,new String[]{""}));
        for(String mode:List.of("get","give")) {
            assertTrue(items.complete(player,new String[]{mode,""}).isEmpty());
            assertTrue(items.complete(player,new String[]{mode,"someone",""}).isEmpty());
        }
        assertTrue(router.execute(player,new String[]{"item","GET","test"}));
        assertTrue(router.execute(player,new String[]{"item","give","someone","test"}));
        assertEquals(2,messages.size());
        assertTrue(messages.stream().allMatch(s->s.contains("权限")));
        messages.clear();
        assertTrue(router.execute(player,new String[]{"help","item"}));
        assertTrue(messages.stream().anyMatch(s->s.contains("item image")));
        assertTrue(messages.stream().anyMatch(s->s.contains("item component")));
        assertTrue(messages.stream().noneMatch(s->s.contains("item get") || s.contains("item give")));
        permissions.add(ModelCorePermissions.ITEM_GET);
        assertEquals(List.of("get","component","image","ce"),items.complete(player,new String[]{""}));
        permissions.remove(ModelCorePermissions.ITEM_GET);
        permissions.add(ModelCorePermissions.ITEM_GIVE);
        assertEquals(List.of("give","component","image","ce"),items.complete(player,new String[]{""}));
        permissions.remove(ModelCorePermissions.ITEM);
        assertTrue(items.complete(player,new String[]{""}).isEmpty());
    }

    @Test void followCompletionsUseClipNamesAndRejectInvalidPairsBeforeSpawning() throws Exception {
        config.set("display-transport","bukkit");
        var runtime=new ModelCoreRuntime(plugin);
        var router=new ModelCoreCommand(null,new WorldCommand(runtime),null,null);
        var file=root.resolve("models.tsv");
        Files.writeString(file,"pet\tPet\tmodelcore:item/pet\tstill,walk,run fast\t1\t1,2,3\tloop,loop,loop\n");
        var catalog=Catalog.strict(file);
        var api=ModelCoreRuntime.class.getDeclaredField("api");
        api.setAccessible(true);
        api.set(runtime,new ModelCoreServiceImpl(ArtifactStore.Build.local(catalog),null,null,new PackPublisher(plugin)));
        var messages=new ArrayList<String>();
        var permissions=new HashSet<String>();
        UUID owner = UUID.randomUUID();
        var player=proxy(Player.class,(p,m,a)->switch(m.getName()) {
            case "getUniqueId" -> owner;
            case "hasPermission" -> permissions.contains(a[0]);
            case "sendMessage" -> {
                messages.add(((net.kyori.adventure.text.TextComponent)a[0]).content());
                yield null;
            }
            default -> throw new AssertionError(m);
        });
        assertTrue(router.complete(player,new String[]{"world","f"}).isEmpty());
        assertTrue(router.execute(player,new String[]{"world","follow","pet"}));
        assertTrue(messages.getLast().contains("权限"));
        permissions.add(ModelCorePermissions.WORLD);
        assertEquals(List.of("follow"),router.complete(player,new String[]{"world","f"}));
        assertEquals(List.of("still","walk","2"),router.complete(player,new String[]{"world","follow","pet",""}));
        assertEquals(List.of("walk","2","-"),router.complete(player,new String[]{"world","follow","pet","0",""}));
        assertEquals(List.of("-"),router.complete(player,new String[]{"world","follow","pet","0","-"}));
        assertEquals(List.of("1","0.5","2","4"),router.complete(player,new String[]{"world","follow","pet","still","-",""}));
        assertTrue(router.complete(player,new String[]{"world","follow","pet","missing",""}).isEmpty());
        assertTrue(router.complete(player,new String[]{"world","place","pet","0","-"}).isEmpty());
        assertTrue(router.execute(player,new String[]{"help","world"}));
        assertTrue(messages.stream().anyMatch(s->s.contains("follow") && s.contains(" - ")));
        assertTrue(messages.stream().noneMatch(s->s.contains("clear all")));
        assertTrue(router.execute(player,new String[]{"world","follow","pet","still","0"}));
        assertTrue(messages.getLast().contains("不同"));
        assertTrue(router.execute(player,new String[]{"world","follow","pet","0","missing","1"}));
        assertTrue(messages.getLast().contains("不同"));
        assertTrue(router.execute(player,new String[]{"world","follow","pet","still","walk","0"}));
        assertTrue(messages.getLast().contains("缩放"));
        assertTrue(router.execute(player,new String[]{"world","follow","pet","still","-","16.1"}));
        assertTrue(messages.getLast().contains("缩放"));

        // Fill the shared quota through the real follow path. Valid parses must reach the
        // placement gate while invalid pairs and scales above must never reach it.
        var attached = proxy(ModelDisplay.class,(p,m,a)->switch(m.getName()) {
            case "isAlive" -> true;
            default -> throw new AssertionError(m);
        });
        var service = proxy(ModelCoreService.class,(p,m,a)->{
            assertEquals("attach",m.getName());
            assertEquals(DisplayAnimation.looping(0),a[4]);
            assertEquals(.5f,a[5]);
            return attached;
        });
        for(int i=0;i<WorldPreview.LIMIT;i++)
            assertTrue(runtime.world().follow(service,player,catalog.get(0),0,-1,.5f));
        for(var command:List.of(new String[]{"world","follow","pet","still","-","0.5"},
                                new String[]{"world","follow","pet","0","2","1"},
                                new String[]{"world","place","pet"})) {
            assertTrue(router.execute(player,command));
            assertTrue(messages.getLast().contains("最多放置 "+WorldPreview.LIMIT));
        }
    }

    @Test void nativeOnlyDisablesAllPreviewViewsIncludingWardrobe() {
        var catalog=Catalog.defaults();
        var sessions=new PreviewSessions(plugin,catalog,new PackPublisher(plugin),false);
        for(var view:View.values()) assertEquals(view==View.EXIT,sessions.supports(view));
        var bounds=new ModelDetails.Bounds(0,0,0,1,1,1);
        var details=new ModelDetails("native",Set.of("vanilla_world"),bounds,"hash","1.0",5,List.of());
        var filtered=catalog.previews(Map.of(catalog.get(0).id(),details));
        assertEquals(0,filtered.size());
        var packs=new PackPublisher(plugin);
        var mixed=new PreviewSessions(plugin,filtered,packs,true);
        assertTrue(mixed.supports(View.PLAYER));
        assertTrue(mixed.supports(View.WARDROBE));
        assertFalse(mixed.supports(View.CHEST));
        var messages=new ArrayList<String>();
        var id=UUID.randomUUID();
        var viewer=proxy(Player.class,(p,m,a)->switch(m.getName()) {
            case "getUniqueId" -> id;
            case "sendMessage" -> { messages.add((String)a[0]); yield null; }
            default -> throw new AssertionError(m);
        });
        var portrait=new PreviewViews.Target(View.PLAYER,0).pose(new Wardrobe.Look(0,0,false));
        var events=new PreviewEvents(plugin,mixed,packs,()->"Diagnosis");
        assertTrue(events.canOpen(viewer,portrait));
        events.camera(viewer,new PreviewViews.Target(View.DIALOG,0));
        assertTrue(messages.getLast().contains("当前目录"));
        packs.waiting();
        events.camera(viewer,portrait);
        assertTrue(messages.getLast().contains("资源包"));
    }

    @Test void tabCompletionUsesTheActualProfileAndPreviewSubset() throws Exception {
        config.set("display-transport","bukkit");
        var runtime=new ModelCoreRuntime(plugin);
        var router=new ModelCoreCommand(new PreviewCommand(runtime),null,null,null);
        var sender=proxy(CommandSender.class,(p,m,a)->{
            if(m.getName().equals("hasPermission")) return ModelCorePermissions.PREVIEW.equals(a[0]);
            throw new AssertionError(m);
        });
        var api=ModelCoreRuntime.class.getDeclaredField("api");
        api.setAccessible(true);
        var all=Catalog.defaults();
        var worldOnly=all.get(0);
        var details=new ModelDetails("native",Set.of("vanilla_world"),
            new ModelDetails.Bounds(0,0,0,1,1,1),"hash","1.0",5,List.of());
        var filtered=all.previews(Map.of(worldOnly.id(),details));
        for(boolean gui:new boolean[]{false,true}) {
            var sessions=new PreviewSessions(plugin,filtered,new PackPublisher(plugin),gui);
            api.set(runtime,new ModelCoreServiceImpl(all,sessions,null));
            assertEquals(gui,router.complete(sender,new String[]{""}).contains("preview"));
            var choices=router.complete(sender,new String[]{"preview",""});
            assertEquals(gui,choices.contains("player"));
            assertFalse(choices.contains(worldOnly.id()));
            assertTrue(router.complete(sender,new String[]{"catalog","info",""}).contains(worldOnly.id()));
        }
    }

    @Test void downloadProgressDoesNotRevisitEveryBukkitPart() throws Exception {
        var calls=new ArrayList<String>();
        var id=UUID.randomUUID();
        var player=proxy(Player.class,(p,m,a)->switch(m.getName()) {
            case "getUniqueId" -> id;
            case "isOnline" -> true;
            case "sendResourcePacks" -> null;
            case "showEntity","hideEntity" -> { calls.add(m.getName()); yield null; }
            default -> throw new AssertionError(m);
        });
        var server=proxy(Server.class,(p,m,a)->{
            if(m.getName().equals("getOnlinePlayers")) return List.of(player);
            throw new AssertionError(m);
        });
        var owner=proxy(Plugin.class,(p,m,a)->{
            if(m.getName().equals("getServer")) return server;
            throw new AssertionError(m);
        });
        var packs=new PackPublisher(owner);
        var delivery=PackPublisher.prepare(new PackPublisher.Published("a".repeat(40)),"https://example.org/a.zip","",false);
        packs.deploy(delivery);
        var entity=UUID.randomUUID();
        packs.track(new DisplayPart(proxy(ItemDisplay.class,(p,m,a)->{
            if(m.getName().equals("getUniqueId")) return entity;
            throw new AssertionError(m);
        })));
        for(var status:List.of(Status.ACCEPTED,Status.DOWNLOADED,Status.SUCCESSFULLY_LOADED,Status.FAILED_RELOAD))
            packs.status(new PlayerResourcePackStatusEvent(player,delivery.id(),status));
        assertEquals(List.of("showEntity","hideEntity"),calls);
    }

    private static Transformation at(float x) {
        return new Transformation(new Vector3f(x,0,0),new Quaternionf(),new Vector3f(1),new Quaternionf());
    }
    @Test void cachedWireFieldsNeverMixPerConnectionDeltasOrLeakIntoNextTick() {
        var cache=new VanillaPackets.PoseFields();
        var near=new State(null,at(1),2,0,1,0,0,null);
        var far=new State(null,near.transform(),4,0,1,0,0,null);
        int mask=START|TRANSLATION|DURATION;
        int slot=cache.slot(near,mask);
        var source=new ArrayList<>(List.of("pose"));
        var immutable=cache.put(slot,near,mask,source);
        source.clear();
        assertEquals(List.of("pose"),immutable);
        assertThrows(UnsupportedOperationException.class,immutable::clear);
        assertSame(immutable,cache.get(slot,near,mask));
        assertNull(cache.get(slot,far,mask));
        assertNull(cache.get(slot,near,mask^START));
        assertNull(cache.get(slot,new State(null,at(1),2,0,1,0,0,null),mask));
        for(int bit:new int[]{ITEM,CONTEXT,BRIGHTNESS,TELEPORT,RANGE,WIDTH,HEIGHT})
            assertEquals(-1,cache.slot(near,mask|bit));
        cache.clear();
        assertNull(cache.get(slot,near,mask));
        assertEquals(List.of("pose"),immutable,"the network may still hold the submitted fields");
    }

    @Test void repeatedTargetsCannotResetClientClockAndSnapStillWorks() {
        var fixture=new PacketDisplaysTest();
        var packs=new PackPublisher(plugin,fixture.new Wire());
        var world=(World)Proxy.newProxyInstance(World.class.getClassLoader(),new Class<?>[]{World.class},
            (p,m,a)->switch(m.getName()) {
                case "isChunkLoaded" -> true;
                default -> throw new AssertionError(m);
            });
        var group=packs.virtual.create(new Location(world,0,0,0),(g,reason)->fail(),null);
        var part=group.add(null,at(0));
        assertEquals(INITIAL,part.publish());
        for(int step=0;step<4;step++) {
            part.setInterpolationDuration(10);
            part.setInterpolationDelay(0);
            part.setTransformation(at(1));
            assertEquals(step==0 ? START|TRANSLATION|DURATION : 0,part.publish());
        }
        part.setTransformation(at(2));
        part.setInterpolationDelay(0);
        part.setTransformation(at(1));
        assertEquals(0,part.publish());
        part.setInterpolationDuration(0);
        assertEquals(DURATION,part.publish());
        var model=Catalog.defaults().get(0);
        var bounds=new ModelDetails.Bounds(-1,.1,-1,1,4,1);
        var details=new ModelDetails("native",Set.of("vanilla_world"),bounds,"hash","1.0",5,List.of());
        packs.metadata(new ArtifactStore.Build(Catalog.defaults(),null,null,Map.of(model.id(),details),
            Map.of(),Map.of(),Map.of()));
        for(int pitch:new int[]{0,20,0}) {
            group.at.setPitch(pitch);
            packs.bounds(part,model,1);
            part.publish();
            assertEquals(pitch==0,part.snapshot().height()>0);
            assertEquals(pitch==0,part.snapshot().width()>0);
        }
    }
}

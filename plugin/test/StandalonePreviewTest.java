package lab.modelcore;

import java.lang.reflect.*;
import java.util.*;
import lab.modelcore.api.*;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.parallel.Isolated;
import static lab.modelcore.api.ModelAccessProvider.ALLOW_ALL;
import static lab.modelcore.api.ModelCoreService.GuiSlotResult.*;
import static lab.modelcore.api.PreviewResult.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the state machine and slot guards separately from the client's Dialog renderer. */
@Isolated
class StandalonePreviewTest {
    private static Field server;
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
    @BeforeAll static void install() throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        assertNull(field.get(null));
        field.set(null, proxy(Server.class, (p,m,a) -> {
            if (m.getName().equals("isPrimaryThread")) return true;
            throw new AssertionError(m);
        }));
        server = field;
    }
    @AfterAll static void restore() throws Exception { if (server != null) server.set(null, null); }

    private final List<Runnable> tasks = new ArrayList<>();
    private final BukkitScheduler scheduler = proxy(BukkitScheduler.class, (p,m,a) -> {
        if (!m.getName().equals("runTask")) throw new AssertionError(m);
        tasks.add((Runnable)a[1]);
        return null;
    });
    private final Server host = proxy(Server.class, (p,m,a) -> {
        if (m.getName().equals("getScheduler")) return scheduler;
        throw new AssertionError(m);
    });
    private final Plugin plugin = proxy(Plugin.class, (p,m,a) -> switch (m.getName()) {
        case "isEnabled" -> true;
        case "getServer" -> host;
        default -> throw new AssertionError(m);
    });
    private final UUID id = UUID.randomUUID();
    private int dismissals;
    private boolean permission = true;
    private Inventory top;
    private final InventoryView view = proxy(InventoryView.class, (p,m,a) -> {
        if (m.getName().equals("getTopInventory")) return top;
        throw new AssertionError(m);
    });
    private Player viewer() {
        return proxy(Player.class, (p,m,a) -> switch (m.getName()) {
            case "getUniqueId" -> id;
            case "isOnline" -> true;
            case "hasPermission" -> permission;
            case "closeDialog" -> { dismissals++; yield null; }
            case "getOpenInventory" -> view;
            default -> throw new AssertionError(m);
        });
    }
    private final Player player = viewer();
    private final PackPublisher packs = new PackPublisher(plugin);
    private final Catalog catalog = Catalog.defaults();
    private final List<StandalonePreviews.Page> pages = new ArrayList<>();
    private final List<PreviewResult> results = new ArrayList<>();
    private final StandalonePreviews previews = new StandalonePreviews(plugin, catalog, packs,
        (viewer,page) -> { assertEquals(id,viewer.getUniqueId()); pages.add(page); });
    private final PreviewOptions initial = new PreviewOptions("POST_FOX",0).buttons("Yes","No","Back");
    private PreviewSession start() {
        return previews.open(plugin,player,initial,ALLOW_ALL,results::add).orElseThrow();
    }

    @Test void updatesRotateKeysAndProtectTheSelectedModel() {
        Set<String> allowed = new HashSet<>(List.of("post_fox"));
        var session = previews.open(plugin,player,initial,(p,key)->allowed.contains(key),results::add).orElseThrow();
        assertEquals("post_fox",session.options().modelId());
        assertTrue(previews.open(plugin,player,initial,ALLOW_ALL,results::add).isEmpty());
        var next = initial.select("tide_coffer",1).camera(90,20,1.5,false);
        assertFalse(session.update(next));
        assertFalse(session.update(initial.select("unknown",0)));
        allowed.add("tide_coffer");
        assertTrue(session.update(next));
        assertEquals(2,pages.size());
        String first = pages.getFirst().prefix(), key = pages.getLast().prefix();
        assertNotEquals(first,key);
        previews.click(player,first+"confirm");
        previews.rejected(player,first+"cancel");
        previews.click(player,key+"menu");
        previews.click(viewer(),key+"confirm");
        assertTrue(session.isOpen());
        assertTrue(results.isEmpty());
        allowed.clear();
        previews.click(player,key+"confirm");
        previews.click(player,key+"back");
        session.close();
        assertEquals(List.of(new PreviewResult(next,ACCESS_DENIED)),results);
        assertFalse(session.isOpen());
        assertFalse(session.update(next));
        assertEquals(0,dismissals);
    }

    @Test void confirmationAndClosingAreSingleUse() {
        for (var entry : Map.of("confirm",CONFIRMED,"back",BACK,"cancel",CANCELLED).entrySet()) {
            var session = start();
            String key = pages.getLast().prefix()+entry.getKey();
            previews.click(player,key);
            previews.click(player,key);
            assertFalse(session.isOpen());
            assertEquals(List.of(new PreviewResult(session.options(),entry.getValue())),results);
            results.clear();
        }
        var session = start();
        session.close();
        session.close();
        assertEquals(1,dismissals);
        assertEquals(CLOSED,results.getFirst().reason());
    }

    @Test void permissionAndPackAreRecheckedBeforeConfirming() {
        permission = false;
        assertTrue(previews.open(plugin,player,initial,ALLOW_ALL,results::add).isEmpty());
        permission = true;
        start();
        permission = false;
        previews.click(player,pages.getLast().prefix()+"confirm");
        assertEquals(ACCESS_DENIED,results.getLast().reason());
        permission = true;
        var session = start();
        packs.waiting();
        assertFalse(session.update(initial));
        previews.click(player,pages.getLast().prefix()+"confirm");
        assertEquals(PACK_UNAVAILABLE,results.getLast().reason());
        assertTrue(previews.open(plugin,player,initial,ALLOW_ALL,results::add).isEmpty());
    }

    @Test void reentryAndLifecycleCleanupNeverAffectTheReplacement() {
        var first = previews.open(plugin,player,initial,ALLOW_ALL,r->start()).orElseThrow();
        assertFalse(previews.end(player,REPLACED));
        assertFalse(first.isOpen());
        first.close();
        assertEquals(0,dismissals);
        previews.end(player,DISCONNECTED);
        assertEquals(DISCONNECTED,results.getLast().reason());
        var rejected = start();
        previews.rejected(player,pages.getLast().prefix()+"confirm");
        assertFalse(rejected.isOpen());
        var disabled = start();
        previews.disable(plugin);
        assertFalse(disabled.isOpen());
        var retired = start();
        previews.retire();
        assertFalse(retired.isOpen());
        assertEquals(1,results.size());
        assertEquals(1,tasks.size());
        tasks.getFirst().run();
        assertEquals(RELOADED,results.getLast().reason());
        assertTrue(previews.open(plugin,player,initial,ALLOW_ALL,results::add).isEmpty());
    }

    @Test void quitCannotReopenForAStaleConnectionOrBlockAReconnect() {
        var session = previews.open(plugin,player,initial,ALLOW_ALL,result -> {
            assertEquals(DISCONNECTED,result.reason());
            assertTrue(previews.open(plugin,player,initial,ALLOW_ALL,results::add).isEmpty());
        }).orElseThrow();
        previews.end(player,DISCONNECTED);
        assertFalse(session.isOpen());
        var reconnected = viewer();
        var replacement = previews.open(plugin,reconnected,initial,ALLOW_ALL,results::add).orElseThrow();
        previews.end(player,DISCONNECTED);
        assertTrue(replacement.isOpen());
    }

    @Test void sharedAndReplacedInventoriesCannotBeModified() {
        var api = new ModelCoreServiceImpl(ArtifactStore.Build.local(catalog),
            new PreviewSessions(plugin,catalog,packs,false),null,packs);
        var missing = Component.text("missing");
        assertFalse(api.supportsStandalonePreview());
        assertSame(missing, api.guiComponent(player,initial,ALLOW_ALL,missing));
        var users = new ArrayList<>(List.of(player));
        Inventory chest = top = proxy(Inventory.class, (p,m,a) -> switch(m.getName()) {
            case "getViewers" -> users;
            default -> throw new AssertionError(m);
        });
        var clip = DisplayAnimation.looping(0);
        users.add(viewer());
        assertEquals(STALE,api.setGuiSlot(player,chest,3,"post_fox",clip,ALLOW_ALL,null));
        users.removeFirst();
        assertEquals(STALE,api.setGuiSlot(player,chest,3,"post_fox",clip,ALLOW_ALL,null));
        users.set(0,player);
        top = null;
        assertEquals(STALE,api.setGuiSlot(player,chest,3,"post_fox",clip,ALLOW_ALL,null));
    }

    @Test void rejectUnsafeCameraAndButtons() {
        assertThrows(IllegalArgumentException.class,()->initial.select("post_fox",16));
        assertThrows(IllegalArgumentException.class,()->initial.camera(Double.NaN,0,1,false));
        assertThrows(IllegalArgumentException.class,()->initial.camera(0,71,1,false));
        assertThrows(IllegalArgumentException.class,()->initial.camera(0,0,0,false));
        assertThrows(IllegalArgumentException.class,()->initial.buttons("yes","\n","back"));
    }
}

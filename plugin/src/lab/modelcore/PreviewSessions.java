package lab.modelcore;

import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.Map;
import java.util.UUID;
import lab.modelcore.api.ModelImage;
import lab.modelcore.api.PreviewResult.Reason;
import lab.modelcore.PreviewViews.Action;
import lab.modelcore.PreviewViews.Chest;
import lab.modelcore.PreviewViews.Grid;
import lab.modelcore.PreviewViews.Menu;
import lab.modelcore.PreviewViews.Page;
import lab.modelcore.PreviewViews.Target;
import lab.modelcore.PreviewViews.View;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.HandlerList;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

/** Native servers can lack both the Paper dialog events and Adventure object components.
 * Keep those types off the paths inspected during registration, reload and shutdown. */
public final class PreviewSessions {
    static final String MISSING_API = missingApi();
    private final Catalog catalog;
    private final PreviewEvents events;
    private final MenuPreviews menus;

    private static String missingApi() {
        var loader = PreviewSessions.class.getClassLoader();
        String feature = "Paper Dialog";
        try {
            Class.forName("io.papermc.paper.dialog.Dialog", false, loader);
            Class.forName("io.papermc.paper.event.player.PlayerCustomClickEvent", false, loader);
            Class.forName("io.papermc.paper.connection.PlayerGameConnection", false, loader);
            feature = "Adventure 图像组件";
            if (!ModelImage.supported()) return feature;
            feature = "Adventure 玩家头像";
            var skin = Class.forName("net.kyori.adventure.text.object.PlayerHeadObjectContents$SkinSource", false, loader);
            return skin.isAssignableFrom(Player.class) ? null : feature;
        } catch (ClassNotFoundException | LinkageError error) {
            return feature;
        }
    }

    PreviewSessions(Plugin plugin, Catalog catalog, PackPublisher packs) {
        this(plugin,catalog,packs,true);
    }

    PreviewSessions(Plugin plugin, Catalog catalog, PackPublisher packs, boolean gui) {
        this(plugin, catalog, packs, gui, () -> LanguageMessages.builtin("diagnosis.menu"));
    }

    PreviewSessions(Plugin plugin, Catalog catalog, PackPublisher packs, boolean gui, Supplier<String> diagnosisLabel) {
        this.catalog = catalog;
        // A Native-only pack can still provide static bitmap thumbnails. No Dialog dependency.
        menus = RuntimeThreads.REGIONS ? null : new MenuPreviews(plugin);
        events = gui && MISSING_API == null ? new PreviewEvents(plugin, this, packs, diagnosisLabel) : null;
    }

    Catalog catalog() { return catalog; }
    StandalonePreviews standalone() { return events == null ? null : events.standalone; }
    MenuPreviews menus() { return menus; }
    void withdraw(java.util.Set<String> ids) {
        if(menus!=null) menus.withdraw(ids);
        if(events!=null) events.withdraw(ids);
    }

    boolean supports(View view) {
        return view == View.EXIT || events != null && (view.player() || catalog.size() > 0);
    }

    String unavailable() {
        return MISSING_API != null
            ? "当前服务端缺少 " + MISSING_API + "，无法打开界面预览。输入 /modelcore help world 查看世界展示用法。"
            : "此模型或目录仅支持世界展示。输入 /modelcore catalog info <模型ID> 查看能力。";
    }

    void register() { if (events != null) events.register(); }
    void prepareUi() {
        if (events != null && catalog.size() > 0) events.prepareUi();
    }
    void unregister() {
        if (menus != null) menus.retire();
        if (events != null) events.unregister();
    }
    void stop(Player player) { if (events != null) events.stop(player); }
    void camera(Player player, Target target) { if (events != null) events.camera(player, target); }
    void show(Player player, Target target) {
        if (events != null) events.show(player, target);
        else if (target.view() != View.EXIT) player.sendMessage(unavailable());
    }
}

/** Only constructed on a GUI-capable server for a GUI-capable resource pack. */
final class PreviewEvents implements Listener {
    private final Plugin plugin;
    private final PreviewSessions sessions;
    private final Catalog catalog;
    private final Map<UUID, Page> dialogs = new ConcurrentHashMap<>();
    private final PackPublisher packs;
    private final Supplier<String> diagnosisLabel;
    private volatile boolean retired;
    private final Object generation = new Object();
    final StandalonePreviews standalone;

    PreviewEvents(Plugin plugin, PreviewSessions sessions, PackPublisher packs, Supplier<String> diagnosisLabel) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.catalog = sessions.catalog();
        this.packs = packs;
        this.diagnosisLabel = diagnosisLabel;
        standalone = new StandalonePreviews(plugin, catalog, packs, (player, page) -> {
            player.showDialog(PreviewViews.standalone(page));
            dialogs.remove(player.getUniqueId());
        });
    }

    // Paper initializes the Dialog codecs and the item factory lazily. Construct
    // one detached page at startup. Never retain a visit's keys or a player skin.
    void prepareUi() {
        PreviewViews.dialog(catalog, new Page(new Target(View.DIALOG, 0)));
        PreviewViews.button(org.bukkit.Material.ARROW, catalog.get(0).shortName(), ModelCoreCommand.COPPER);
    }

    void register() {
        try {
            plugin.getServer().getPluginManager().registerEvents(this, plugin);
        } catch (RuntimeException | Error e) {
            HandlerList.unregisterAll(this);
            throw e;
        }
    }

    void unregister() {
        retired = true;
        dialogs.clear();
        standalone.retire();
        HandlerList.unregisterAll(this);
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (RuntimeThreads.REGIONS) RuntimeThreads.later(plugin, player, () -> closeOldMenu(player));
            else closeOldMenu(player);
        }
    }

    private void closeOldMenu(Player player) {
        // A queued close must never dismiss a replacement session or another plugin's inventory.
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu menu
                && menu.generation == generation) player.closeInventory();
    }

    private void open(Player player, Menu menu) {
        menu.generation = generation;
        player.openInventory(menu.getInventory());
        if (retired) closeOldMenu(player);
    }

    void withdraw(java.util.Set<String> ids) {
        standalone.withdraw(ids);
        if(catalog.size()==0) return;
        for(var player:plugin.getServer().getOnlinePlayers()) {
            var page=dialogs.get(player.getUniqueId());
            if(page!=null && ids.contains(catalog.get(page.target().model()).id())
                    && dialogs.remove(player.getUniqueId(),page)) player.closeDialog();
            if(player.getOpenInventory().getTopInventory().getHolder() instanceof Menu menu
                    && menu.generation==generation && ids.contains(catalog.get(menu.target.model()).id()))
                player.closeInventory();
        }
    }

    boolean canOpen(Player player, Target target) {
        RuntimeThreads.requireEntity(player);
        if(catalog.filtered() && catalog.size()>0 && !target.view().player() && target.view()!=View.EXIT
                && catalog.find(catalog.get(target.model()).id())<0) return false;
        if (!sessions.supports(target.view())) {
            player.sendMessage("当前目录没有支持界面预览的模型。请使用 /modelcore catalog info <模型ID> 查看展示方式。");
            return false;
        }
        if (retired || !packs.ready(player)) {
            player.sendMessage("请先成功加载当前版本的模型资源包。");
            return false;
        }
        return true;
    }

    void show(Player player, Target target) {
        if (!canOpen(player, target)) return;
        if (!standalone.end(player, target.view() == View.EXIT ? Reason.CLOSED : Reason.REPLACED) || retired) return;
        UUID owner = player.getUniqueId();
        Page previous = dialogs.remove(owner);
        boolean inMenu = player.getOpenInventory().getTopInventory().getHolder() instanceof Menu;
        switch (target.view()) {
            case MENU, DIALOG, PLAYER -> {
                if (inMenu) player.closeInventory();
                Page page = new Page(target.view().player() ? Wardrobe.resolve(player, target) : target);
                Dialog dialog = switch (target.view()) {
                    case MENU -> PreviewViews.menu(player, catalog, page, diagnosisLabel);
                    case PLAYER -> Wardrobe.dialog(player, catalog, page);
                    default -> PreviewViews.dialog(catalog, page);
                };
                player.showDialog(dialog);
                dialogs.put(owner, page);
            }
            case CHEST, GRID, WARDROBE, EXIT -> {
                // NONE keeps the cursor in place on dialog-to-dialog transitions.
                // Explicitly leave the dialog before opening a container or exiting.
                if (previous != null) player.closeDialog();
                switch (target.view()) {
                    case CHEST -> open(player, new Chest(owner, catalog, target));
                    case GRID -> open(player, new Grid(owner, catalog, target));
                    case WARDROBE -> open(player, new Wardrobe.Chest(player, catalog, Wardrobe.resolve(player, target)));
                    case EXIT -> { if (inMenu) player.closeInventory(); }
                }
            }
        }
    }

    void camera(Player player, Target target) { camera(player, target, PreviewCamera.DEFAULT); }

    private void camera(Player player, Target target, PreviewCamera camera) {
        if (!canOpen(player, target)) return;
        if (!standalone.end(player, Reason.REPLACED) || retired) return;
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) player.closeInventory();
        Page page = new Page(target, camera);
        player.showDialog(camera.dialog(player, catalog, page));
        dialogs.put(player.getUniqueId(), page);
    }

    void stop(Player player) {
        RuntimeThreads.requireEntity(player);
        if (!standalone.end(player, Reason.CLOSED)) return;
        boolean dialog = dialogs.remove(player.getUniqueId()) != null;
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu menu
                && menu.owner.equals(player.getUniqueId())) player.closeInventory();
        else if (dialog) player.sendMessage("已停止预览交互。如对话框仍在显示，请按 Esc 关闭。");
    }

    @EventHandler public void dialogClick(PlayerCustomClickEvent event) {
        Key key = event.getIdentifier();
        if (!key.namespace().equals(PreviewViews.NAMESPACE) || !(event.getCommonConnection() instanceof PlayerGameConnection game)) return;
        // Resolve the per-player page on its owning thread. A replacement page
        // gets a new key before the next queued click can run.
        Player player = game.getPlayer();
        boolean accepted = RuntimeThreads.later(plugin, player, () -> {
            if (key.value().startsWith("preview/")) {
                standalone.click(player, key.value());
                return;
            }
            UUID owner = player.getUniqueId();
            Page page = dialogs.get(owner);
            if (retired || page == null || !player.isOnline() || !packs.ready(player)) return;
            Action action = page.action(key.value());
            if (action == null) return;
            Target current = page.target();
            if (!player.hasPermission(ModelCorePermissions.PREVIEW)) show(player, current.open(View.EXIT));
            else if (action == Action.CAMERA) camera(player, current, PreviewCamera.start(current));
            else if (action == Action.BACK) show(player, current);
            else {
                PreviewCamera moved = page.camera() == null ? null : page.camera().apply(action);
                if (moved != null) {
                    // Toolbar clicks use afterAction(NONE). Keep the live dialog and its keys at a zoom limit.
                    // Back and Escape can close the client screen and must still restore the previous page.
                    if (!moved.sameView(page.camera())) camera(player, current, moved);
                    return;
                }
                Target next = action.target(catalog, current);
                show(player, next != null ? next : current.open(View.EXIT));
            }
        });
        if (!accepted && key.value().startsWith("preview/")) standalone.rejected(player, key.value());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        boolean denied = event.isCancelled();
        event.setCancelled(true);
        if (denied || retired || menu.generation != generation || menu.pending || !(event.getWhoClicked() instanceof Player player)
                || !menu.owner.equals(player.getUniqueId())) return;
        Target target = menu.click(catalog, event.getRawSlot(), event.getClick());
        if (target == null) return;
        menu.pending = true;
        if (!RuntimeThreads.later(plugin, player, () -> {
            menu.pending = false;
            if (retired || !packs.ready(player) || player.getOpenInventory().getTopInventory().getHolder() != menu) return;
            if (!player.hasPermission(ModelCorePermissions.PREVIEW)) player.closeInventory();
            else show(player, target);
        })) menu.pending = false;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void opened(InventoryOpenEvent event) {
        dialogs.remove(event.getPlayer().getUniqueId());
        if (event.getPlayer() instanceof Player player) standalone.end(player, Reason.REPLACED);
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        dialogs.remove(event.getPlayer().getUniqueId());
        standalone.end(event.getPlayer(), Reason.DISCONNECTED);
    }

    @EventHandler public void disabled(org.bukkit.event.server.PluginDisableEvent event) {
        standalone.disable(event.getPlugin());
    }
}

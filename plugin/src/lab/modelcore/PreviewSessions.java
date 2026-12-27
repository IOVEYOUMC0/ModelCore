package lab.modelcore;

import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import lab.modelcore.api.ModelImage;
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
        this.catalog = catalog;
        events = gui && MISSING_API == null ? new PreviewEvents(plugin, this, packs) : null;
    }

    Catalog catalog() { return catalog; }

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
    void unregister() { if (events != null) events.unregister(); }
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
    private final Map<UUID, Page> dialogs = new HashMap<>();
    private final PackPublisher packs;
    private boolean retired;

    PreviewEvents(Plugin plugin, PreviewSessions sessions, PackPublisher packs) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.catalog = sessions.catalog();
        this.packs = packs;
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
        HandlerList.unregisterAll(this);
        for (Player player : Bukkit.getOnlinePlayers()) {
            // No Paper API identifies a later dialog opened by another plugin.
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) {
                player.closeInventory();
            }
        }
    }

    boolean canOpen(Player player, Target target) {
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
        UUID owner = player.getUniqueId();
        Page previous = dialogs.remove(owner);
        boolean inMenu = player.getOpenInventory().getTopInventory().getHolder() instanceof Menu;
        switch (target.view()) {
            case MENU, DIALOG, PLAYER -> {
                if (inMenu) player.closeInventory();
                Page page = new Page(target.view().player() ? Wardrobe.resolve(player, target) : target);
                Dialog dialog = switch (target.view()) {
                    case MENU -> PreviewViews.menu(player, catalog, page);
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
                    case CHEST -> player.openInventory(new Chest(owner, catalog, target).getInventory());
                    case GRID -> player.openInventory(new Grid(owner, catalog, target).getInventory());
                    case WARDROBE -> player.openInventory(new Wardrobe.Chest(player, catalog,
                        Wardrobe.resolve(player, target)).getInventory());
                    case EXIT -> { if (inMenu) player.closeInventory(); }
                }
            }
        }
    }

    void camera(Player player, Target target) { camera(player, target, PreviewCamera.DEFAULT); }

    private void camera(Player player, Target target, PreviewCamera camera) {
        if (!canOpen(player, target)) return;
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) player.closeInventory();
        Page page = new Page(target, camera);
        player.showDialog(camera.dialog(player, catalog, page));
        dialogs.put(player.getUniqueId(), page);
    }

    void stop(Player player) {
        boolean dialog = dialogs.remove(player.getUniqueId()) != null;
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu menu
                && menu.owner.equals(player.getUniqueId())) player.closeInventory();
        else if (dialog) player.sendMessage("已停止预览交互。如对话框仍在显示，请按 Esc 关闭。");
    }

    @EventHandler public void dialogClick(PlayerCustomClickEvent event) {
        Key key = event.getIdentifier();
        if (!key.namespace().equals(PreviewViews.NAMESPACE) || !(event.getCommonConnection() instanceof PlayerGameConnection game)) return;
        // Resolve the per-player page on the server thread. A replacement page
        // gets a new key before the next queued click can run.
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player player = game.getPlayer();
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
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        boolean denied = event.isCancelled();
        event.setCancelled(true);
        if (denied || menu.pending || !(event.getWhoClicked() instanceof Player player)
                || !menu.owner.equals(player.getUniqueId())) return;
        Target target = menu.click(catalog, event.getRawSlot(), event.getClick());
        if (target == null) return;
        menu.pending = true;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (retired || !packs.ready(player) || !player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu) return;
            menu.pending = false;
            if (!player.hasPermission(ModelCorePermissions.PREVIEW)) player.closeInventory();
            else show(player, target);
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void opened(InventoryOpenEvent event) {
        dialogs.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        dialogs.remove(event.getPlayer().getUniqueId());
    }
}

package example.workshop;

import java.io.File;
import java.util.*;
import lab.modelcore.api.*;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.*;

final class Integration implements Workshop.Bridge, Listener {
    private static final String MODEL = "workshop:crusher";
    private static final ModelDisplay.Renderer NATIVE = ModelDisplay.Renderer.NATIVE;
    private final Workshop owner;
    private final ModelCoreService api;
    private final List<ModelResources> sources = new ArrayList<>();
    private final Map<Player,ReadOnlyMenu> menus = new IdentityHashMap<>();
    private final Map<Player,ModelDisplay> displays = new IdentityHashMap<>();

    static Integration connect(Workshop owner) {
        var api = owner.getServer().getServicesManager().load(ModelCoreService.class);
        if (api == null || api.apiVersion() != 2 || api.apiRevision() < 6)
            throw new IllegalStateException("ModelCore API 2 revision 6 required");
        if (!api.features().contains(ModelCoreService.Feature.PLUGIN_RESOURCES))
            throw new IllegalStateException("Enable the converter and API modules on Paper");
        var integration = new Integration(owner, api);
        try {
            integration.sources.add(api.registerResources(owner, ModelResources.Source.jar("workshop", "modelcore", "1")));
            if (new File(owner.getDataFolder(), "extra").isDirectory())
                integration.sources.add(api.registerResources(owner, ModelResources.Source.directory("local", "extra", "1")));
            integration.sources.getFirst().requestBuild();
            owner.getServer().getPluginManager().registerEvents(integration, owner);
            return integration;
        } catch (RuntimeException | LinkageError failure) {
            integration.close();
            throw failure;
        }
    }

    private Integration(Workshop owner, ModelCoreService api) {
        this.owner = owner;
        this.api = api;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String action = args.length == 0 ? "menu" : args[0].toLowerCase(Locale.ROOT);
        if (action.equals("status")) {
            for (var source : sources) sender.sendMessage(source.source().namespace() + " " + source.state());
            if (sender instanceof Player p)
                p.sendMessage("Pack " + api.packState(p) + ", menu " + api.menuAvailability(p, MODEL, ModelAccessProvider.ALLOW_ALL));
            return true;
        }
        if (!(sender instanceof Player p)) return false;
        if (action.equals("stop")) { release(p); return true; }
        var state = sources.getFirst().state();
        if (state.phase() != ModelResources.Phase.PUBLISHED) {
            p.sendMessage(state.phase() + " " + state.diagnostic());
            return true;
        }
        try {
            switch (action) {
                case "menu", "compare", "grid" -> open(p, action);
                case "rate", "seek", "replay" -> {
                    var menu = menus.get(p);
                    if (menu == null || !menu.isOpen()) {
                        p.sendMessage("Open /machine menu first.");
                        return true;
                    }
                    if (!action.equals("replay") && args.length != 2) return false;
                    long now = p.getWorld().getGameTime();
                    var clock = menu.page().clock();
                    var next = switch (action) {
                        case "seek" -> clock.seek(now, Double.parseDouble(args[1]));
                        case "replay" -> clock.rate(now, MenuClock.Rate.NORMAL).replay(now);
                        default -> clock.rate(now, MenuClock.Rate.valueOf(args[1].toUpperCase(Locale.ROOT)));
                    };
                    if (!menu.update(menu.page().clock(next))) p.sendMessage("The menu was retired.");
                    else trace(p, menu.page(), action);
                }
                case "world", "attach" -> place(p, action.equals("attach"));
                case "pause", "resume", "pose", "light" -> {
                    var model = displays.get(p);
                    if (model == null || !model.isAlive()) {
                        displays.remove(p);
                        p.sendMessage("Use /machine world or /machine attach first.");
                    } else switch (action) {
                        case "pause" -> model.pause();
                        case "resume" -> model.resume();
                        case "pose" -> model.play(DisplayAnimation.paused(index("working"), .375));
                        case "light" -> model.play(DisplayAnimation.looping(
                            model.animation().animation() == index("working") ? index("dark") : index("working")));
                    }
                }
                default -> { return false; }
            }
        } catch (IllegalStateException | IllegalArgumentException | UnsupportedOperationException failure) {
            p.sendMessage("Workshop unavailable. " + failure.getMessage());
        }
        return true;
    }

    private void open(Player p, String mode) {
        var status = api.menuAvailability(p, MODEL, ModelAccessProvider.ALLOW_ALL);
        if (status != ModelCoreService.MenuAvailability.READY) { p.sendMessage(status.name()); return; }
        var old = menus.remove(p);
        if (old != null) old.close();
        var entry = api.model(MODEL).orElseThrow();
        var action = entry.animationInfo(entry.animationIndex("working")).orElseThrow();
        long now = p.getWorld().getGameTime();
        var clock = MenuClock.start(action, now);
        var page = new MenuPreview.Page(MODEL).play("working").turn(180).clock(clock);
        if (!mode.equals("menu")) {
            var other = page.play("dark").turn(45).clock(clock.rate(now, MenuClock.Rate.BACK_HALF));
            page = mode.equals("compare")
                ? page.viewport("left").panels(other.viewport("right"))
                : page.viewport("cell0").panels(other.viewport("cell1"), page.turn(-45).viewport("cell2"),
                    other.turn(-67.5).viewport("cell3"));
        }
        var handle = api.openReadOnlyMenu(owner, p, page, ModelAccessProvider.ALLOW_ALL, this::inventory,
            ReadOnlyMenu.Layout.bottomRow(), (current, slot) -> {
                var updated = press(current, slot, p.getWorld().getGameTime());
                trace(p, updated, "slot=" + slot);
                return updated;
            }, () -> {
                menus.remove(p);
                if (owner.getConfig().getBoolean("trace", false)) owner.getLogger().info("closed " + p.getName());
            });
        handle.ifPresentOrElse(menu -> {
            menus.put(p, menu);
            trace(p, menu.page(), mode);
            if (menu.render().portrait() == MenuPreview.Mode.THUMBNAIL)
                p.sendMessage("Static preview. This backend cannot animate the menu.");
        }, () -> p.sendMessage("Menu refused. Check permissions, backend and current pack."));
    }

    private Inventory inventory(MenuPreview.Render render) {
        var chest = Bukkit.createInventory(null, 54, render.title());
        var labels = List.of("Gear", "Case", "Pause / play", "Turn left", "Turn right",
                             "Zoom in", "Zoom out", "Light", "Close");
        var icons = List.of(Material.CLOCK, Material.CHEST, Material.LEVER, Material.ARROW,
            Material.SPECTRAL_ARROW, Material.SPYGLASS, Material.GLASS, Material.LANTERN, Material.BARRIER);
        for (int i = 0; i < labels.size(); i++) {
            ItemStack button = new ItemStack(icons.get(i));
            String text = labels.get(i);
            button.editMeta(meta -> meta.displayName(Component.text(text)));
            chest.setItem(45 + i, button);
        }
        return chest;
    }

    private void trace(Player p, MenuPreview.Page page, String action) {
        if (!owner.getConfig().getBoolean("trace", false)) return;
        long tick = p.getWorld().getGameTime();
        owner.getLogger().info(p.getName() + " " + action + " tick=" + tick + " phase=" + page.clock().at(tick)
            + " rate=" + page.clock().rate() + " yaw=" + page.camera().yaw() + " zoom=" + page.camera().scale());
    }

    private MenuPreview.Page press(MenuPreview.Page page, int slot, long now) {
        return switch (slot) {
            case 45, 46 -> {
                var target = Components.Query.exact(slot == 45 ? "gear" : "case");
                var color = slot == 45 ? Components.Color.GOLD : Components.Color.CYAN;
                yield page.highlight(page.highlight() != null && page.highlight().query().equals(target) ? null :
                    new Components.Highlight(target, Components.Style.OUTLINE, color, false));
            }
            case 47 -> page.clock(page.clock().rate(now, page.phase() < 0 ? MenuClock.Rate.PAUSED : MenuClock.Rate.NORMAL));
            case 48 -> page.turn(-22.5);
            case 49 -> page.turn(22.5);
            case 50 -> page.zoom(1.25);
            case 51 -> page.zoom(.8);
            case 52 -> page.play(page.animation().equals("dark") ? "working" : "dark").clock(page.clock());
            default -> page;
        };
    }

    private int index(String motion) {
        var entry = api.worldModel(MODEL, NATIVE).orElseThrow(() -> new IllegalStateException("Native variant missing"));
        int index = entry.animationIndex(motion);
        if (index < 0) throw new IllegalArgumentException("Missing motion " + motion);
        return index;
    }

    private void place(Player p, boolean attach) {
        var animation = DisplayAnimation.looping(index("working"));
        var previous = displays.remove(p);
        if (previous != null) previous.close();
        var created = attach
            ? api.attach(owner, p, MODEL, NATIVE, animation, 1, new EntityAttachment(0, 2, 0, false, 1))
            : api.display(owner, p.getLocation().add(p.getLocation().getDirection().setY(0).multiply(2)),
                MODEL, NATIVE, animation, 1);
        displays.put(p, created);
        p.sendMessage("Machine " + created.modelId() + " " + (attach ? "attached" : "placed"));
    }

    @EventHandler public void quit(PlayerQuitEvent e) { release(e.getPlayer()); }
    private void release(Player p) {
        var menu = menus.remove(p);
        if (menu != null) menu.close();
        var display = displays.remove(p);
        if (display != null) display.close();
    }
    @Override public void close() {
        HandlerList.unregisterAll(this);
        List.copyOf(menus.keySet()).forEach(this::release);
        List.copyOf(displays.keySet()).forEach(this::release);
        sources.forEach(ModelResources::close);
        sources.clear();
    }
}

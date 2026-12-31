package lab.modelcore;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.ModelInfo;
import lab.modelcore.api.ModelImage;
import lab.modelcore.api.RenderItem;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.World;

/** CE-shaped item commands backed by the public ModelCore carrier API. */
final class ItemCommand {
    private static final List<String> MODES = List.of("get", "give", "component", "image", "ce");
    private final ModelCoreRuntime runtime;

    ItemCommand(ModelCoreRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    private static boolean allowed(CommandSender sender, String mode) {
        return switch (mode) {
            case "get" -> sender.hasPermission(ModelCorePermissions.ITEM_GET);
            case "give" -> sender.hasPermission(ModelCorePermissions.ITEM_GIVE);
            default -> true;
        };
    }

    static List<String> modes(CommandSender sender) {
        return MODES.stream().filter(mode -> allowed(sender, mode)).toList();
    }

    boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ModelCorePermissions.ITEM)) {
            error(sender, "没有获取模型物品的权限。");
            return true;
        }
        if (args.length == 0) {
            help(sender);
            return true;
        }
        String mode = args[0].toLowerCase(Locale.ROOT);
        if (!allowed(sender, mode)) {
            error(sender, mode.equals("get") ? "没有给自己发放模型物品的权限。" : "没有给指定玩家发放模型物品的权限。");
            return true;
        }
        return switch (mode) {
            case "get" -> get(sender, args);
            case "give" -> give(sender, args);
            case "component" -> component(sender, args);
            case "image" -> image(sender, args);
            case "ce" -> craftEngine(sender, args);
            default -> { help(sender); yield true; }
        };
    }

    private boolean get(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            error(sender, "item get 只能由玩家执行。控制台请使用 /modelcore item give <玩家> <模型ID>。");
            return true;
        }
        if (args.length < 2 || args.length > 4) {
            error(sender, "/modelcore item get <模型ID> [动作] [数量]");
            return true;
        }
        return giveStack(sender, player, args[1], args.length > 2 ? args[2] : null,
            args.length > 3 ? args[3] : null);
    }

    private boolean give(CommandSender sender, String[] args) {
        if (args.length < 3 || args.length > 5) {
            error(sender, "/modelcore item give <玩家> <模型ID> [动作] [数量]");
            return true;
        }
        Player player = Bukkit.getPlayerExact(args[1]);
        if (player == null) {
            error(sender, "没有找到在线玩家 " + args[1] + "。");
            return true;
        }
        if (RuntimeThreads.REGIONS && !Bukkit.isOwnedByCurrentRegion(player)) {
            if (!(sender instanceof org.bukkit.command.ConsoleCommandSender)) {
                error(sender, "无法跨区域同步核验发放权限。请由控制台执行 item give。");
                return true;
            }
            if (!RuntimeThreads.later(runtime.plugin(), player, () ->
                giveStack(sender, player, args[2], args.length > 3 ? args[3] : null,
                    args.length > 4 ? args[4] : null))) error(sender, "玩家已离线，无法发放物品。");
            return true;
        }
        return giveStack(sender, player, args[2], args.length > 3 ? args[3] : null,
            args.length > 4 ? args[4] : null);
    }

    private boolean giveStack(CommandSender sender, Player player, String id, String clipRaw, String amountRaw) {
        int amount;
        try {
            amount = amountRaw == null ? 1 : Integer.parseInt(amountRaw);
            if (amount < 1 || amount > 99) throw new NumberFormatException();
        } catch (NumberFormatException error) {
            error(sender, "数量必须是 1–99 的整数。");
            return true;
        }
        RenderItem rendered;
        try {
            rendered = render(player.getWorld(), id, clipRaw, false);
        } catch (IllegalArgumentException | IllegalStateException error) {
            error(sender, diagnostic(error));
            return true;
        }
        ItemStack stack = rendered.itemStack();
        stack.setAmount(amount);
        var leftovers = player.getInventory().addItem(stack);
        int inserted = amount;
        for (ItemStack left : leftovers.values()) inserted -= left.getAmount();
        sender.sendMessage(Component.text("已发放 " + rendered.model().name() + " ×" + inserted
            + (inserted < amount ? "，背包空间不足，剩余 " + (amount - inserted) + " 个。" : "。"),
            inserted == amount ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
        return true;
    }

    private boolean component(CommandSender sender, String[] args) {
        if (args.length < 2 || args.length > 3) {
            error(sender, "/modelcore item component <模型ID> [动作]");
            return true;
        }
        World context = sender instanceof Player p ? p.getWorld() : Bukkit.getWorlds().stream().findFirst().orElse(null);
        if (context == null) {
            error(sender, "需要一个已加载的世界来生成物品载体。");
            return true;
        }
        try {
            RenderItem rendered = render(context, args[1], args.length == 3 ? args[2] : null, true);
            sender.sendMessage(rendered.component()
                .append(Component.text("  悬停查看载体字段，点击复制", NamedTextColor.GRAY)));
            sender.sendMessage(Component.text("CraftEngine 静态定义（可复制）", NamedTextColor.AQUA));
            sender.sendMessage(Component.text(rendered.craftEngineDefinition(), NamedTextColor.GRAY));
        } catch (IllegalArgumentException | IllegalStateException error) {
            error(sender, diagnostic(error));
        }
        return true;
    }

    private boolean craftEngine(CommandSender sender, String[] args) {
        if (args.length < 2 || args.length > 3) {
            error(sender, "/modelcore item ce <模型ID> [动作]");
            return true;
        }
        ModelInfo model = runtime.api().model(args[1]).orElse(null);
        if (model == null) {
            error(sender, "没有这个模型。输入 /modelcore catalog list 查看可用 ID。");
            return true;
        }
        if (args.length == 3 && model.animationIndex(args[2]) < 0) {
            error(sender, "没有这个动作。输入 /modelcore catalog info " + model.id() + " 查看可用动作。");
            return true;
        }
        sender.sendMessage(Component.text("CraftEngine 静态 item_model 定义（不包含 ModelCore 动画时钟）", NamedTextColor.AQUA));
        sender.sendMessage(Component.text("items:\n  modelcore:" + model.id().toLowerCase(Locale.ROOT)
            + ":\n    material: paper\n    item_model: " + model.itemModel()
            + "\n    # 动态动作请使用 ModelCoreService.renderItem(...)", NamedTextColor.GRAY));
        return true;
    }

    private boolean image(CommandSender sender, String[] args) {
        if (args.length != 2) {
            error(sender, "/modelcore item image <模型ID>");
            return true;
        }
        ModelImage image;
        try {
            image = runtime.api().image(args[1]).orElse(null);
        } catch (IllegalArgumentException invalid) {
            error(sender, "该模型的贴图路径无效，请检查模型目录中的资源名称。");
            return true;
        }
        if (image == null) {
            error(sender, runtime.api().model(args[1]).isEmpty()
                ? "没有这个模型。输入 /modelcore catalog list 查看可用 ID。"
                : "该模型没有可独立引用的文本贴图。请用 /modelcore catalog info 查看能力。");
            return true;
        }
        sender.sendMessage(Component.text("可直接粘贴到 CraftEngine 文本的 image 标签", NamedTextColor.AQUA));
        sender.sendMessage(Component.text(image.placeholder(), NamedTextColor.WHITE)
            .clickEvent(net.kyori.adventure.text.event.ClickEvent.copyToClipboard(image.placeholder())));
        if (ModelImage.supported()) {
            sender.sendMessage(Component.text("ModelCore Adventure 图像组件（资源包加载后可直接发送）", NamedTextColor.AQUA));
            sender.sendMessage(image.component());
        } else {
            sender.sendMessage(Component.text("当前服务端缺少 Adventure 图像组件，仅提供 CraftEngine 文本和配置。", NamedTextColor.YELLOW));
        }
        sender.sendMessage(Component.text("CraftEngine images 配置片段", NamedTextColor.AQUA));
        sender.sendMessage(Component.text(image.craftEngineDefinition(), NamedTextColor.GRAY));
        return true;
    }

    private RenderItem render(World world, String id, String clipRaw, boolean paused) {
        ModelInfo model = runtime.api().model(id).orElseThrow(() ->
            new IllegalArgumentException("没有这个模型。输入 /modelcore catalog list 查看可用 ID。"));
        int clip = clipRaw == null ? 0 : model.animationIndex(clipRaw);
        if (clip < 0) throw new IllegalArgumentException("没有这个动作。输入 /modelcore catalog info " + model.id() + " 查看可用动作。");
        DisplayAnimation animation = paused ? DisplayAnimation.paused(clip, 0) : DisplayAnimation.standard(clip);
        return runtime.api().renderItem(model.id(), animation, world);
    }

    private static String diagnostic(RuntimeException error) {
        String message = error.getMessage();
        if (message != null && message.contains("Grouped Native motion"))
            return "此模型由 Native 分组渲染，不能伪装成独立物品载体。请使用 /modelcore world place 或 ModelCoreService.placeNative(...)。";
        return message == null || message.isBlank() ? "模型物品生成失败。" : message;
    }

    void help(CommandSender sender) {
        if (!sender.hasPermission(ModelCorePermissions.ITEM)) return;
        sender.sendMessage(Component.text("模型物品", ModelCoreCommand.COPPER));
        if (allowed(sender, "get"))
            sender.sendMessage(Component.text("/modelcore item get <模型ID> [动作] [数量]    给自己发放完整动画物品", ModelCoreCommand.MINT));
        if (allowed(sender, "give"))
            sender.sendMessage(Component.text("/modelcore item give <玩家> <模型ID> [动作] [数量]    给在线玩家发放", ModelCoreCommand.MINT));
        sender.sendMessage(Component.text("/modelcore item component <模型ID> [动作]    输出可悬停、可复制的载体组件", ModelCoreCommand.MINT));
        sender.sendMessage(Component.text("/modelcore item image <模型ID>    输出"
            + (ModelImage.supported() ? "可直接使用的图像组件、" : "") + "CE image 文本和配置", ModelCoreCommand.MINT));
        sender.sendMessage(Component.text("/modelcore item ce <模型ID>    输出 CraftEngine 静态 item_model 定义", ModelCoreCommand.MINT));
    }

    List<String> complete(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ModelCorePermissions.ITEM)) return List.of();
        if (args.length <= 1) return filter(modes(sender), args.length == 0 ? "" : args[0]);
        String mode = args[0].toLowerCase(Locale.ROOT);
        if (!MODES.contains(mode) || !allowed(sender, mode)) return List.of();
        if (mode.equals("give") && args.length == 2)
            return filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[1]);
        int modelIndex = mode.equals("give") ? 2 : 1;
        if (args.length == modelIndex + 1) {
            var ids=runtime.catalog().ids();
            if(mode.equals("image") && !runtime.api().current().build().details().isEmpty())
                ids=runtime.api().modelsWith("text_image").stream().map(ModelInfo::id).toList();
            return filter(ids, args[modelIndex]);
        }
        if ((mode.equals("get") || mode.equals("give") || mode.equals("component") || mode.equals("ce"))
            && args.length == modelIndex + 2) {
            ModelInfo info = runtime.api().model(args[modelIndex]).orElse(null);
            return info == null ? List.of() : filter(info.animations(), args[args.length - 1]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> values, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(lower)).toList();
    }

    private static void error(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text, NamedTextColor.RED));
    }
}

package lab.modelcore;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.command.CommandSender;

/** Routes the user-facing command groups. The grouped surface is the only supported command syntax. */
final class ModelCoreCommand {
    static final TextColor COPPER = TextColor.color(0xFFC78D);
    static final TextColor MINT = TextColor.color(0x9CE2D2);
    private static final List<String> PREVIEW = List.of("menu", "grid", "chest", "dialog", "camera", "player", "wardrobe", "stop");
    private static final List<String> CATALOG = List.of("list", "info");
    private static final List<String> ADMIN = List.of("reload", "convert");
    private final PreviewCommand preview;
    private final WorldCommand world;
    private final AdminCommand admin;
    private final ItemCommand item;

    ModelCoreCommand(PreviewCommand preview, WorldCommand world, AdminCommand admin, ItemCommand item) {
        this.preview = preview;
        this.world = world;
        this.admin = admin;
        this.item = item;
    }

    boolean execute(CommandSender sender, String[] args) {
        if (args.length == 0) return preview.execute(sender, new String[]{preview.available("menu")?"menu":"list"});
        String command = args[0].toLowerCase(Locale.ROOT);
        return switch (command) {
            case "preview" -> preview(sender, args);
            case "catalog" -> catalog(sender, args);
            case "item" -> item(sender, args);
            case "world" -> world(sender, args);
            case "admin" -> admin(sender, args);
            case "help" -> help(sender, args);
            default -> unknown(sender);
        };
    }

    private boolean item(CommandSender sender, String[] args) {
        if (args.length == 1) return item.execute(sender, new String[0]);
        return item.execute(sender, drop(args));
    }

    private boolean preview(CommandSender sender, String[] args) {
        if (args.length == 1) return preview.execute(sender, new String[]{"menu"});
        String mode = args[1].toLowerCase(Locale.ROOT);
        if (!PREVIEW.contains(mode)) return preview.execute(sender, prefix(args, "chest"));
        return preview.execute(sender, drop(args));
    }

    private boolean catalog(CommandSender sender, String[] args) {
        if (args.length == 1) return preview.execute(sender, new String[]{"list"});
        if (args.length == 2 && args[1].equalsIgnoreCase("list"))
            return preview.execute(sender, new String[]{"list"});
        if (args.length == 3 && args[1].equalsIgnoreCase("info"))
            return preview.execute(sender, new String[]{"info", args[2]});
        sender.sendMessage(Component.text("用法  /modelcore catalog list  或  /modelcore catalog info <模型ID>", NamedTextColor.RED));
        return true;
    }

    private boolean world(CommandSender sender, String[] args) {
        if (args.length > 1 && (args[1].equalsIgnoreCase("place") || args[1].equalsIgnoreCase("clear")))
            return world.execute(sender, drop(args));
        sender.sendMessage(Component.text("用法  /modelcore world <place|clear>。输入 /modelcore help world 查看详情。", NamedTextColor.RED));
        return true;
    }

    private boolean admin(CommandSender sender, String[] args) {
        if (args.length == 2 && ADMIN.contains(args[1].toLowerCase(Locale.ROOT)))
            return admin.execute(sender, new String[]{args[1]});
        sender.sendMessage(Component.text("用法  /modelcore admin <reload|convert>", NamedTextColor.RED));
        return true;
    }

    private static boolean unknown(CommandSender sender) {
        sender.sendMessage(Component.text("未知命令。输入 /modelcore help 查看可用命令。", NamedTextColor.RED));
        return true;
    }

    private boolean help(CommandSender sender, String[] args) {
        if (args.length == 1) {
            sender.sendMessage(Component.text("ModelCore  ·  按任务组织的命令", COPPER));
            if (sender.hasPermission(ModelCorePermissions.PREVIEW)) {
                if(preview.available("player")) sender.sendMessage(Component.text("/modelcore preview [视图] [模型ID] [动作]", MINT)
                    .append(Component.text("    打开模型、玩家和时装预览", NamedTextColor.GRAY)));
                sender.sendMessage(Component.text("/modelcore catalog <list|info>", MINT)
                    .append(Component.text("    查目录和模型能力", NamedTextColor.GRAY)));
            }
            if (sender.hasPermission(ModelCorePermissions.WORLD))
                sender.sendMessage(Component.text("/modelcore world <place|clear>", MINT)
                    .append(Component.text("    放置或清理世界模型", NamedTextColor.GRAY)));
            if (sender.hasPermission(ModelCorePermissions.RELOAD))
                sender.sendMessage(Component.text("/modelcore admin <reload|convert>", MINT)
                    .append(Component.text("    管理目录和资源包", NamedTextColor.GRAY)));
            if (sender.hasPermission(ModelCorePermissions.ITEM))
                sender.sendMessage(Component.text("/modelcore item <" + String.join("|", ItemCommand.modes(sender)) + ">", MINT)
                    .append(Component.text("    获取模型物品和 CraftEngine 片段", NamedTextColor.GRAY)));
            sender.sendMessage(Component.text("/modelcore help <" + (preview.available("player") ? "preview|" : "")
                + "catalog|item|world|admin>", COPPER));
            return true;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "preview" -> preview.help(sender);
            case "catalog" -> catalogHelp(sender);
            case "item" -> item.help(sender);
            case "world" -> world.help(sender);
            case "admin" -> admin.help(sender);
            default -> sender.sendMessage(Component.text("帮助分组可选 preview、catalog、item、world、admin。", NamedTextColor.RED));
        }
        return true;
    }

    private static void catalogHelp(CommandSender sender) {
        if (!sender.hasPermission(ModelCorePermissions.PREVIEW)) return;
        sender.sendMessage(Component.text("模型目录", COPPER));
        sender.sendMessage(Component.text("/modelcore catalog list    列出模型、动作和时装 ID", MINT));
        sender.sendMessage(Component.text("/modelcore catalog info <模型ID>    查看后端、动作时长和展示预算", MINT));
    }

    List<String> complete(CommandSender sender, String[] args) {
        List<String> root = rootNames(sender::hasPermission, preview.available("player"));
        if (args.length == 0) return root;
        String command = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 1) return root.stream().filter(value -> value.startsWith(command)).toList();
        return switch (command) {
            case "preview" -> completePreview(sender, args);
            case "catalog" -> completeCatalog(sender, args);
            case "item" -> completeItem(sender, args);
            case "world" -> completeWorld(sender, args);
            case "admin" -> completeAdmin(sender, args);
            case "help" -> completeHelp(sender, args);
            default -> List.of();
        };
    }

    private List<String> completeItem(CommandSender sender, String[] args) {
        return item.complete(sender, drop(args));
    }

    private List<String> completePreview(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ModelCorePermissions.PREVIEW) || !preview.available("player")) return List.of();
        if (args.length == 2) {
            ArrayList<String> choices = new ArrayList<>(PREVIEW.stream().filter(preview::available).toList());
            if (preview.available("chest")) choices.addAll(preview.previews().ids());
            return filter(choices, args[1]);
        }
        if (!PREVIEW.contains(args[1].toLowerCase(Locale.ROOT)) && !preview.available("chest")) return List.of();
        if (!PREVIEW.contains(args[1].toLowerCase(Locale.ROOT)))
            return filter(PreviewCommand.clipChoices(preview.previews(), args[1]), args[args.length - 1]);
        return preview.complete(sender, drop(args));
    }

    private List<String> completeCatalog(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ModelCorePermissions.PREVIEW)) return List.of();
        if (args.length == 2) return filter(CATALOG, args[1]);
        if (args.length == 3 && args[1].equalsIgnoreCase("info"))
            return filter(preview.catalog().ids(), args[2]);
        return List.of();
    }

    private List<String> completeWorld(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ModelCorePermissions.WORLD)) return List.of();
        if (args.length == 2) return filter(List.of("place", "clear"), args[1]);
        if (args[1].equalsIgnoreCase("place") || args[1].equalsIgnoreCase("clear"))
            return world.complete(sender, drop(args));
        return List.of();
    }

    private List<String> completeAdmin(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ModelCorePermissions.RELOAD) || args.length != 2) return List.of();
        return filter(ADMIN, args[1]);
    }

    private List<String> completeHelp(CommandSender sender, String[] args) {
        if (args.length != 2) return List.of();
        ArrayList<String> choices = new ArrayList<>();
        if (sender.hasPermission(ModelCorePermissions.PREVIEW)) {
            if (preview.available("player")) choices.add("preview");
            choices.add("catalog");
        }
        if (sender.hasPermission(ModelCorePermissions.ITEM)) choices.add("item");
        if (sender.hasPermission(ModelCorePermissions.WORLD)) choices.add("world");
        if (sender.hasPermission(ModelCorePermissions.RELOAD)) choices.add("admin");
        return filter(choices, args[1]);
    }

    private static List<String> filter(List<String> values, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(lower)).toList();
    }

    private static String[] drop(String[] args) {
        return Arrays.copyOfRange(args, 1, args.length);
    }

    private static String[] prefix(String[] args, String value) {
        String[] result = new String[args.length];
        result[0] = value;
        System.arraycopy(args, 1, result, 1, args.length - 1);
        return result;
    }

    static List<String> rootNames(Predicate<String> hasPermission) {
        return rootNames(hasPermission, true);
    }

    static List<String> rootNames(Predicate<String> hasPermission, boolean gui) {
        ArrayList<String> names = new ArrayList<>();
        if (hasPermission.test(ModelCorePermissions.PREVIEW)) {
            if (gui) names.add("preview");
            names.add("catalog");
        }
        if (hasPermission.test(ModelCorePermissions.ITEM)) names.add("item");
        if (hasPermission.test(ModelCorePermissions.WORLD)) names.add("world");
        if (hasPermission.test(ModelCorePermissions.RELOAD)) names.add("admin");
        names.add("help");
        return List.copyOf(names);
    }
}

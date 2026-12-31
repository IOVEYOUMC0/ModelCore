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
    private static final List<String> WORLD = List.of("place", "follow", "clear");
    private final RuntimeModules modules;
    private final PreviewCommand preview;
    private final WorldCommand world;
    private final AdminCommand admin;
    private final ItemCommand item;
    private final PackCommand pack;

    ModelCoreCommand(PreviewCommand preview, WorldCommand world, AdminCommand admin, ItemCommand item) {
        this(preview,world,admin,item,RuntimeModules.DEFAULTS);
    }

    static ModelCoreCommand create(ModelCoreRuntime runtime,AdminCommand admin,RuntimeModules flags) {
        boolean catalog=flags.on(RuntimeModules.Key.CATALOG) || flags.on(RuntimeModules.Key.PREVIEW);
        return new ModelCoreCommand(catalog?new PreviewCommand(runtime):null,
            flags.on(RuntimeModules.Key.WORLD)?new WorldCommand(runtime):null,admin,
            flags.on(RuntimeModules.Key.ITEMS)?new ItemCommand(runtime):null,flags);
    }

    private ModelCoreCommand(PreviewCommand preview,WorldCommand world,AdminCommand admin,ItemCommand item,RuntimeModules flags) {
        modules=flags;
        this.preview = preview;
        this.world = world;
        this.admin = admin;
        this.pack = admin!=null && flags.on(RuntimeModules.Key.CONVERTER)?new PackCommand(admin):null;
        this.item = item;
    }

    private boolean registered(String name) {
        return switch(name) {
            case "preview" -> modules.on(RuntimeModules.Key.PREVIEW);
            case "catalog" -> modules.on(RuntimeModules.Key.CATALOG);
            case "item" -> modules.on(RuntimeModules.Key.ITEMS);
            case "world" -> modules.on(RuntimeModules.Key.WORLD);
            case "pack" -> pack!=null;
            case "compat" -> admin!=null && admin.privateTrials();
            case "render" -> admin!=null && admin.runtime()!=null && !RuntimeThreads.REGIONS;
            default -> true;
        };
    }

    boolean execute(CommandSender sender, String[] args) {
        if(args.length==0) {
            if(!(sender instanceof org.bukkit.entity.Player) || !sender.hasPermission(ModelCorePermissions.PREVIEW))
                return help(sender,new String[]{"help"});
            if(registered("preview") && preview.available("menu")) return preview.execute(sender,new String[]{"menu"});
            if(registered("catalog")) return preview.execute(sender,new String[]{"list"});
            return help(sender,new String[]{"help"});
        }
        String command = args[0].toLowerCase(Locale.ROOT);
        if(!registered(command)) {
            if(command.equals("compat") && admin!=null && sender instanceof org.bukkit.entity.Player)
                return admin.trialUnavailable(sender);
            return unknown(sender);
        }
        return switch (command) {
            case "preview" -> preview(sender, args);
            case "catalog" -> catalog(sender, args);
            case "item" -> item(sender, args);
            case "world" -> world(sender, args);
            case "pack" -> pack.execute(sender,drop(args));
            case "admin" -> admin.execute(sender, drop(args));
            case "compat" -> admin.compatibility(sender, drop(args));
            case "render" -> RenderCommand.execute(admin.runtime(),sender,drop(args));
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
        sender.sendMessage(Component.text(message("router.catalog-usage"), NamedTextColor.RED));
        return true;
    }

    private boolean world(CommandSender sender, String[] args) {
        if (args.length > 1 && WORLD.contains(args[1].toLowerCase(Locale.ROOT)))
            return world.execute(sender, drop(args));
        sender.sendMessage(Component.text(message("router.world-usage"), NamedTextColor.RED));
        return true;
    }

    private String message(String key) {
        return admin==null?LanguageMessages.builtin(key):admin.message(key);
    }

    private boolean unknown(CommandSender sender) {
        sender.sendMessage(Component.text(message("router.unknown"), NamedTextColor.RED));
        return true;
    }

    private List<String> topics(CommandSender sender) {
        boolean gui=registered("preview") && sender.hasPermission(ModelCorePermissions.PREVIEW)
            && preview!=null && preview.available("player");
        var names=new ArrayList<>(rootNames(sender::hasPermission,gui));
        names.remove("help");
        names.removeIf(name->!registered(name));
        if(registered("compat") && sender instanceof org.bukkit.entity.Player) names.add("compat");
        if(registered("render") && RenderCommand.available(admin.runtime(),sender)) names.add("render");
        if(registered("pack") && sender.hasPermission(ModelCorePermissions.RELOAD)) names.add("pack");
        return names;
    }

    private boolean help(CommandSender sender, String[] args) {
        var topics=topics(sender);
        if(args.length==1) {
            sender.sendMessage(Component.text(message("router.title"),COPPER));
            for(String topic:topics) {
                String usage=message("router."+topic);
                if(topic.equals("item")) usage=usage.replace("%modes%",String.join("|",ItemCommand.modes(sender)));
                sender.sendMessage(Component.text(usage,MINT));
            }
            if(!topics.isEmpty()) sender.sendMessage(Component.text("/mcore help <"+String.join("|",topics)+">",COPPER));
            return true;
        }
        String topic=args[1].toLowerCase(Locale.ROOT);
        if(args.length!=2 || !topics.contains(topic)) return unknown(sender);
        switch(topic) {
            case "preview" -> preview.help(sender);
            case "catalog" -> sender.sendMessage(Component.text(message("router.catalog-usage"),MINT));
            case "item" -> item.help(sender);
            case "world" -> world.help(sender);
            case "admin" -> admin.help(sender);
            case "compat" -> sender.sendMessage(Component.text(message("compat.player-help"),MINT));
            case "render" -> sender.sendMessage(Component.text(message("render.help"),MINT));
            case "pack" -> pack.help(sender);
            default -> { return unknown(sender); }
        }
        return true;
    }

    List<String> complete(CommandSender sender, String[] args) {
        if (args.length<=1) {
            var root=topics(sender);
            root.add("help");
            return args.length==0?List.copyOf(root):filter(root,args[0]);
        }
        String command = args[0].toLowerCase(Locale.ROOT);
        if(!registered(command)) return List.of();
        return switch (command) {
            case "preview" -> completePreview(sender, args);
            case "catalog" -> completeCatalog(sender, args);
            case "item" -> completeItem(sender, args);
            case "world" -> completeWorld(sender, args);
            case "admin" -> admin.complete(sender, drop(args));
            case "pack" -> pack.complete(sender,drop(args));
            case "render" -> filter(RenderCommand.choices(admin.runtime(),sender,drop(args)),args[args.length-1]);
            case "compat" -> sender instanceof org.bukkit.entity.Player && args.length == 2
                ? filter(sender.hasPermission(ModelCorePermissions.WORLD)?List.of("show","reset"):List.of("reset"),args[1])
                : List.of();
            case "help" -> args.length==2?filter(topics(sender),args[1]):List.of();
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
        if (args.length == 2) return filter(sender instanceof org.bukkit.entity.Player ? WORLD : List.of("clear"), args[1]);
        if (WORLD.contains(args[1].toLowerCase(Locale.ROOT)))
            return world.complete(sender, drop(args));
        return List.of();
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

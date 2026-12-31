package lab.modelcore;

import static lab.modelcore.ModelCoreCommand.COPPER;
import static lab.modelcore.ModelCoreCommand.MINT;

import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** The {@code /modelcore world} module for fixed and host-following previews. */
final class WorldCommand {
    private static final List<String> SPEEDS = List.of("1", "0.25", "0.5", "0.75", "1.5", "2", "3", "0");
    private final ModelCoreRuntime runtime;

    WorldCommand(ModelCoreRuntime runtime) {
        this.runtime = runtime;
    }

    private static void error(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text, NamedTextColor.RED));
    }

    boolean execute(CommandSender sender, String[] args) {
        if (RuntimeThreads.REGIONS) {
            sender.sendMessage(runtime.message("folia.restricted"));
            return true;
        }
        if (sender instanceof Player player) RuntimeThreads.requireEntity(player);
        Catalog catalog = runtime.catalog();
        WorldPreview world = runtime.world();
        if (!sender.hasPermission(ModelCorePermissions.WORLD)) {
            error(sender, "没有使用世界预览的权限。");
            return true;
        }
        // The action is distinct from the model ID. "place clear all" can name a model and clip.
        if (args.length > 0 && args[0].equalsIgnoreCase("clear")) {
            boolean all = args.length == 2 && args[1].equalsIgnoreCase("all");
            if (!all && (args.length != 1 || !(sender instanceof Player))) {
                help(sender);
                return true;
            }
            if (all && !sender.hasPermission(ModelCorePermissions.WORLD_CLEAR_ALL)) {
                error(sender, "没有清除全部世界预览的权限。");
                return true;
            }
            int count = world.clear(all ? null : ((Player) sender).getUniqueId());
            sender.sendMessage(Component.text("已移除 " + count + " 个世界预览。", MINT));
            return true;
        }
        boolean follow = args.length>0 && args[0].equalsIgnoreCase("follow");
        if (args.length < 2 || args.length > 5 || !follow && !args[0].equalsIgnoreCase("place")) {
            help(sender);
            return true;
        }
        if (!(sender instanceof Player player)) {
            error(sender, "世界预览只能由玩家放置。");
            return true;
        }
        if (!runtime.api().current().packs().ready(player)) {
            error(sender, "请先成功加载当前版本的模型资源包。");
            return true;
        }
        int index = catalog.find(args[1]);
        if (index < 0) {
            error(sender, "没有这个模型。输入 /modelcore catalog list 查看可用 ID。");
            return true;
        }
        Catalog.Model model = catalog.get(index);
        int clip = args.length > 2 ? model.clip(args[2]) : 0;
        if (clip < 0) {
            PreviewCommand.noClip(sender, model);
            return true;
        }
        boolean pair = follow && args.length > 3 && !args[3].equals("-");
        int walk = pair ? model.clip(args[3]) : -1;
        if (pair && (walk<0 || walk==clip || model.clips().isEmpty())) {
            error(sender,"跟随预览需要两个不同的已导出动作。只填一个动作可一直循环播放。");
            return true;
        }
        int speed = !follow && args.length > 3 ? WorldTag.speed(args[3]) : 0;
        if (speed < 0) {
            error(sender, "速度可选 " + String.join("、", SPEEDS) + "，0 为暂停。");
            return true;
        }
        float scale = args.length > 4 ? scale(args[4]) : 1;
        if (scale == 0) {
            error(sender, "缩放范围为 " + WorldPreview.MIN_SCALE + " 到 " + (int) WorldPreview.MAX_SCALE + "。");
            return true;
        }
        var rig=runtime.api().current().build().rigs().get(model.id());
        try {
            boolean created=follow ? world.follow(runtime.api(),player,model,clip,walk,scale)
                : world.place(player, model, clip, speed, scale,rig);
            if (!created) {
                error(sender, "每人最多放置 " + WorldPreview.LIMIT + " 个，先用 /modelcore world clear 清除。");
                return true;
            }
        } catch(IllegalArgumentException | IllegalStateException e) {
            error(sender,"无法放置展示实体。"+e.getMessage());
            return true;
        }
        String name = clip < model.clips().size() ? model.clips().get(clip) : "动作 " + clip;
        if(walk>=0) name+=" ↔ "+model.clips().get(walk);
        sender.sendMessage(Component.text((follow?"已跟随 ":"已放置 ") + model.name() + "  ·  " + name+
                (rig==null?"":"  ·  Native × "+rig.groups()), COPPER)
            .append(Component.text("    /modelcore world clear 移除", MINT)));
        return true;
    }

    static float scale(String raw) {
        if (!raw.matches("[0-9]{1,2}(\\.[0-9]{1,3})?|\\.[0-9]{1,3}")) return 0;
        float value = Float.parseFloat(raw);
        return value < WorldPreview.MIN_SCALE || value > WorldPreview.MAX_SCALE ? 0 : value;
    }

    void help(CommandSender sender) {
        if (!sender.hasPermission(ModelCorePermissions.WORLD)) return;
        if (sender instanceof Player) {
            sender.sendMessage(Component.text("/modelcore world place <模型ID> [动作] [速度] [缩放]    在面前放置模型", MINT));
            sender.sendMessage(Component.text("/modelcore world follow <模型ID> [待机动作] [移动动作] [缩放]    在身旁跟随，移动时切换动作", MINT));
            sender.sendMessage(Component.text("/modelcore world follow <模型ID> <动作> - <缩放>    单动作循环跟随", MINT));
            sender.sendMessage(Component.text("/modelcore world clear    移除自己的放置和跟随预览", MINT));
        }
        if (sender.hasPermission(ModelCorePermissions.WORLD_CLEAR_ALL)) {
            sender.sendMessage(Component.text("/modelcore world clear all    移除全部世界模型", MINT));
        }
    }

    List<String> complete(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ModelCorePermissions.WORLD) || args.length < 2) return List.of();
        Catalog catalog = runtime.catalog();
        boolean clear = args[0].equalsIgnoreCase("clear");
        List<String> choices;
        if (args.length == 2 && clear) {
            choices = sender.hasPermission(ModelCorePermissions.WORLD_CLEAR_ALL) ? List.of("all") : List.of();
        } else if (args.length == 2) {
            choices = sender instanceof Player ? catalog.ids() : List.of();
        } else if (clear || !(sender instanceof Player)) return List.of();
        else choices = switch (args.length) {
            case 3 -> PreviewCommand.clipChoices(catalog, args[1]);
            case 4 -> args[0].equalsIgnoreCase("follow") ? walkChoices(catalog,args[1],args[2]) : SPEEDS;
            case 5 -> List.of("1", "0.5", "2", "4");
            default -> List.of();
        };
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        return choices.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }

    private static List<String> walkChoices(Catalog catalog,String id,String idle) {
        int index=catalog.find(id);
        if(index<0) return List.of();
        var model=catalog.get(index);
        int slot=model.clip(idle);
        if(slot<0) return List.of();
        var choices=new java.util.ArrayList<String>();
        for(String clip:PreviewCommand.clipChoices(catalog,id)) {
            int walk=model.clip(clip);
            if(walk!=slot) choices.add(clip.equals("-")?Integer.toString(walk):clip);
        }
        choices.add("-");
        return choices;
    }
}

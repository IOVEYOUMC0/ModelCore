package lab.modelcore;

import static lab.modelcore.ModelCoreCommand.COPPER;
import static lab.modelcore.ModelCoreCommand.MINT;

import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;
import lab.modelcore.PreviewViews.Target;
import lab.modelcore.PreviewViews.View;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

/** Commands that choose a catalog entry and open one of ModelCore's preview surfaces. */
final class PreviewCommand {
    static final List<String> MODES = List.of(
        "menu", "grid", "chest", "dialog", "camera", "player", "wardrobe", "stop", "list","info");
    private final ModelCoreRuntime runtime;

    PreviewCommand(ModelCoreRuntime runtime) {
        this.runtime = runtime;
    }

    Catalog catalog() {
        return runtime.catalog();
    }

    Catalog previews() {
        return runtime.sessions().catalog();
    }

    boolean available(String mode) {
        View view = view(mode);
        return view == null || runtime.sessions().supports(view);
    }

    private static View view(String mode) {
        return switch (mode.toLowerCase(Locale.ROOT)) {
            case "menu" -> View.MENU;
            case "grid" -> View.GRID;
            case "chest" -> View.CHEST;
            case "dialog", "camera" -> View.DIALOG;
            case "player" -> View.PLAYER;
            case "wardrobe" -> View.WARDROBE;
            default -> null;
        };
    }

    private static void error(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text, NamedTextColor.RED));
    }

    boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ModelCorePermissions.PREVIEW)) {
            error(sender, "没有使用模型预览的权限。");
            return true;
        }
        Catalog catalog = runtime.catalog();
        String mode = args.length == 0 ? "chest" : args[0];
        if (mode.equalsIgnoreCase("stop") && args.length == 1 && sender instanceof Player player) {
            runtime.sessions().stop(player);
            return true;
        }
        if (mode.equalsIgnoreCase("list") && args.length == 1) {
            list(sender, catalog);
            return true;
        }
        if(mode.equalsIgnoreCase("info") && args.length==2) {
            describe(sender,args[1]);
            return true;
        }
        View view = view(mode);
        if (view == null) {
            help(sender);
            return true;
        }
        if (!runtime.sessions().supports(view)) {
            error(sender, runtime.sessions().unavailable());
            return true;
        }
        Player target;
        int idArg;
        int clips = view == View.CHEST || mode.equalsIgnoreCase("dialog") ? 1 : 0;
        if (sender instanceof Player player && args.length <= 2 + clips) {
            target = player;
            idArg = 1;
        } else if (sender instanceof ConsoleCommandSender && args.length >= 2 && args.length <= 3 + clips) {
            target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                error(sender, "未找到该在线玩家。");
                return true;
            }
            idArg = 2;
        } else {
            help(sender);
            return true;
        }
        catalog = runtime.sessions().catalog();
        if (!view.player() && args.length > idArg
                && catalog.find(args[idArg]) < 0 && runtime.catalog().find(args[idArg]) >= 0) {
            error(sender, runtime.sessions().unavailable());
            return true;
        }
        int index = view == View.WARDROBE && catalog.looks() > 1 ? 1 : 0;
        if (args.length > idArg) {
            index = view.player() ? catalog.findOutfit(args[idArg]) : catalog.find(args[idArg]);
        }
        if (index < 0) {
            error(sender, "没有这个" + (view.player() ? "时装" : "模型")
                + "。输入 /modelcore catalog list 查看可用 ID。");
            return true;
        }
        Target request = new Target(view, index);
        if (args.length > idArg + 1) {
            Catalog.Model model = catalog.get(index);
            int clip = model.clip(args[idArg + 1]);
            if (clip < 0) {
                noClip(sender, model);
                return true;
            }
            request = request.play(clip);
        }
        if (RuntimeThreads.REGIONS && !Bukkit.isOwnedByCurrentRegion(target)) {
            var selected = request;
            var sessions = runtime.sessions();
            if (sessions.catalog() != catalog || !RuntimeThreads.later(runtime.plugin(), target, () -> {
                if (runtime.sessions() != sessions) return;
                if (mode.equalsIgnoreCase("camera")) sessions.camera(target, selected);
                else sessions.show(target, selected);
            })) error(sender, "预览会话已失效，请重试。");
            else sender.sendMessage("已提交预览请求。");
            return true;
        }
        if (!RuntimeThreads.REGIONS && !view.player() && runtime.api().renderMode(target)==lab.modelcore.api.RenderPlan.Mode.COMPATIBILITY) {
            RenderCommand.open(runtime,target,catalog.get(index).id());
            return true;
        }
        if (mode.equalsIgnoreCase("camera")) runtime.sessions().camera(target, request);
        else runtime.sessions().show(target, request);
        if (sender instanceof ConsoleCommandSender) {
            Catalog.Entry model = view.player() ? catalog.outfit(index) : catalog.get(index);
            sender.sendMessage(Component.text("已发送模型预览  " + mode + "  " + model.name(), MINT));
        }
        return true;
    }

    private void describe(CommandSender sender,String id) {
        var api=runtime.api();
        var model=api.model(id).orElse(null);
        if(model==null) { error(sender,"没有这个模型。输入 /modelcore catalog list 查看可用 ID。"); return; }
        var details=api.details(id).orElse(null);
        sender.sendMessage(Component.text(model.name()+"  ·  "+model.id()+"  ·  "+
            (details==null?"未提供后端信息":details.backend()),COPPER));
        sender.sendMessage(Component.text(model.itemModel()+"  ·  高度 "+model.heightBlocks()+" 格",MINT));
        for(var clip:model.animationInfo())
            sender.sendMessage(Component.text("  "+clip.index()+"  "+clip.name()+"   "+
                String.format(Locale.ROOT,"%.3f s",clip.seconds())+"  "+clip.defaultPlayback(),NamedTextColor.GRAY));
        if(details!=null) {
            sender.sendMessage(Component.text("能力  "+String.join("、",new java.util.TreeSet<>(details.capabilities())),MINT));
            sender.sendMessage(Component.text(details.capabilities().contains("needs_core_shader_for_world")
                ?"世界展示需要 ModelCore 核心着色器。":"世界展示可使用原版物品管线。",MINT));
            if ("ray".equals(details.backend()) && model.animationInfo().stream().anyMatch(clip -> clip.seconds()>0))
                sender.sendMessage(Component.text("原版发光描边使用默认动作时钟，不能跟随自定义起点、变速或暂停。", NamedTextColor.YELLOW));
            if (details.capabilities().contains("native_frames"))
                sender.sendMessage(Component.text("支持按观察者选择单实体切帧，暂停和非兼容动作使用多部件。", NamedTextColor.GRAY));
            if (details.capabilities().contains("vanilla_world")) {
                sender.sendMessage(Component.text("投影取决于客户端光影包的实体阴影设置。", NamedTextColor.GRAY));
                if (details.capabilities().contains("translucent_texture"))
                    sender.sendMessage(Component.text("贴图含半透明像素。若显示异常，请检查光影包的半透明实体选项。", NamedTextColor.YELLOW));
            }
        }
        api.nativeMotion(id).ifPresent(info->sender.sendMessage(Component.text(String.format(Locale.ROOT,
            "Native 实体 %d 个，其中 %d 个运动。%.1f 格内约 %.1f 次更新/秒，至 %.1f 格约 %.1f 次/秒。",
            info.entities(),info.movingEntities(),info.distance()/2,info.updatesPerSecond(0),
            info.distance(),info.updatesPerSecond(info.distance())),MINT)));
        if (sender.hasPermission(ModelCorePermissions.RELOAD) && !RuntimeThreads.REGIONS) {
            var hint = Component.text(runtime.message("diagnosis.help"), NamedTextColor.GRAY);
            if (sender instanceof Player player && !DiagnosisCommand.id(model.id()).equals("—"))
                hint = hint.clickEvent(ClickEvent.suggestCommand("/modelcore admin diagnose " + player.getName() + " " + model.id() + " details"));
            sender.sendMessage(hint);
        }
    }

    private static void list(CommandSender sender, Catalog catalog) {
        sender.sendMessage(Component.text("模型图鉴  ·  共 " + catalog.size() + " 款", COPPER));
        for (int i = 0; i < catalog.size(); ++i) {
            Catalog.Model model = catalog.get(i);
            sender.sendMessage(Component.text("  " + (i + 1) + "   " + model.name(), MINT)
                .append(Component.text("    " + model.id(), NamedTextColor.GRAY))
                .append(Component.text(model.clips().isEmpty() ? "" : "    " + String.join("、", model.clips()),
                    NamedTextColor.GRAY)));
        }
        sender.sendMessage(Component.text("试衣间  ·  共 " + (catalog.looks() - 1) + " 套", COPPER));
        for (int i = 0; i < catalog.looks(); ++i) {
            Catalog.Outfit look = catalog.outfit(i);
            sender.sendMessage(Component.text("  " + look.name(), MINT)
                .append(Component.text("    " + look.id(), NamedTextColor.GRAY)));
        }
    }

    static void noClip(CommandSender sender, Catalog.Model model) {
        error(sender, "没有这个动作。" + (model.clips().isEmpty() ? "请输入 0–" + (WorldTag.CLIPS - 1) + " 的动作序号。"
            : "可用动作  " + String.join("、", model.clips())));
    }

    static List<String> clipChoices(Catalog catalog, String id) {
        int index = catalog.find(id);
        List<String> clips = index < 0 ? List.of() : catalog.get(index).clips();
        return IntStream.range(0, clips.size())
            .mapToObj(i -> clips.get(i).matches("\\S+") ? clips.get(i) : "" + i).toList();
    }

    void help(CommandSender sender) {
        if (!sender.hasPermission(ModelCorePermissions.PREVIEW)) return;
        if (!available("player")) {
            sender.sendMessage(Component.text(runtime.sessions().unavailable(), MINT));
            return;
        }
        String suffix = sender instanceof ConsoleCommandSender ? " <在线玩家> [模型ID]" : " [模型ID]";
        sender.sendMessage(Component.text("模型预览", COPPER));
        if (available("chest")) {
            sender.sendMessage(Component.text("/modelcore preview [模型ID] [动作]    快速打开箱子预览", MINT));
            sender.sendMessage(Component.text("/modelcore preview menu" + suffix + "    模型中心", MINT));
            sender.sendMessage(Component.text("/modelcore preview grid" + suffix + "    多款模型图鉴", MINT));
            sender.sendMessage(Component.text("/modelcore preview chest" + suffix + " [动作]    箱子预览", MINT));
            sender.sendMessage(Component.text("/modelcore preview dialog" + suffix + " [动作]    原版 Dialog 单款预览", MINT));
            sender.sendMessage(Component.text("/modelcore preview camera" + suffix + "    固定大模型工作室", MINT));
        }
        if (sender instanceof Player) sender.sendMessage(Component.text("/modelcore preview stop    结束预览交互", MINT));
        String outfit = suffix.replace("模型ID", "时装ID");
        sender.sendMessage(Component.text("/modelcore preview player" + outfit + "    玩家全身像", MINT));
        sender.sendMessage(Component.text("/modelcore preview wardrobe" + outfit + "    玩家试衣间", MINT));
        sender.sendMessage(Component.text("/modelcore catalog list    查看模型、动作和时装 ID", MINT));
        sender.sendMessage(Component.text("/modelcore catalog info <模型ID>    查看后端、动作时长和展示预算", MINT));
    }

    List<String> complete(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ModelCorePermissions.PREVIEW)) return List.of();
        Catalog catalog = runtime.sessions().catalog();
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        List<String> choices;
        if (args.length <= 1) choices = MODES.stream().filter(this::available).toList();
        else if(args[0].equalsIgnoreCase("info") && args.length==2) choices=runtime.catalog().ids();
        else if (view(args[0]) == null || !available(args[0])) return List.of();
        else if (sender instanceof ConsoleCommandSender && args.length == 2) {
            choices = Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        } else if ((sender instanceof ConsoleCommandSender && args.length == 3)
            || (sender instanceof Player && args.length == 2)) {
            choices = view(args[0]).player() ? catalog.outfitIds() : catalog.ids();
        } else if (args.length == (sender instanceof Player ? 3 : 4)
            && (view(args[0]) == View.CHEST || args[0].equalsIgnoreCase("dialog"))) {
            choices = clipChoices(catalog, args[args.length - 2]);
        } else return List.of();
        return choices.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}

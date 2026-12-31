package lab.modelcore;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.logging.Level;
import lab.modelcore.api.ModelAnalysis;
import lab.modelcore.render.motion.MotionSettings;
import lab.modelcore.pack.PackBuilder;
import lab.modelcore.ConverterService.Mode;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Source queries and builds share the same worker. Only complete catalog builds can be installed. */
final class AdminCommand {
    private static final List<String> COMMANDS=List.of("status","paths","modules","reload","diagnose","compat","inspect","template",
        "scan","clips","check","import","nodes","pose","convert");
    private volatile List<String> sources=List.of();
    private final Plugin plugin;
    private final ModelCoreRuntime runtime;
    private final ConverterService converter;

    AdminCommand(Plugin plugin, ModelCoreRuntime runtime, ConverterService converter) {
        this.plugin = plugin;
        this.runtime = runtime;
        this.converter = converter;
    }

    private boolean enabled(String action) {
        if(runtime==null) return true;
        if(action.equals("template")) return runtime.modules().on(RuntimeModules.Key.TEMPLATES);
        if(action.equals("compat")) return runtime.modules().on(RuntimeModules.Key.WORLD) && runtime.packetDisplays();
        return !PackCommand.source(action) || runtime.modules().on(RuntimeModules.Key.CONVERTER);
    }

    boolean privateTrials() { return runtime!=null && enabled("compat"); }
    ModelCoreRuntime runtime() { return runtime; }

    // Keep unavailable trials out of suggestions, but explain an explicit request
    // before any player lookup or attempt to create a display.
    boolean trialUnavailable(CommandSender sender) {
        String reason=runtime==null?"unavailable":runtime.modules().on(RuntimeModules.Key.WORLD)
            ?"transport":"module-disabled";
        sender.sendMessage(Component.text(message("compat.failure."+reason),NamedTextColor.RED));
        return true;
    }

    String message(String key) { return runtime==null?LanguageMessages.builtin(key):runtime.message(key); }

    boolean deny(CommandSender sender) {
        sender.sendMessage(Component.text(message("admin.permission"),NamedTextColor.RED));
        return true;
    }

    static boolean validSource(String[] args) {
        return args.length>0 && switch(args[0].toLowerCase(Locale.ROOT)) {
            case "scan","check" -> args.length<=2;
            case "nodes","clips" -> args.length==2 || args.length==3;
            case "pose" -> args.length>=5;
            case "import","convert" -> args.length==1;
            default -> false;
        };
    }

    private void paths(CommandSender sender) {
        var data=ModelCoreStorage.data(plugin);
        var cache=ModelCoreStorage.cache(plugin);
        sender.sendMessage(Component.text(runtime.message("admin.paths-root",data,
            plugin.getConfig().getInt("layout-version",1)),NamedTextColor.AQUA));
        sender.sendMessage(Component.text(runtime.message("admin.paths-input",ModelCoreStorage.project(plugin),
            ModelCoreStorage.manualFolder(data)),NamedTextColor.GRAY));
        sender.sendMessage(Component.text(runtime.message("admin.paths-output",ModelCoreStorage.published(plugin),
            cache==null?"—":cache),NamedTextColor.GRAY));
    }

    private void rendering(CommandSender sender) {
        var policy=runtime.deliveryPolicy();
        sender.sendMessage(Component.text(runtime.moduleStatus(),NamedTextColor.AQUA));
        sender.sendMessage(Component.text(runtime.packetDisplays()?runtime.message("admin.network",policy.bundleSize(),
            policy.distance(),policy.vertical(),policy.hysteresis()):runtime.message("admin.bukkit"),NamedTextColor.GRAY));
        var profiles=runtime.profiles();
        for(var name:new java.util.TreeSet<>(profiles.profiles().keySet())) {
            var value=profiles.resolve(policy,"",name);
            var models=profiles.models().entrySet().stream().filter(e->e.getValue().equals(name))
                .map(java.util.Map.Entry::getKey).sorted().limit(12).toList();
            sender.sendMessage(Component.text(runtime.message("admin.render-profile",name,
                value.distance(),value.vertical(),value.hysteresis(),String.join(", ",models)),NamedTextColor.GRAY));
        }
        var motion=MotionSettings.read(plugin.getConfig());
        sender.sendMessage(Component.text(runtime.message("admin.motion",motion.policy().hz(),motion.policy().lodDistance(),
            motion.margin(),motion.policy().maxEntities(),motion.total()),NamedTextColor.GRAY));
    }

    boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ModelCorePermissions.RELOAD)) return deny(sender);
        String action=args.length==0?"":args[0].toLowerCase(Locale.ROOT);
        if(!enabled(action)) {
            if(action.equals("compat")) return trialUnavailable(sender);
            sender.sendMessage(Component.text(runtime.message("modules.disabled",action),NamedTextColor.RED));
            return true;
        }
        if(action.equals("modules") && plugin instanceof ModelCore core) {
            if(args.length==1) sender.sendMessage(Component.text(runtime.moduleStatus(),NamedTextColor.AQUA));
            else if(args.length==2 && args[1].equalsIgnoreCase("reload")) core.reloadModules(sender,null);
            else help(sender);
            return true;
        }
        if(action.equals("reload") && args.length==1 && plugin instanceof ModelCore core) {
            core.reloadModules(sender,()->run(sender,action,args));
            return true;
        }
        if (action.equals("template")) return template(sender, args);
        if(action.equals("paths") && args.length==1) { paths(sender); return true; }
        if(action.equals("status") && args.length==2 && args[1].equalsIgnoreCase("rendering") && !RuntimeThreads.REGIONS) {
            rendering(sender);
            return true;
        }
        if(action.equals("status") && args.length==2 && args[1].equalsIgnoreCase("animation") && !RuntimeThreads.REGIONS) {
            sender.sendMessage(Component.text(runtime.status(),NamedTextColor.AQUA));
            for(var line:runtime.animationStatus(sender instanceof Player viewer?viewer:null))
                sender.sendMessage(Component.text(line,NamedTextColor.GRAY));
            return true;
        }
        if (action.equals("status") && args.length==1) {
            sender.sendMessage(Component.text(runtime.status(),NamedTextColor.AQUA));
            sender.sendMessage(Component.text(runtime.moduleStatus(),NamedTextColor.AQUA));
            if (!RuntimeThreads.REGIONS) sender.sendMessage(Component.text(runtime.message("diagnosis.help"), NamedTextColor.GRAY));
            return true;
        }
        if (action.equals("diagnose")) return DiagnosisCommand.execute(plugin, runtime, sender, args);
        if (action.equals("compat")) return CompatibilityCommand.offer(runtime, sender, args);
        if (!validSource(args) && !switch(action) {
            case "inspect" -> args.length>=2 && args.length<=4;
            case "reload" -> args.length==1;
            default -> false;
        }) {
            help(sender);
            return true;
        }
        if(action.equals("inspect")) {
            try {
                var analysis=runtime.api().inspect(args[1]).orElseThrow(
                    ()->new IllegalArgumentException("未找到已编译的模型分析数据。"));
                describe(sender,analysis,args.length>2?Double.parseDouble(args[2]):1,args.length>3?args[3]:null);
            } catch(IllegalArgumentException error) {
                sender.sendMessage(Component.text(error.getMessage(),NamedTextColor.RED));
            }
            return true;
        }
        return run(sender,action,args);
    }

    private boolean run(CommandSender sender,String action,String[] args) {
        Mode mode=switch(action) {
            case "scan","clips","nodes","pose" -> Mode.QUERY;
            case "check" -> Mode.CHECK;
            case "import" -> Mode.IMPORT;
            case "reload" -> plugin.getConfig().getBoolean("converter.enabled")?Mode.CONVERT:Mode.LOAD;
            default -> Mode.CONVERT;
        };
        Path published = ModelCoreStorage.published(plugin);
        String selected=mode==Mode.CHECK && args.length==2?Catalog.physical(args[1]):null;
        Path manual=mode==Mode.LOAD?ModelCoreStorage.activeCatalog(plugin):null;
        converter.run(mode,manual,runtime.api().current().build(),selected,query(action,args),
            sender instanceof Player p ? p : null,result->{
            if(sender instanceof Player player && !RuntimeThreads.connected(plugin, player) || !sender.hasPermission(ModelCorePermissions.RELOAD)) {
                plugin.getLogger().warning("ModelCore 操作已取消，发起者离线或权限已变更。");
                return;
            }
            if(failed(sender,result)) return;
            if(mode==Mode.QUERY) sender.sendMessage(Component.text(result.summary(),NamedTextColor.AQUA));
            else if(mode==Mode.CHECK) {
                var build=result.build();
                sender.sendMessage(Component.text("试编译通过，未发布 · "+result.summary(),NamedTextColor.GREEN));
                if(selected!=null) describe(sender,build.analyses().get(build.catalog().get(build.catalog().find(selected)).id()),1,null);
                else warnings(sender,build);
            } else install(sender,published,result);
        });
        return true;
    }

    private boolean template(CommandSender sender, String[] args) {
        if (args.length < 2 || args.length > 3) {
            help(sender);
            return true;
        }
        String operation = args[1].toLowerCase(Locale.ROOT);
        try {
            switch (operation) {
                case "reload" -> {
                    sender.sendMessage(Component.text(runtime.message("template.reload_started"), NamedTextColor.GRAY));
                    runtime.reloadTemplatesAsync().whenComplete((ignored, failure) -> {
                        if (!plugin.isEnabled()) return;
                        RuntimeThreads.global(plugin, () -> {
                        if (failure == null) sender.sendMessage(Component.text(runtime.message("template.reload_success"), NamedTextColor.GREEN));
                        else {
                            var cause = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null
                                ? failure.getCause() : failure;
                            sender.sendMessage(Component.text(runtime.message("template.reload_failed", Map.of(
                                "error", cause.getMessage() == null ? cause.toString() : cause.getMessage())), NamedTextColor.RED));
                        }
                        });
                    });
                }
                case "list" -> {
                    var ids = runtime.templates().ids();
                    if (ids.isEmpty()) sender.sendMessage(Component.text(runtime.message("template.list_empty"), NamedTextColor.GRAY));
                    else sender.sendMessage(Component.text(runtime.message("template.list", Map.of("count", ids.size(), "ids", String.join(", ", ids))), NamedTextColor.AQUA));
                }
                case "info" -> {
                    if (args.length != 3) {
                        help(sender);
                        return true;
                    }
                    var template = runtime.templates().resolve(args[2], Map.of());
                    var preview = template.preview();
                    sender.sendMessage(Component.text(runtime.message("template.info", Map.of(
                        "id", args[2], "model", preview.modelId(), "canvas", preview.width() + "x" + preview.height(),
                        "size", preview.modelSize(), "background", template.background().size(),
                        "foreground", template.foreground().size())), NamedTextColor.AQUA));
                }
                default -> help(sender);
            }
        } catch (IOException | RuntimeException error) {
            sender.sendMessage(Component.text(runtime.message("template.reload_failed", Map.of("error", error.getMessage() == null ? error.toString() : error.getMessage())), NamedTextColor.RED));
        }
        return true;
    }

    private ConverterService.Query query(String action,String[] args) {
        return switch(action) {
            case "scan" -> (root,options)->{
                var models=PackBuilder.scan(root,options);
                sources=models.stream().map(PackBuilder.Model::tag).toList();
                var lines=models.stream().map(m->m.tag()+"  ["+m.options().getOrDefault("backend","ray")+"]  "+m.file()).toList();
                return page("扫描完成 · 待编译",lines,args,1);
            };
            case "nodes" -> (root,options)->page("节点列表 · "+args[1],
                PackBuilder.nodes(root,options,args[1]),args,2);
            case "clips" -> (root,options)->page("源动作列表 · "+args[1],
                PackBuilder.clips(root,options,args[1]),args,2);
            case "pose" -> (root,options)->{
                var sample=PackBuilder.pose(root,options,args[1],args[2].equals("-")?null:args[2],
                    String.join(" ",Arrays.copyOfRange(args,4,args.length)),Double.parseDouble(args[3]));
                return String.format(Locale.ROOT,"源姿态 %s · %s @ %.4f s · %s · %s%n模型坐标 (%.6f, %.6f, %.6f) 作者像素",
                    args[1],clean(sample.clip()),sample.seconds(),clean(sample.node()),sample.visible()?"可见":"隐藏",
                    sample.x(),sample.y(),sample.z());
            };
            default -> null;
        };
    }

    static String page(String title,List<String> lines,String[] args,int index) {
        int pages=Math.max(1,Math.ceilDiv(lines.size(),10));
        int number=args.length>index?Integer.parseInt(args[index]):1;
        if(number<1 || number>pages) throw new IllegalArgumentException("页码范围 1.."+pages);
        return title+" · 共 "+lines.size()+" 项 · "+number+"/"+pages+"\n"
            +lines.stream().skip((number-1)*10L).limit(10).map(AdminCommand::clean).collect(Collectors.joining("\n"));
    }

    private static String clean(String text) {
        var out=new StringBuilder();
        text.codePoints().limit(320).forEach(c->out.appendCodePoint(Character.isISOControl(c)?' ':c));
        return out.toString();
    }

    static void describe(CommandSender sender,ModelAnalysis a,double scale,String clip) {
        int index=clip==null?-1:a.model().animationIndex(clip);
        if(clip!=null && index<0) throw new IllegalArgumentException("未知动作 "+clip);
        var box=(index<0?a.bounds():a.bounds(index)).scaled(scale);
        var error=a.maxErrorAuthorPixels();
        String value=error.isEmpty()?"未知":String.format(Locale.ROOT,"%.6g px",error.getAsDouble());
        sender.sendMessage(Component.text("模型分析 "+a.model().id()+" · "+a.details().backend()+" · "+clean(a.sourceFile()),
            NamedTextColor.AQUA));
        sender.sendMessage(Component.text("方块 "+a.cubes()+" · 三角形 "+a.triangles()+" · 骨骼 "+a.bones()
            +" · 运动组 "+a.groups()+" · 全细节展示 "+a.displayCount()+" · 纹理 "+a.textureWidth()+"×"+a.textureHeight()));
        sender.sendMessage(Component.text(String.format(Locale.ROOT,"缩放 %g · %s · 宽高深 %.4f × %.4f × %.4f 格",
            scale,index<0?"全部动作":clean(a.model().animations().get(index)),box.width(),box.height(),box.depth())));
        sender.sendMessage(Component.text("采样 "+a.samples()+" · 编译探针最大误差 "+value+" · 动作 "
            +clean(String.join(", ",a.model().animations()))));
        if(a.warningCount()>0) sender.sendMessage(Component.text("诊断 "+a.warningCount()+" · "
            +String.join(" / ",a.warnings()),NamedTextColor.YELLOW));
    }

    private static void warnings(CommandSender sender,ArtifactStore.Build build) {
        int count=build.analyses().values().stream().mapToInt(ModelAnalysis::warningCount).sum();
        if(count>0) {
            sender.sendMessage(Component.text("共 "+count+" 条诊断，详见 models-report.json 或按 ID 试编译。",NamedTextColor.YELLOW));
            build.analyses().values().stream().filter(a->!a.warnings().isEmpty()).limit(3).forEach(a->
                sender.sendMessage(Component.text(a.model().id()+" · "+a.warnings().getFirst(),NamedTextColor.YELLOW)));
        }
    }

    void startup(Path folder) {
        converter.run(false, folder, result -> install(plugin.getServer().getConsoleSender(), folder, result));
    }

    void registeredBuild() {
        var target=ModelCoreStorage.published(plugin);
        converter.run(Mode.CONVERT,null,runtime.api().current().build(),null,null,
            result->install(plugin.getServer().getConsoleSender(),target,result));
    }

    private static boolean failed(CommandSender sender,ConverterService.Result result) {
        if(result.error()==null) return false;
        sender.sendMessage(Component.text("ModelCore 操作失败 · "+clean(result.error()),NamedTextColor.RED));
        return true;
    }

    private void install(CommandSender sender, Path published, ConverterService.Result result) {
        if(failed(sender,result)) { runtime.catalogFailed(); return; }
        var build = result.build();
        try {
            if (build.module() != null) build.checkUnchanged(result.staging() == null ? published : result.staging());
            var config = plugin.getConfig();
            var delivery = build.pack() == null ? null : PackPublisher.prepare(build.pack(),
                build.module() == null ? "" : config.getString("converter.resource-pack.url", ""),
                config.getString("converter.resource-pack.prompt", "ModelCore model pack"),
                config.getBoolean("converter.resource-pack.force", false));
            if (build.module() == null && build.catalog().sameAs(runtime.catalog())
                    && runtime.api().resourceVersion().isEmpty()) {
                sender.sendMessage(Component.text("ModelCore 手动目录未变化。", NamedTextColor.GREEN));
                return;
            }
            var previous = runtime.api().current();
            Runnable commit = () -> runtime.reload(build, delivery);
            if (result.staging() == null) commit.run();
            else converter.cleanup(ArtifactStore.install(result.staging(), published, commit));
            converter.published(build);
            if(!result.summary().isEmpty()) sender.sendMessage(Component.text(result.summary(),NamedTextColor.GRAY));
            if(result.staging()!=null) warnings(sender,build);
            if (runtime.api().current() == previous) {
                sender.sendMessage(Component.text("ModelCore 已提交。制品和分发配置未变化，保留当前预览和播放状态。", NamedTextColor.GREEN));
                return;
            }
            sender.sendMessage(Component.text("ModelCore 已提交。" + (delivery == null ? " 手动管理的目录。"
                : delivery.request() == null ? " 等待外部资源包管理器确认加载。" : " 玩家加载成功后开放模型。"),
                NamedTextColor.GREEN));
        } catch (IOException | RuntimeException | LinkageError error) {
            runtime.catalogFailed();
            plugin.getLogger().log(Level.SEVERE, "ModelCore 安装失败", error);
            sender.sendMessage(Component.text("ModelCore 安装失败：" + error, NamedTextColor.RED));
        }
    }

    boolean compatibility(CommandSender sender, String[] args) {
        return CompatibilityCommand.execute(runtime, sender, args);
    }

    void help(CommandSender sender) {
        if (!sender.hasPermission(ModelCorePermissions.RELOAD)) return;
        sender.sendMessage(Component.text(message("admin.status-help"),NamedTextColor.AQUA));
        sender.sendMessage(Component.text(message("admin.paths-help"),NamedTextColor.AQUA));
        sender.sendMessage(Component.text(message("admin.rendering-help"),NamedTextColor.AQUA));
        if(runtime!=null) sender.sendMessage(Component.text(runtime.message("modules.help"),NamedTextColor.AQUA));
        if(enabled("scan")) {
            sender.sendMessage(Component.text(message("admin.pack-help"),NamedTextColor.AQUA));
        }
        sender.sendMessage(Component.text(message("admin.inspect-help"),NamedTextColor.AQUA));
        if (runtime != null) {
            sender.sendMessage(Component.text(runtime.message("diagnosis.help"), NamedTextColor.AQUA));
            if(enabled("compat")) sender.sendMessage(Component.text(runtime.message("compat.help"), NamedTextColor.AQUA));
        }
        sender.sendMessage(Component.text(message("admin.reload-help"),NamedTextColor.AQUA));
        if(enabled("template")) sender.sendMessage(Component.text(runtime == null ? "/modelcore admin template <reload|list|info <ID>>    管理声明式渲染模板"
            : runtime.message("template.help"), NamedTextColor.AQUA));
    }

    List<String> complete(CommandSender sender, String[] args) {
        if (!sender.hasPermission(ModelCorePermissions.RELOAD)) return List.of();
        String action=args.length==0?"":args[0].toLowerCase(Locale.ROOT);
        List<String> choices=List.of();
        if(args.length<=1) choices=COMMANDS.stream().filter(this::enabled).toList();
        else if(!enabled(action)) return List.of();
        else if(args.length==2 && action.equals("modules")) choices=List.of("reload");
        else if(args.length==2 && action.equals("status") && !RuntimeThreads.REGIONS) choices=List.of("animation","rendering");
        else if(action.equals("diagnose")) choices=DiagnosisCommand.choices(plugin, runtime, args);
        else if(action.equals("compat")) choices=CompatibilityCommand.choices(runtime, args);
        else if(args.length==2 && action.equals("inspect")) choices=runtime.catalog().ids();
        else if(args.length==2 && action.equals("template")) choices=List.of("reload", "list", "info");
        else if(args.length==3 && action.equals("template") && args[1].equalsIgnoreCase("info")) choices=runtime.templates().ids();
        else if(args.length==2 && List.of("check","clips","nodes","pose").contains(action))
            choices=sources.isEmpty()?runtime.catalog().ids():sources;
        else if(args.length==3 && action.equals("inspect")) choices=List.of("1");
        else if(args.length==3 && action.equals("pose") || args.length==4 && action.equals("inspect")) {
            int i=runtime.catalog().find(args[1]);
            choices=i<0?List.of("-"):runtime.catalog().get(i).clips();
        }
        String prefix=args.length==0?"":args[args.length-1].toLowerCase(Locale.ROOT);
        return choices.stream().filter(value->value.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}

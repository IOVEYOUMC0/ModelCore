package lab.modelcore;

import java.util.List;
import java.util.logging.Level;
import lab.modelcore.api.ModelCoreService;
import lab.modelcore.RuntimeModules.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.ServicePriority;

public final class ModelCore extends JavaPlugin {
    private volatile ModelCoreRuntime runtime;
    private volatile boolean requireGeneratedModule;
    private volatile ModelCoreCommand command;
    private AdminCommand admin;
    private boolean changing,craftEnginePresent;
    private Exception invalidConfig;
    private PluginSettings startupSettings;
    private ModelCoreService service;
    private ConverterService converter;
    private Listener craftEngine;      // Not by its own type, its class needs CraftEngine
    private Runnable craftEngineEnd = () -> { };
    private FurnitureRuntime furniture;
    private Runnable detachFurniture;

    @Override public void onLoad() {
        try {
            saveDefaultConfig();
            startupSettings=PluginSettings.install(ModelCoreStorage.data(this));
            startupSettings.apply(getConfig());
        } catch(Exception error) {
            invalidConfig=error;
            getLogger().severe("Invalid ModelCore settings, skipping registration: "+error.getMessage());
            return;
        }
        if (RuntimeThreads.REGIONS) return;
        var ce=getServer().getPluginManager().getPlugin("CraftEngine");
        if(ce==null) return;
        craftEnginePresent=true;
        boolean provider=getConfig().getBoolean("craftengine.model-provider",true);
        boolean elements=getConfig().getBoolean("craftengine.furniture-elements",true);
        if(provider || elements) try {
            furniture=new FurnitureRuntime(this);
            detachFurniture=lab.modelcore.ce.CraftFurniture.register(furniture,ce.getPluginMeta().getVersion(),provider,elements);
        } catch(LinkageError | RuntimeException e) {
            getLogger().warning("CraftEngine "+ce.getPluginMeta().getVersion()+
                " furniture hooks unavailable, check the 26.12 API and restart: "+e);
            if(furniture!=null) furniture.close();
            furniture=null;
        }
        if(!getConfig().getBoolean("craftengine.shader-workflow",true)) return;
        try {
            requireGeneratedModule = ModelCoreStorage.needsValidation(this);
            CraftEngineShaders shaders = CraftEngineShaders.register(getDataFolder().toPath(), getLogger());
            shaders.source(() -> {
                var running = runtime;
                var module = running == null || running.api() == null ? null : running.api().current().build().module();
                if (module == null && requireGeneratedModule)
                    throw new IllegalStateException("Generated ModelCore module has not passed validation yet");
                return module;
            });
            craftEngine = shaders;
            craftEngineEnd = shaders::close;
            getLogger().info("已向 CraftEngine 注册工作流步骤 " + CraftEngineShaders.STEP);
        } catch (LinkageError | RuntimeException error) {
            // Older than 26.9.1, or this plugin was reloaded without a restart. Everything else still works.
            getLogger().log(Level.WARNING, "未能向 CraftEngine 注册工作流步骤，可以改用命令行合成器", error);
        }
    }

    @Override public void onEnable() {
        if(invalidConfig!=null) throw new IllegalArgumentException("Invalid ModelCore config.yml",invalidConfig);
        converter = new ConverterService(this);
        runtime = new ModelCoreRuntime(this,furniture!=null);
        runtime.profiles(startupSettings.profiles());
        runtime.renderPreferences().settings(RenderPreferences.Settings.read(startupSettings.values()));
        var folder = ModelCoreStorage.published(this);
        requireGeneratedModule = ModelCoreStorage.needsValidation(this);
        var file = ModelCoreStorage.activeCatalog(this);
        boolean defer = !requireGeneratedModule && ModelCoreStorage.defer(file);
        Catalog catalog = requireGeneratedModule || defer ? Catalog.defaults() : Catalog.load(file, getLogger()::warning);
        runtime.start(catalog,converter);
        if (runtime.modules().on(Key.PREVIEW) && !RuntimeThreads.REGIONS && getServer().getOnlinePlayers().isEmpty()
                && !getConfig().getString("converter.profile", "mixed").replace('_','-').equalsIgnoreCase("native-only")) {
            try {
                runtime.sessions().prepareUi();
            } catch (RuntimeException | LinkageError e) {
                getLogger().log(Level.WARNING, "预览组件未能预热，将在打开时初始化。", e);
            }
        }
        admin = new AdminCommand(this,runtime,converter);
        command = ModelCoreCommand.create(runtime,admin,runtime.modules());
        if(furniture!=null) furniture.start(runtime.api(),requireGeneratedModule || defer,detachFurniture);
        if (requireGeneratedModule) {
            runtime.waiting();
            admin.startup(folder);
        } else if (defer) {
            runtime.waiting();
            var logger = getLogger();
            converter.submit(null, () -> ArtifactStore.Build.local(Catalog.load(file, logger::warning)), result -> {
                if (result.error() != null) {
                    runtime.catalogFailed();
                    logger.severe(result.error());
                }
                else runtime.reload(result.build(), null);
            });
        }
        service(runtime.modules().on(Key.API));
        if (craftEngine != null) getServer().getPluginManager().registerEvents(craftEngine, this);
        if (requireGeneratedModule || defer) getLogger().info("正在后台校验 ModelCore 目录。");
        else getLogger().info("已载入 " + catalog.size() + " 款模型和 " + (catalog.looks() - 1) + " 套时装。");
    }

    private void service(boolean enable) {
        if(enable && !RuntimeThreads.REGIONS && runtime.modules().on(Key.CONVERTER)) {
            if(converter.resources==null) converter.resources=new SourceRegistry(this,converter::busy,
                admin::registeredBuild,runtime::withdrawResources);
        } else if(converter!=null) converter.retireSources();
        if(enable && service==null) {
            service=runtime.service();
            getServer().getServicesManager().register(ModelCoreService.class,service,this,ServicePriority.Normal);
        } else if(!enable && service!=null) {
            var retiring=service;
            service=null;
            getServer().getServicesManager().unregister(ModelCoreService.class,retiring);
        }
    }

    private record Change(RuntimeModules switches,TemplateRegistry.State templates,String pending,RenderProfiles profiles,
                          RenderPreferences.Settings rendering) {}

    void reloadModules(CommandSender sender,Runnable after) {
        if(changing || converter.busy()) {
            sender.sendMessage(Component.text(runtime.message("modules.busy"),NamedTextColor.RED));
            return;
        }
        changing=true;
        var previous=runtime.modules();
        var data=ModelCoreStorage.data(this);
        converter.prepare(()->{
            var candidate=PluginSettings.load(data);
            var next=candidate.modules();
            String registration=previous.changes(next,true);
            if(craftEnginePresent && !registration.isEmpty())
                throw new IllegalArgumentException(runtime.message("modules.restart",registration));
            if(RuntimeThreads.REGIONS && !previous.equals(next))
                throw new IllegalArgumentException(runtime.message("modules.regions"));
            var definitions=!previous.on(Key.TEMPLATES) && next.on(Key.TEMPLATES)?runtime.templates().prepare():null;
            return new Change(next,definitions,startupSettings.pending(candidate),candidate.profiles(),
                RenderPreferences.Settings.read(candidate.values()));
        }).whenComplete((change,error)->{
            if(!isEnabled()) return;
            RuntimeThreads.global(this,()->{
                if(!isEnabled()) return;
                try {
                    if(sender instanceof org.bukkit.entity.Player player && !RuntimeThreads.connected(this,player)
                            || !sender.hasPermission(ModelCorePermissions.RELOAD)) return;
                    if(error!=null) {
                        var cause=error instanceof java.util.concurrent.CompletionException && error.getCause()!=null?
                            error.getCause():error;
                        sender.sendMessage(Component.text(runtime.message("modules.failed",String.valueOf(cause.getMessage())),NamedTextColor.RED));
                        return;
                    }
                    if(converter.busy()) {
                        sender.sendMessage(Component.text(runtime.message("modules.busy"),NamedTextColor.RED));
                        return;
                    }
                    var next=change.switches();
                    runtime.validateProfiles(change.profiles());
                    if(!previous.equals(next)) {
                        var routes=ModelCoreCommand.create(runtime,admin,next);
                        runtime.apply(next,change.templates(),()->{
                            for(var key:Key.values()) if(previous.on(key)!=next.on(key))
                                getConfig().set(key.path,next.on(key));
                            command=routes;
                        });
                        service(next.on(Key.API));
                        sender.sendMessage(Component.text(runtime.message("modules.applied",previous.changes(next,false)),NamedTextColor.GREEN));
                    }
                    runtime.profiles(change.profiles());
                    runtime.renderPreferences().settings(change.rendering());
                    if(!change.pending().isEmpty())
                        sender.sendMessage(Component.text(runtime.message("modules.pending",change.pending()),NamedTextColor.YELLOW));
                    if(after==null) sender.sendMessage(Component.text(runtime.moduleStatus(),NamedTextColor.AQUA));
                    else after.run();
                } catch(RuntimeException | LinkageError ex) {
                    getLogger().log(Level.SEVERE,"ModelCore module reload failed",ex);
                    sender.sendMessage(Component.text(runtime.message("modules.failed",String.valueOf(ex.getMessage())),NamedTextColor.RED));
                } finally { changing=false; }
            });
        });
    }

    @Override public void onDisable() {
        service(false);
        if (converter != null) converter.close();
        if(furniture!=null) furniture.close();
        // Also invalidate a pre-enable delegate if startup failed between
        // constructing ModelCoreRuntime and starting the furniture bridge.
        if(detachFurniture!=null) detachFurniture.run();
        furniture=null;
        detachFurniture=null;
        if (runtime != null) runtime.stop();
        craftEngineEnd.run();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if(RuntimeThreads.REGIONS) {
            boolean admin=sender instanceof org.bukkit.command.ConsoleCommandSender &&
                args.length==2 && args[0].equalsIgnoreCase("admin");
            if(!admin || !(args[1].equalsIgnoreCase("reload") || args[1].equalsIgnoreCase("status"))) {
                sender.sendMessage(runtime.message("folia.restricted"));
                return true;
            }
        }
        return this.command.execute(sender, args);
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if(RuntimeThreads.REGIONS) return List.of();
        return this.command.complete(sender, args);
    }
}

package lab.modelcore;

import java.util.List;
import java.util.logging.Level;
import lab.modelcore.api.ModelCoreService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.ServicePriority;

public final class ModelCore extends JavaPlugin {
    private volatile ModelCoreRuntime runtime;
    private volatile boolean requireGeneratedModule;
    private ModelCoreCommand command;
    private ConverterService converter;
    private Listener craftEngine;      // Not by its own type, its class needs CraftEngine
    private Runnable craftEngineEnd = () -> { };

    @Override public void onLoad() {
        if (getServer().getPluginManager().getPlugin("CraftEngine") == null) return;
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
        saveDefaultConfig();
        converter = new ConverterService(this);
        runtime = new ModelCoreRuntime(this);
        var folder = ModelCoreStorage.published(this);
        requireGeneratedModule = ModelCoreStorage.needsValidation(this);
        var file = ModelCoreStorage.activeCatalog(this);
        boolean defer = !requireGeneratedModule && ModelCoreStorage.defer(file);
        Catalog catalog = requireGeneratedModule || defer ? Catalog.defaults() : Catalog.load(file, getLogger()::warning);
        runtime.start(catalog);
        if (getServer().getOnlinePlayers().isEmpty()
                && !getConfig().getString("converter.profile", "mixed").replace('_','-').equalsIgnoreCase("native-only")) {
            try {
                runtime.sessions().prepareUi();
            } catch (RuntimeException | LinkageError e) {
                getLogger().log(Level.WARNING, "预览组件未能预热，将在打开时初始化。", e);
            }
        }
        var admin = new AdminCommand(this, runtime, converter);
        command = new ModelCoreCommand(new PreviewCommand(runtime), new WorldCommand(runtime), admin, new ItemCommand(runtime));
        if (requireGeneratedModule) {
            runtime.waiting();
            admin.startup(folder);
        } else if (defer) {
            runtime.waiting();
            var logger = getLogger();
            converter.submit(null, () -> ArtifactStore.Build.local(Catalog.load(file, logger::warning)), result -> {
                if (result.error() != null) logger.severe(result.error());
                else runtime.reload(result.build(), null);
            });
        }
        getServer().getServicesManager().register(ModelCoreService.class, runtime.api(), this, ServicePriority.Normal);
        if (craftEngine != null) getServer().getPluginManager().registerEvents(craftEngine, this);
        if (requireGeneratedModule || defer) getLogger().info("正在后台校验 ModelCore 目录。");
        else getLogger().info("已载入 " + catalog.size() + " 款模型和 " + (catalog.looks() - 1) + " 套时装。");
    }

    @Override public void onDisable() {
        if (runtime != null && runtime.api() != null) {
            getServer().getServicesManager().unregister(ModelCoreService.class, runtime.api());
        }
        if (converter != null) converter.close();
        if (runtime != null) runtime.stop();
        craftEngineEnd.run();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        return this.command.execute(sender, args);
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        return this.command.complete(sender, args);
    }
}

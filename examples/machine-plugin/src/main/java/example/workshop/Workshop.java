package example.workshop;

import org.bukkit.command.*;
import org.bukkit.event.*;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** This class can be loaded even when the optional dependency is absent. */
public final class Workshop extends JavaPlugin implements Listener {
    interface Bridge extends AutoCloseable, CommandExecutor { @Override void close(); }
    private Bridge bridge;

    @Override public void onEnable() {
        if (!getServer().getPluginManager().isPluginEnabled("ModelCore")) {
            getLogger().info("ModelCore is absent. Machine previews are disabled.");
            return;
        }
        try {
            bridge = Integration.connect(this);
            getCommand("machine").setExecutor(bridge);
            getServer().getPluginManager().registerEvents(this, this);
        } catch (IllegalStateException | IllegalArgumentException | UnsupportedOperationException | LinkageError e) {
            getLogger().warning("Machine previews unavailable. " + e);
        }
    }

    @EventHandler public void disabled(PluginDisableEvent event) {
        if (event.getPlugin().getName().equals("ModelCore")) disconnect();
    }
    @Override public void onDisable() { disconnect(); }
    private void disconnect() {
        if (bridge == null) return;
        getCommand("machine").setExecutor(this);
        bridge.close();
        bridge = null;
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        sender.sendMessage("Machine unavailable. Check ModelCore API 2 revision 6 and the converter module.");
        return true;
    }
}

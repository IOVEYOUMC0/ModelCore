package lab.modelcore;

import io.papermc.paper.ServerBuildInfo;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Scheduling boundary. Global work never grants access to live entity state. */
final class RuntimeThreads {
    static final boolean REGIONS = regionized();

    private RuntimeThreads() {}

    private static boolean regionized() {
        try {
            if(ServerBuildInfo.buildInfo().isBrandCompatible(Key.key("papermc","folia"))) return true;
        } catch(java.util.NoSuchElementException noProvider) {
            // API-only validation has no ServerBuildInfo service provider.
        }
        // Older regionized servers may predate the Folia brand declaration.
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer", false,
                RuntimeThreads.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException absent) { return false; }
    }

    static void requireEntity(Entity entity) {
        if (REGIONS && !Bukkit.isOwnedByCurrentRegion(entity))
            throw new IllegalStateException("Run this operation on the entity scheduler");
    }

    static void requireLocation(Location at) {
        if (REGIONS && !Bukkit.isOwnedByCurrentRegion(at))
            throw new IllegalStateException("Run this operation on the destination region scheduler");
    }

    static void global(Plugin plugin, Runnable task) {
        if (REGIONS) plugin.getServer().getGlobalRegionScheduler().execute(plugin, task);
        else plugin.getServer().getScheduler().runTask(plugin, task);
    }

    static Runnable ticker(Plugin plugin, Runnable tick) {
        if (REGIONS) return plugin.getServer().getGlobalRegionScheduler()
            .runAtFixedRate(plugin, ignored -> tick.run(), 1, 1)::cancel;
        return plugin.getServer().getScheduler().runTaskTimer(plugin, tick, 1, 1)::cancel;
    }

    static boolean later(Plugin plugin, Player player, Runnable task) {
        if (!plugin.isEnabled()) return false;
        try {
            Runnable active = () -> {
                if (plugin.isEnabled() && connected(plugin, player)) task.run();
            };
            if (REGIONS) return player.getScheduler().execute(plugin, active, null, 1);
            plugin.getServer().getScheduler().runTask(plugin, active);
            return true;
        } catch (IllegalStateException | org.bukkit.plugin.IllegalPluginAccessException rejected) {
            if (plugin.isEnabled()) plugin.getLogger().warning("Player scheduler rejected work: " + rejected);
            return false;
        }
    }

    static boolean connected(Plugin plugin, Player player) {
        // During a rapid reconnect an old CraftPlayer can have the same UUID as the new session.
        return player.isOnline() && (!REGIONS || plugin.getServer().getPlayer(player.getUniqueId()) == player);
    }

}

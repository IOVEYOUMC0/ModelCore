package lab.modelcore;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Reuse the same vanilla packet and bundle format for both transports. Main thread only. */
final class CraftEnginePackets extends VanillaPackets {
    private Sender sender;
    private long submitted, fallback, direct;
    private boolean paperOnly;

    CraftEnginePackets() throws ReflectiveOperationException {
        this(true);
    }

    CraftEnginePackets(boolean enabled) throws ReflectiveOperationException {
        paperOnly=!enabled;
        if(enabled) enable();
    }

    void enable() throws ReflectiveOperationException {
        paperOnly=false;
        sender=Sender.bind(Bukkit.getPluginManager().getPlugin("CraftEngine"));
    }

    void disable() { sender = null; }
    void paperOnly() { disable(); paperOnly=true; }
    long directPackets() { return direct; }
    boolean active() { return sender != null && sender.plugin().isEnabled(); }

    // A successful handoff counts once, even for a bundle. This does not measure wire traffic.
    long submittedPackets() { return submitted; }
    long fallbackPackets() { return fallback; }

    @Override public void send(Player viewer, Object packet) {
        if(paperOnly) {
            super.send(viewer,packet);
            direct++;
            return;
        }
        if (!active()) {
            disable();
        } else if (sender.trySend(viewer, packet)) {
            submitted++;
            return;
        }
        super.send(viewer, packet);
        fallback++;
    }

    /** Resolve only the two public CE calls once. Never retain player wrappers across reconnects. */
    record Sender(Plugin plugin, MethodHandle adapt, MethodHandle sendPacket) {
        static Sender bind(Plugin plugin) throws ReflectiveOperationException {
            if (plugin == null || !plugin.isEnabled()) throw new ClassNotFoundException("CraftEngine is not enabled");
            var loader = plugin.getClass().getClassLoader();
            String prefix = "net.momirealms.craftengine.";
            var api = Class.forName(prefix + "bukkit.api.BukkitAdaptor", false, loader);
            var network = Class.forName(prefix + "core.plugin.network.NetWorkUser", false, loader);
            var user = Class.forName(prefix + "bukkit.plugin.user.BukkitServerPlayer", false, loader).asSubclass(network);
            var lookup = MethodHandles.publicLookup();
            return new Sender(plugin,
                lookup.findStatic(api, "adapt", MethodType.methodType(user, Player.class))
                    .asType(MethodType.methodType(Object.class, Player.class)),
                lookup.findVirtual(network, "sendPacket", MethodType.methodType(void.class, Object.class, boolean.class))
                    .asType(MethodType.methodType(void.class, Object.class, Object.class, boolean.class)));
        }

        boolean trySend(Player viewer, Object packet) {
            try {
                Object user = adapt.invokeExact(viewer);
                if (user == null) return false; // CE has not registered this connection yet.
                // Match CE's display entities. Keep the connection queue and its ordering.
                sendPacket.invokeExact(user, packet, false);
                return true;
            } catch (RuntimeException | Error failure) {
                // The queue may already contain this packet. Retrying can spawn the same entity twice.
                throw failure;
            } catch (Throwable failure) {
                throw new IllegalStateException("CraftEngine packet submission failed", failure);
            }
        }
    }
}

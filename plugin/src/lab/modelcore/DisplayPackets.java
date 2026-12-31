package lab.modelcore;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;

/** The version-dependent surface of the virtual display transport. Bound once, on enable. */
interface DisplayPackets {
    int ITEM=1, TRANSLATION=2, LEFT=4, SCALE=8, RIGHT=16, DURATION=32, START=64,
        TELEPORT=128, RANGE=256, WIDTH=512, HEIGHT=1024, BRIGHTNESS=2048, CONTEXT=4096;
    int TRANSFORM=TRANSLATION|LEFT|SCALE|RIGHT;
    int INITIAL=ITEM|TRANSFORM|DURATION|TELEPORT|RANGE|WIDTH|HEIGHT|BRIGHTNESS|CONTEXT;

    record State(ItemStack item, Transformation transform, int duration, int teleport,
                 float range, float width, float height, Display.Brightness brightness) {}
    int nextId(World world);
    Object spawn(int id, UUID uuid, Location at);
    Object metadata(int id, State state, int mask);
    Object teleport(int id, Location at);
    Object relative(int id, short dx, short dy, short dz, byte yaw, byte pitch, boolean position, boolean rotation);
    Object remove(int[] ids);
    /** A reusable mount for Native parts, or null for independent movement. */
    default Object passengers(int[] ids) { return null; }
    Object bundle(List<Object> packets);
    void send(Player viewer, Object packet);
    /** Discard tick-local encoding caches. Already submitted packets must remain immutable. */
    default void endFrame() {}

    static DisplayPackets open(Plugin plugin) {
        String mode=plugin.getConfig().getString("display-transport","auto").strip().toLowerCase(Locale.ROOT);
        if(mode.equals("bukkit")) {
            if(RuntimeThreads.REGIONS)
                throw new IllegalStateException("Regionized servers require packet display transport");
            plugin.getLogger().info("ModelCore display transport: Bukkit ItemDisplay");
            return null;
        }
        if(!mode.equals("auto") && !mode.equals("packet"))
            throw new IllegalArgumentException("display-transport must be auto, packet or bukkit");
        boolean installed=!RuntimeThreads.REGIONS && plugin.getServer().getPluginManager().isPluginEnabled("CraftEngine");
        if(installed && plugin.getConfig().getBoolean("craftengine.packets",true)) {
            try {
                var ce=new CraftEnginePackets();
                plugin.getLogger().info("ModelCore display transport: CraftEngine packets");
                return ce;
            } catch(ReflectiveOperationException | LinkageError | RuntimeException e) {
                plugin.getLogger().warning("CraftEngine packet transport unavailable, trying Paper packets: "+e);
            }
        }
        try {
            // Keep a dormant sender slot for a later CE enable. Packet IDs, codecs,
            // shared movement and existing client-side entities survive the switch.
            var paper=installed?new CraftEnginePackets(false):new VanillaPackets();
            plugin.getLogger().info("ModelCore display transport: Paper packets");
            if(!RuntimeThreads.REGIONS && plugin.getConfig().getBoolean("native-motion.shared-movement",false)) {
                if(!"26.3".equals(org.bukkit.Bukkit.getMinecraftVersion()))
                    plugin.getLogger().warning("Native shared movement requires Minecraft 26.3, using independent movement");
                else try {
                    paper.enableSharedMovement();
                    plugin.getLogger().info("Native shared movement enabled for matching 26.3 clients");
                } catch(ReflectiveOperationException | LinkageError | RuntimeException e) {
                    plugin.getLogger().warning("Native shared movement unavailable, using independent movement: "+e);
                }
            }
            return paper;
        } catch(ReflectiveOperationException | LinkageError | RuntimeException e) {
            if(mode.equals("packet") || RuntimeThreads.REGIONS)
                throw new IllegalStateException("Cannot initialize packet displays",e);
            plugin.getLogger().warning("Packet transport unavailable, using Bukkit ItemDisplay: "+e);
            return null;
        }
    }
}

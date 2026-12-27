package lab.modelcore;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Proxy;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class CraftEnginePacketsTest {
    private static Plugin plugin(boolean enabled) {
        return (Plugin) Proxy.newProxyInstance(CraftEnginePacketsTest.class.getClassLoader(),
            new Class<?>[]{Plugin.class}, (proxy, method, args) -> {
                if (method.getName().equals("isEnabled")) return enabled;
                throw new AssertionError(method);
            });
    }

    @Test void bindRealCraftEngineApiWithoutStartingServer() throws Exception {
        assertThrows(ClassNotFoundException.class, () -> CraftEnginePackets.Sender.bind(null));
        assertThrows(ClassNotFoundException.class, () -> CraftEnginePackets.Sender.bind(plugin(false)));
        var sender = CraftEnginePackets.Sender.bind(plugin(true));
        assertEquals(MethodType.methodType(Object.class, Player.class), sender.adapt().type());
        assertEquals(MethodType.methodType(void.class, Object.class, Object.class, boolean.class), sender.sendPacket().type());
    }

    // Simulate CE's lookup and queue, including the interval before it registers a player.
    private Object user, received;
    private int submissions;
    private Object adapt(Player player) { return user; }
    private void sendPacket(Object target, Object packet, boolean immediately) {
        assertSame(user, target);
        assertFalse(immediately);
        received = packet;
        submissions++;
        if (packet == null) throw new IllegalStateException("queue failed");
    }

    @Test void queueOnceOrReportMissingUser() throws Exception {
        var lookup = MethodHandles.lookup();
        var sender = new CraftEnginePackets.Sender(plugin(true),
            lookup.findVirtual(getClass(), "adapt", MethodType.methodType(Object.class, Player.class)).bindTo(this),
            lookup.findVirtual(getClass(), "sendPacket",
                MethodType.methodType(void.class, Object.class, Object.class, boolean.class)).bindTo(this));
        Object packet = new Object();
        assertFalse(sender.trySend(null, packet));
        assertEquals(0, submissions);
        user = new Object();
        assertTrue(sender.trySend(null, packet));
        assertSame(packet, received);
        assertEquals(1, submissions);
        user = null;
        assertFalse(sender.trySend(null, packet));
        user = new Object();
        var failure = assertThrows(IllegalStateException.class, () -> sender.trySend(null, null));
        assertEquals("queue failed", failure.getMessage());
        assertEquals(2, submissions);
    }
}

package lab.modelcore;

import java.util.ArrayList;
import java.util.List;
import lab.modelcore.api.*;
import net.kyori.adventure.key.Key;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.junit.jupiter.api.Test;
import static lab.modelcore.PacketDisplaysTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

class EntityBindingTest {
    private boolean valid = true, loaded = true, moving = true, alive = true;
    private World world = world();
    private final Location at = new Location(world, 5, 3, 7, 0, 30);
    private final List<Location> sent = new ArrayList<>();
    private final Entity source = proxy(Entity.class, (p, m, a) -> switch (m.getName()) {
        case "getLocation" -> {
            assertEquals(1, a.length, "reuse a Location on every update");
            var scratch = (Location) a[0];
            scratch.setWorld(world);
            scratch.setX(at.getX()); scratch.setY(at.getY()); scratch.setZ(at.getZ());
            scratch.setPitch(at.getPitch()); scratch.setYaw(at.getYaw());
            yield scratch;
        }
        case "getWorld" -> world;
        case "isValid" -> valid;
        default -> throw new AssertionError(m);
    });
    private final ModelDisplay display = proxy(ModelDisplay.class, (p, m, a) -> switch (m.getName()) {
        case "isAlive" -> alive;
        case "move" -> {
            assertEquals(2, a[1]);
            sent.add(((Location) a[0]).clone());
            yield moving;
        }
        default -> throw new AssertionError(m);
    });

    private World world() {
        return proxy(World.class, (p, m, a) -> switch (m.getName()) {
            case "isChunkLoaded" -> loaded;
            case "equals" -> p == a[0];
            default -> throw new AssertionError(m);
        });
    }

    private EntityBinding bind(boolean pitch) {
        var options = new EntityAttachment(1, 2, 3, pitch, 2);
        return new EntityBinding(source, options, EntityBinding.position(at.clone(), options), display);
    }

    @Test void rotationAndPositionAreCoalescedWithoutRestartingIdleInterpolation() {
        var binding = bind(false);
        for (int i = 0; i < 200; i++) assertTrue(binding.update());
        at.setPitch(25);
        assertTrue(binding.update());
        assertTrue(sent.isEmpty());
        at.setYaw(90);
        at.add(1, 0, 0);
        assertTrue(binding.update());
        assertTrue(binding.update());
        assertEquals(1, sent.size());
        var moved = sent.getFirst();
        assertEquals(3, moved.getX(), 1e-12);
        assertEquals(5, moved.getY());
        assertEquals(8, moved.getZ(), 1e-12);
        assertEquals(90, moved.getYaw());
        assertEquals(0, moved.getPitch());
        var tracking = bind(true);
        at.setPitch(-45);
        assertTrue(tracking.update());
        assertEquals(-45, sent.getLast().getPitch());
    }

    @Test void lostSourceWorldChunkOrDisplayStopsUpdatesWithoutLoadingChunks() {
        var binding = bind(false);
        valid = false;
        assertFalse(binding.update());
        valid = true;
        loaded = false;
        assertFalse(binding.update());
        loaded = true;
        alive = false;
        assertFalse(binding.update());
        alive = true;
        world = world();
        assertFalse(binding.update());
        assertTrue(sent.isEmpty());
    }

    @Test void failedMovementIsNotAcknowledged() {
        var binding = bind(false);
        at.add(1, 0, 0);
        moving = false;
        assertFalse(binding.update());
        moving = true;
        assertTrue(binding.update());
        assertEquals(2, sent.size());
        assertThrows(IllegalArgumentException.class, () -> new EntityAttachment(Double.NaN, 0, 0, false, 1));
        assertThrows(IllegalArgumentException.class, () -> new EntityAttachment(0, 0, 0, true, 60));
    }

    @Test void namedPlaybackRejectsAmbiguityAndUnknownNames() {
        var model = new Catalog.Model("mob", "Mob", Key.key("modelcore:item/mob"),
            List.of("walk", "WALK", "idle"), 1);
        assertEquals(DisplayAnimation.standard(2), ApiBridge.named(model, " IDLE "));
        for (var name : List.of("walk", "fly", " ", "0"))
            assertThrows(IllegalArgumentException.class, () -> ApiBridge.named(model, name));
    }
}

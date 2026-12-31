package lab.modelcore;

import java.util.ArrayList;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import lab.modelcore.api.*;
import net.kyori.adventure.key.Key;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.PacketDisplaysTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

class EntityBindingTest {
    private boolean valid = true, loaded = true, moving = true, alive = true;
    private World world = world();
    private final Location at = new Location(world, 5, 3, 7, 0, 30);
    private final List<Location> sent = new ArrayList<>();
    private final List<DisplayAnimation> played = new ArrayList<>();
    private DisplayAnimation animation;
    private String modelId = "mob";
    private Catalog catalog;
    private boolean finished;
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
        case "modelId" -> modelId;
        case "animation" -> animation;
        case "finished" -> finished;
        case "play" -> {
            animation = (DisplayAnimation) a[0];
            played.add(animation);
            finished = false;
            yield null;
        }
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
        for (var name : List.of("walk", "missing"))
            assertThrows(IllegalArgumentException.class, () -> EntityBinding.idle(model, new Locomotion("idle", name)));
    }

    private Catalog catalog(Path dir, String clips, String seconds, String modes) throws IOException {
        var file = dir.resolve("models.tsv");
        Files.writeString(file, "mob\tMob\tmodelcore:item/mob\t" + clips + "\t1\t" + seconds + "\t" + modes + "\n");
        return Catalog.strict(file);
    }

    private EntityBinding auto(Path dir) throws IOException {
        catalog = catalog(dir, "idle,walk,skill", "1,2,1", "loop,loop,once");
        var model = catalog.get(0);
        var motion = new Locomotion(" IDLE ", "walk", .125, .0625, 3, 4);
        var offset = new EntityAttachment(1,2,3,false,2);
        animation = EntityBinding.idle(model, motion);
        assertEquals(DisplayAnimation.looping(0), animation);
        return new EntityBinding(source, offset, EntityBinding.position(at.clone(),offset), display,
            motion, model, () -> catalog);
    }

    private void step(EntityBinding binding, double distance) {
        at.add(distance,0,0);
        assertTrue(binding.update());
    }

    @Test void walkHasHysteresisAndIgnoresTurnsVerticalStepsAndTeleports(@TempDir Path dir) throws IOException {
        var binding = auto(dir);
        at.setYaw(180);
        at.add(0,3,0);
        step(binding,0);
        step(binding,.1);
        step(binding,4);
        assertTrue(played.isEmpty());
        step(binding,.125);
        for(int i=0;i<200;i++) step(binding,.1);
        step(binding,0);
        step(binding,.0625);
        step(binding,.1);
        step(binding,0);
        step(binding,0);
        assertEquals(List.of(DisplayAnimation.looping(1)), played);
        step(binding,0);
        step(binding,.25);
        step(binding,-5);
        assertEquals(List.of(DisplayAnimation.looping(1),DisplayAnimation.looping(0),
            DisplayAnimation.looping(1),DisplayAnimation.looping(0)), played);
    }

    @Test void manualActionsKeepTheirClocksAndYieldAfterOneShot(@TempDir Path dir) throws IOException {
        var binding = auto(dir);
        animation = DisplayAnimation.paused(0,1);
        finished = true;
        step(binding,.25);
        assertTrue(played.isEmpty());
        animation = DisplayAnimation.looping(0);
        step(binding,.1);
        assertEquals(DisplayAnimation.looping(1), animation);
        animation = DisplayAnimation.once(1);
        step(binding,.2);
        assertEquals(1,played.size());
        finished = true;
        step(binding,.2);
        assertEquals(DisplayAnimation.looping(1), animation);
        animation = DisplayAnimation.standard(2);
        for(int i=0;i<4;i++) step(binding,0);
        assertEquals(DisplayAnimation.standard(2), animation);
        finished = true;
        step(binding,0);
        assertEquals(DisplayAnimation.looping(0),animation);
        animation = DisplayAnimation.holding(2);
        finished = true;
        step(binding,.2);
        animation = DisplayAnimation.looping(2);
        step(binding,.2);
        assertEquals(3,played.size());
        assertEquals(DisplayAnimation.looping(2),animation);
    }

    @Test void reloadRemapsBothNamesAndMissingActionsReleaseAutomation(@TempDir Path dir) throws IOException {
        var binding = auto(dir);
        catalog = catalog(dir, "skill,walk,idle", "1,2,1", "once,loop,loop");
        animation = DisplayAnimation.looping(2); // the single display migration remapped idle
        step(binding,.2);
        assertEquals(DisplayAnimation.looping(1),animation);
        for(int i=0;i<3;i++) step(binding,0);
        assertEquals(DisplayAnimation.looping(2),animation);
        catalog = catalog(dir, "skill,other,idle", "1,2,1", "once,loop,loop");
        step(binding,.2);
        step(binding,.2);
        assertEquals(2,played.size());
        assertEquals(3,sent.size());
    }

    @Test void explicitModelSwitchEndsAutomationButKeepsTracking(@TempDir Path dir) throws IOException {
        var binding = auto(dir);
        modelId = "other";
        step(binding,.2);
        step(binding,.2);
        assertTrue(played.isEmpty());
        assertEquals(2,sent.size());
    }

    @Test void invalidLocomotionLimitsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Locomotion("idle","IDLE"));
        assertThrows(IllegalArgumentException.class, () -> new Locomotion("walk"," "));
        assertThrows(IllegalArgumentException.class, () -> new Locomotion("idle","walk",1,1,1,4));
        assertThrows(IllegalArgumentException.class, () -> new Locomotion("idle","walk",1,0,0,4));
        assertThrows(IllegalArgumentException.class, () -> new Locomotion("idle","walk",1,0,1,1));
        assertThrows(IllegalArgumentException.class, () -> new Locomotion("idle","walk",1,0,1,Double.NaN));
    }
}

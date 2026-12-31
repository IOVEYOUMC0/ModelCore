package lab.modelcore;

import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static lab.modelcore.PacketDisplaysTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

/** Deliberately separate the producer and the owner. No Folia server in this test. */
class RegionDispatchTest {
    final UUID id=UUID.randomUUID();
    final Plugin plugin=proxy(Plugin.class,(p,m,a)->switch(m.getName()) {
        case "isEnabled" -> true;
        case "getLogger" -> Logger.getAnonymousLogger();
        default -> throw new AssertionError(m);
    });
    boolean owned, sent=true, reject;
    int cancels, worldReads, chunkReads;
    Runnable tick, retired;
    final World world=proxy(World.class,(p,m,a)->switch(m.getName()) {
        case "isChunkLoaded" -> { assertTrue(owned); yield true; }
        case "equals" -> p==a[0];
        default -> throw new AssertionError(m);
    });
    final Location location=new Location(world,0,0,0);
    final ScheduledTask task=proxy(ScheduledTask.class,(p,m,a)->{
        assertEquals("cancel",m.getName());
        cancels++;
        return null;
    });
    @SuppressWarnings("unchecked")
    final EntityScheduler scheduler=proxy(EntityScheduler.class,(p,m,a)->{
        assertEquals("runAtFixedRate",m.getName());
        if(reject) return null;
        tick=()->{
            owned=true;
            try { ((Consumer<ScheduledTask>)a[1]).accept(task); }
            finally { owned=false; }
        };
        retired=(Runnable)a[2];
        return task;
    });
    final Player viewer=proxy(Player.class,(p,m,a)->{
        if(m.getName().equals("getScheduler")) return scheduler;
        if(m.getName().equals("getUniqueId")) return id;
        assertTrue(owned, "player state outside entity task: "+m);
        return switch(m.getName()) {
            case "isOnline","isValid" -> true;
            case "getWorld" -> { worldReads++; yield world; }
            case "getLocation" -> location.clone();
            case "isChunkSent" -> { chunkReads++; yield sent; }
            default -> throw new AssertionError(m);
        };
    });
    final PacketDisplaysTest.Wire wire=new PacketDisplaysTest().new Wire();
    final PacketDisplays displays=new PacketDisplays(plugin,new PackPublisher(plugin),wire,true);

    void produce() {
        assertFalse(owned);
        displays.begin();
        displays.flush();
        assertTrue(wire.delivered.isEmpty(),"only the owner may submit packets");
    }

    PacketDisplays.Group tracked() {
        owned=true;
        displays.joined(viewer);
        var group=displays.create(location,(g,r)->{},null);
        group.add(null,new Transformation(new Vector3f(),new Quaternionf(),new Vector3f(1),new Quaternionf()));
        group.track();
        owned=false;
        produce();
        tick.run();
        produce();
        tick.run();
        var first=wire.read(viewer);
        assertEquals(2,first.size());
        assertInstanceOf(PacketDisplaysTest.Add.class,first.getFirst());
        return group;
    }

    @Test void lateUntrackingDiscardsQueuedDeltasAndRestoresFullSpawn() {
        var group=tracked();
        group.moveLoaded(location.clone().add(1,0,0));
        produce();
        sent=false;
        tick.run();
        var removed=wire.read(viewer);
        assertEquals(1,removed.size());
        assertInstanceOf(PacketDisplaysTest.Remove.class,removed.getFirst());
        sent=true;
        tick.run();
        produce();
        tick.run();
        assertEquals(2,wire.read(viewer).size());
        retired.run();
        produce();
        assertFalse(group.watching());
        assertEquals(1,cancels);
        displays.close();
    }

    @Test void failedDestroyRetriesBeforeAReplacementSpawn() {
        var group=tracked();
        wire.reject=viewer;
        group.moveLoaded(location.clone().add(1,0,0));
        produce();
        tick.run();
        assertTrue(wire.read(viewer).isEmpty());
        assertFalse(group.watching());
        wire.reject=null;
        wire.rejectRemoval=viewer;
        produce();
        tick.run();
        assertEquals(1,wire.removalAttempts);
        produce();
        tick.run();
        assertEquals(1,wire.removalAttempts,"back off after repeated write failure");
        wire.rejectRemoval=null;
        produce();
        tick.run();
        var retry=wire.read(viewer);
        assertInstanceOf(PacketDisplaysTest.Remove.class,retry.getFirst());
        if(retry.size()==1) {
            produce();
            tick.run();
            retry=wire.read(viewer);
        }
        assertInstanceOf(PacketDisplaysTest.Add.class,retry.get(retry.size()-2));
        assertInstanceOf(PacketDisplaysTest.Data.class,retry.getLast());
        displays.quit(viewer);
        displays.close();
    }

    @Test void unloadingPreviousChunkDefersToHostAndWorldUnloadStillRetires() {
        var group=tracked();
        group.following=true;
        owned=true;
        var fixed=displays.create(location,(g,r)->{},null);
        fixed.add(null,new Transformation(new Vector3f(),new Quaternionf(),new Vector3f(1),new Quaternionf()));
        fixed.track();
        owned=false;
        displays.unload(world,0,0);
        assertTrue(fixed.closed);
        assertFalse(group.closed);
        group.moveLoaded(location.clone().add(4096,0,0));
        displays.unload(world);
        assertTrue(group.closed);
        assertEquals(0,displays.size());
        displays.close();
    }

    @Test void idleConnectionSkipsWorldAccessButDrainsTheLastDestroy() {
        var group=tracked();
        group.close();
        wire.rejectRemoval=viewer;
        produce();
        tick.run();
        assertEquals(1,wire.removalAttempts);
        wire.rejectRemoval=null;
        produce();
        tick.run();
        assertInstanceOf(PacketDisplaysTest.Remove.class,wire.read(viewer).getFirst());
        worldReads=0;
        for(int i=0;i<100;i++) {
            produce();
            tick.run();
        }
        assertEquals(0,worldReads);
        tracked();
        displays.close();
    }

    @Test void delayedViewerResetsInsteadOfApplyingPartialRelativeMotion() {
        var group=tracked();
        for(int i=1;i<=9;i++) {
            group.moveLoaded(location.clone().add(i,0,0));
            produce();
        }
        tick.run();
        var cleanup=wire.read(viewer);
        assertEquals(1,cleanup.size());
        assertInstanceOf(PacketDisplaysTest.Remove.class,cleanup.getFirst());
        produce();
        tick.run();
        var restored=wire.read(viewer);
        assertEquals(2,restored.size());
        assertEquals(9,assertInstanceOf(PacketDisplaysTest.Add.class,restored.getFirst()).at().getX());
        displays.close();
    }

    @Test void twoProducersShareOneChunkReadAndRevokeOnlyTheirOwnMessages() {
        var first=tracked();
        var other=new PacketDisplays(plugin,new PackPublisher(plugin),wire,true);
        other.shareViewers(displays);
        owned=true;
        var group=other.create(location,(g,r)->{},null);
        group.add(null,new Transformation(new Vector3f(),new Quaternionf(),new Vector3f(1),new Quaternionf()));
        group.track();
        owned=false;
        other.begin(); other.flush();
        chunkReads=0;
        other.revokeProducer();
        tick.run();
        assertEquals(1,chunkReads);
        assertTrue(wire.read(viewer).isEmpty());
        first.moveLoaded(location.clone().add(1,0,0));
        produce();
        tick.run();
        assertInstanceOf(PacketDisplaysTest.Delta.class,wire.read(viewer).getFirst());
        other.close();
        displays.close();
    }

    @Test void outOfOrderDeliveryCannotSkipSpawnOrApplyAnOldEpoch() {
        var hub=new RegionalViewers(plugin,new PackPublisher(plugin),wire);
        var producer=hub.register();
        var key=new RegionalViewers.Chunk(world,0);
        hub.publish(producer,java.util.Set.of(key));
        hub.joined(viewer);
        tick.run();
        var c=hub.online(key).iterator().next();
        var old=c.sample;
        var stream=c.open(producer,"destroy",old,1);
        stream.pending.add(new RegionalViewers.Message(key,2,"delta"));
        tick.run();
        assertTrue(wire.read(viewer).isEmpty());
        assertTrue(stream.done);
        assertEquals(1,hub.resets.sum());
        assertEquals(0,c.ids.get());
        var stale=c.open(producer,"destroy",old,1);
        stale.offer(key,"stale spawn");
        hub.invalidate(viewer);
        tick.run();
        assertTrue(wire.read(viewer).isEmpty());
        assertEquals(0,c.ids.get());
        assertNull(c.open(producer,"overflow",c.sample,4097));
        assertEquals(0,c.ids.get());
        assertEquals(1,hub.rejected.sum());
        hub.close();
    }

    @Test void rejectedOrRetiredViewerNeverReadsAnotherRegionsEntity() {
        reject=true;
        displays.joined(viewer);
        assertNull(tick);
        assertNull(retired);
        reject=false;
        tracked();
        assertEquals(2,worldReads);
        retired.run();
        produce();
        assertEquals(1,cancels);
        tick.run();
        assertEquals(2,worldReads);
        displays.close();
    }
}

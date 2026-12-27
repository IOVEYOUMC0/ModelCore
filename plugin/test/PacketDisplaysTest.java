package lab.modelcore;

import java.lang.reflect.*;
import java.util.*;
import java.util.logging.Logger;
import lab.modelcore.api.EntityAttachment;
import lab.modelcore.api.ModelDisplay;
import lab.modelcore.api.NativeDisplay.Reason;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static lab.modelcore.DisplayPackets.*;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the real interest, delta and batching code without a Minecraft network connection. */
final class PacketDisplaysTest {
    private static final int BATCH_LIMIT=PacketDisplays.BATCH_LIMIT;
    record Add(int id,UUID uuid,Location at) {}
    record Data(int id,State state,int mask) {}
    record Delta(int id,int x,int y,int z,byte yaw,byte pitch,boolean pos,boolean rot) {}
    record Jump(int id,Location at) {}
    record Remove(int[] ids) {}
    final class Wire implements DisplayPackets {
        int next;
        Player reject,rejectRemoval;
        int removalAttempts;
        boolean broken;
        final Map<Player,List<Object>> delivered=new IdentityHashMap<>();
        public int nextId(World world) { return ++next; }
        public Object spawn(int id,UUID uuid,Location at) { return new Add(id,uuid,at.clone()); }
        public Object metadata(int id,State state,int mask) { return new Data(id,state,mask); }
        public Object relative(int id,short x,short y,short z,byte yaw,byte pitch,boolean pos,boolean rot) {
            return new Delta(id,x,y,z,yaw,pitch,pos,rot);
        }
        public Object teleport(int id,Location at) { return new Jump(id,at.clone()); }
        public Object remove(int[] ids) { return new Remove(ids); }
        public Object bundle(List<Object> packets) {
            if(broken) throw new IllegalStateException("encode failure");
            assertTrue(packets.size()<=BATCH_LIMIT);
            return List.copyOf(packets);
        }
        public void send(Player viewer,Object packet) {
            if(packet instanceof Remove) {
                removalAttempts++;
                if(viewer==rejectRemoval) throw new IllegalStateException("remove failure");
            }
            if(reject==viewer && !(packet instanceof Remove)) throw new IllegalStateException("send failure");
            delivered.computeIfAbsent(viewer,p->new ArrayList<>()).add(packet);
        }
        List<Object> read(Player player) {
            var out=new ArrayList<Object>();
            for(var packet:delivered.getOrDefault(player,List.of()))
                if(packet instanceof List<?> list) out.addAll(list);
                else out.add(packet);
            delivered.remove(player);
            return out;
        }
    }
    static <T> T proxy(Class<T> type,InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},handler));
    }
    private final List<Player> observers=new ArrayList<>();
    private final Map<UUID,Double> positions=new HashMap<>();
    private final Server server=proxy(Server.class,(p,m,a)->{
        if(m.getName().equals("getOnlinePlayers")) return observers;
        throw new AssertionError(m);
    });
    private final Plugin plugin=proxy(Plugin.class,(p,m,a)->{
        if(m.getName().equals("getServer")) return server;
        if(m.getName().equals("getLogger")) return Logger.getAnonymousLogger();
        if(m.getName().equals("getConfig")) return new YamlConfiguration();
        if(m.getName().equals("getName")) return "ModelCore";
        if(m.getName().equals("namespace")) return "modelcore";
        throw new AssertionError(m);
    });
    private final Wire wire=new Wire();
    private final PackPublisher packs=new PackPublisher(plugin,wire);
    private final PacketDisplays network=packs.virtual;
    private boolean loaded=true,sent=true;
    private final Map<Integer,List<Player>> byChunkX=new HashMap<>();
    private final Set<Integer> unloadedX=new HashSet<>();
    private int lookups,locations,wakes;
    private final List<Reason> ends=new ArrayList<>();
    private World world() {
        return proxy(World.class,(p,m,a)->switch(m.getName()) {
            case "getPlayersSeeingChunk" -> { lookups++; yield byChunkX.getOrDefault(a[0],observers); }
            case "isChunkLoaded" -> loaded && !unloadedX.contains(a[0]);
            case "equals" -> p==a[0];
            case "getName" -> "world";
            default -> throw new AssertionError(m);
        });
    }
    private final World world=world();
    private World viewing=world;
    private final Location at=new Location(world,0,10,0);
    private Player player(int id) {
        UUID uuid=new UUID(0,id);
        return proxy(Player.class,(p,m,a)->switch(m.getName()) {
            case "getUniqueId" -> uuid;
            case "isOnline" -> true;
            case "getWorld" -> viewing;
            case "getLocation" -> { locations++; yield new Location(viewing,positions.getOrDefault(uuid,(double)id),10,0); }
            case "isChunkSent" -> sent;
            case "equals" -> p==a[0];
            case "hashCode" -> uuid.hashCode();
            default -> throw new AssertionError(m);
        });
    }
    private static Transformation pose(float x) {
        return new Transformation(new Vector3f(x,0,0),new Quaternionf(),new Vector3f(1),new Quaternionf());
    }
    private PacketDisplays.Group group(int size) {
        var g=network.create(at,(owner,reason)->ends.add(reason),()->wakes++);
        for(int i=0;i<size;i++) g.add(null,pose(i));
        g.track();
        return g;
    }
    private void tick() { network.begin(); network.flush(); }

    @Test void worldPreviewRejectsUnloadedDestinationBeforeCreatingAnyParts() {
        var displays=new ExternalDisplays(plugin,16,packs);
        var previews=new WorldPreview(plugin,packs,displays.nativeDisplays);
        var id=UUID.randomUUID();
        var player=proxy(Player.class,(p,m,args)->switch(m.getName()) {
            case "getUniqueId" -> id;
            case "getYaw" -> -90f;
            case "getLocation" -> new Location(world,15,10,0);
            default -> throw new AssertionError(m);
        });
        unloadedX.add(1);
        var error=assertThrows(IllegalStateException.class,()->
            previews.place(player,Catalog.defaults().get(0),0,0,1,null));
        assertTrue(error.getMessage().contains("目标区块尚未加载"));
        assertEquals(0,network.size());
        assertEquals(0,wire.next);
        assertEquals(0,previews.clear(id));
    }

    @Test void attachedDisplayTracksTheDestinationChunkOnTheSameTick() {
        var a=player(1);
        var b=player(17);
        byChunkX.put(0,List.of(a));
        byChunkX.put(1,List.of(b));
        var displays=new ExternalDisplays(plugin,16,packs);
        var previews=new WorldPreview(plugin,packs,displays.nativeDisplays);
        var g=group(1);
        var host=at.clone();
        var source=proxy(Entity.class,(p,m,args)->switch(m.getName()) {
            case "isValid" -> true;
            case "getWorld" -> world;
            case "getLocation" -> {
                var scratch=(Location)args[0];
                scratch.setX(host.getX());
                yield scratch;
            }
            default -> throw new AssertionError(m);
        });
        var display=proxy(ModelDisplay.class,(p,m,args)->switch(m.getName()) {
            case "isAlive" -> !g.closed;
            case "move" -> g.move((Location)args[0]);
            case "remove" -> { g.close(); yield null; }
            default -> throw new AssertionError(m);
        });
        displays.follow(new EntityBinding(source,EntityAttachment.FEET,at,display));
        ModelCoreRuntime.tick(displays,previews,network);
        var original=(Add)wire.read(a).getFirst();
        assertTrue(wire.read(b).isEmpty());
        host.setX(16);
        ModelCoreRuntime.tick(displays,previews,network);
        var departed=wire.read(a);
        assertEquals(1,departed.size(),"old viewer must never receive a move into an unsent chunk");
        assertInstanceOf(Remove.class,departed.getFirst());
        var arrived=wire.read(b);
        assertEquals(2,arrived.size());
        assertEquals(16,((Add)arrived.getFirst()).at().getX());
        assertEquals(INITIAL,((Data)arrived.getLast()).mask());
        assertEquals(1,g.nearest);

        unloadedX.add(1);
        host.setX(0);
        ModelCoreRuntime.tick(displays,previews,network);
        assertEquals(original,wire.read(a).getFirst());
        assertInstanceOf(Remove.class,wire.read(b).getFirst());
        assertTrue(ends.isEmpty(),"leaving an unloaded chunk must not retire a live attachment");

        host.setX(16);
        ModelCoreRuntime.tick(displays,previews,network);
        assertInstanceOf(Remove.class,wire.read(a).getFirst());
        assertEquals(0,network.size(),"an unloaded destination still retires the attachment");
    }

    @Test void eachConnectionStartsAtTheLatestPositionAndGetsFullMetadata() {
        var a=player(1);
        var g=network.create(at,(owner,reason)->ends.add(reason),null);
        var part=g.add(null,pose(0));
        g.track();
        tick();
        observers.add(a);
        sent=false;
        assertTrue(g.move(new Location(world,-4.25,5,2)));
        part.setTransformation(pose(3));
        tick();
        assertTrue(wire.read(a).isEmpty());
        sent=true;
        tick();
        var initial=wire.read(a);
        assertEquals(2,initial.size());
        var spawn=(Add)initial.getFirst();
        assertEquals(-4.25,spawn.at().getX());
        assertEquals(part.getUniqueId(),spawn.uuid());
        var meta=(Data)initial.getLast();
        assertEquals(INITIAL,meta.mask());
        assertEquals(3,meta.state().transform().getTranslation().x);
        tick();
        assertTrue(wire.read(a).isEmpty());
        var newConnection=player(1);
        observers.set(0,newConnection);
        tick();
        assertInstanceOf(Remove.class,wire.read(a).getFirst());
        assertEquals(initial,wire.read(newConnection));
        network.forget(a,false);
        part.setTransformation(pose(-2));
        tick();
        assertEquals(TRANSLATION,((Data)wire.read(newConnection).getFirst()).mask());
        network.forget(newConnection,false);
        tick();
        assertInstanceOf(Add.class,wire.read(newConnection).getFirst());
        g.close(); g.close();
        assertEquals(1,wire.read(newConnection).size());
        assertEquals(0,network.size());
    }

    @Test void suppressUnchangedFieldsAndRetainQuantizedDeltas() {
        var viewer=player(4);
        observers.add(viewer);
        var g=network.create(at,(owner,reason)->ends.add(reason),null);
        var p=g.add(null,pose(0));
        g.track();
        tick(); wire.read(viewer);
        p.setTransformation(pose(0)); p.setDisplayHeight(1); p.setDisplayHeight(0);
        g.move(new Location(world,.0001,10,0,1,0));
        tick();
        assertTrue(wire.read(viewer).isEmpty());
        p.setTeleportDuration(3);
        g.move(new Location(world,.0002,10,0,90,-90));
        tick();
        var packets=wire.read(viewer);
        assertEquals(2,packets.size());
        assertEquals(TELEPORT,((Data)packets.getFirst()).mask());
        assertEquals(new Delta(1,1,0,0,(byte)64,(byte)-64,true,true),packets.getLast());
        g.move(new Location(world,8,2,0,90,-90));
        tick();
        assertEquals(new Delta(1,32767,-32768,0,(byte)64,(byte)-64,true,false),wire.read(viewer).getFirst());
        g.move(new Location(world,16,2,0));
        tick();
        assertEquals(16,((Jump)wire.read(viewer).getFirst()).at().getX());
        g.move(new Location(world,16,2,0,-1,0));
        tick();
        assertEquals(new Delta(1,0,0,0,(byte)-1,(byte)0,false,true),wire.read(viewer).getFirst());
        p.setTransformation(pose(1));
        p.setInterpolationDuration(2); p.setInterpolationDelay(0);
        tick();
        assertEquals(TRANSLATION|DURATION|START,((Data)wire.read(viewer).getFirst()).mask());
        p.setTransformation(pose(2)); p.setInterpolationDelay(0);
        tick();
        assertEquals(TRANSLATION|START,((Data)wire.read(viewer).getFirst()).mask());
        p.setBrightness(new Display.Brightness(9,5));
        tick();
        assertEquals(BRIGHTNESS,((Data)wire.read(viewer).getFirst()).mask());
        p.setBrightness(null);
        tick();
        assertNull(((Data)wire.read(viewer).getFirst()).state().brightness());
    }

    @Test void packsVisibilityAndWorldChangesRestartTracking() {
        var a=player(1); var b=player(2);
        observers.addAll(List.of(a,b));
        var g=group(4);
        packs.deploy(PackPublisher.prepare(new PackPublisher.Published("v1"),"","",false));
        tick();
        assertTrue(wire.delivered.isEmpty());
        assertFalse(packs.confirm(a,"old"));
        assertTrue(packs.confirm(a,"v1"));
        tick();
        assertEquals(8,wire.read(a).size());
        assertTrue(wire.read(b).isEmpty());
        g.visible(a,false);
        assertEquals(4,((Remove)wire.read(a).getFirst()).ids().length);
        g.move(new Location(world,3,10,2));
        tick();
        assertTrue(wire.read(a).isEmpty());
        g.visible(a,true);
        tick();
        assertEquals(3,((Add)wire.read(a).getFirst()).at().getX());
        assertEquals(2,wakes);
        assertTrue(packs.confirm(b,"v1"));
        tick();
        assertEquals(8,wire.read(b).size());
        assertTrue(wire.read(a).isEmpty());
        var other=world();
        g.move(new Location(other,2,3,4));
        assertInstanceOf(Remove.class,wire.read(a).getFirst());
        assertInstanceOf(Remove.class,wire.read(b).getFirst());
        tick(); assertTrue(wire.delivered.isEmpty());
        viewing=other;
        tick();
        assertEquals(other,((Add)wire.read(a).getFirst()).at().getWorld());
        wire.read(b);
        loaded=false;
        tick(); tick();
        assertEquals(List.of(Reason.PART_LOST),ends);
        assertInstanceOf(Remove.class,wire.read(b).getFirst());
        assertEquals(0,network.size());
        assertThrows(IllegalArgumentException.class,()->group(1));
    }

    @Test void reloadPreservesUnchangedConnectionsAndGatesNewContentPerPlayer() {
        var a=player(1); var b=player(2);
        observers.addAll(List.of(a,b));
        var group=group(2);
        packs.deploy(PackPublisher.prepare(new PackPublisher.Published("v1"),"","",false));
        assertTrue(packs.confirm(a,"v1"));
        assertTrue(packs.confirm(b,"v1"));
        tick();
        var first=(Add)wire.read(a).getFirst();
        wire.read(b);
        packs.deploy(PackPublisher.prepare(new PackPublisher.Published("v1"),"","",false));
        tick();
        assertTrue(wire.delivered.isEmpty());
        assertEquals(1,wakes);

        packs.deploy(PackPublisher.prepare(new PackPublisher.Published("v2"),"","",false));
        for(var viewer:observers) {
            var removed=wire.read(viewer);
            assertEquals(1,removed.size());
            assertArrayEquals(new int[]{1,2},((Remove)removed.getFirst()).ids());
            assertFalse(packs.confirm(viewer,"v1"));
        }
        assertTrue(group.move(new Location(world,-9,10,3)));
        tick();
        assertTrue(wire.delivered.isEmpty());
        assertTrue(packs.confirm(a,"v2"));
        tick();
        var fresh=wire.read(a);
        assertEquals(4,fresh.size());
        assertEquals(first.uuid(),((Add)fresh.getFirst()).uuid());
        assertEquals(-9,((Add)fresh.getFirst()).at().getX());
        assertEquals(INITIAL,((Data)fresh.get(1)).mask());
        assertTrue(wire.read(b).isEmpty());
        assertTrue(packs.confirm(b,"v2"));
        assertTrue(group.move(new Location(world,-8,10,3)));
        tick();
        assertEquals(4096,((Delta)wire.read(a).getFirst()).x());
        assertEquals(-8,((Add)wire.read(b).getFirst()).at().getX());
        packs.close();
        assertEquals(List.of(Reason.SHUTDOWN),ends);
        for(var viewer:observers) assertInstanceOf(Remove.class,wire.read(viewer).getFirst());
        assertEquals(0,network.size());
    }

    @Test void batchOnlyIdenticalAudiencesAndBoundPacketCount() {
        var a=player(1); var b=player(2);
        observers.addAll(List.of(a,b));
        var groups=new ArrayList<PacketDisplays.Group>();
        for(int i=0;i<100;i++) groups.add(group(10));
        tick();
        assertEquals(1,lookups);
        assertEquals(2,locations);
        assertEquals(1,wire.delivered.get(a).size());
        assertSame(wire.delivered.get(a).getFirst(),wire.delivered.get(b).getFirst());
        assertEquals(2000,wire.read(a).size()); wire.read(b);
        for(var g:groups) g.move(new Location(world,1,2,3));
        groups.get(25).visible(a,false);
        groups.get(26).visible(b,false);
        tick();
        var seenA=wire.read(a);
        var seenB=wire.read(b);
        assertEquals(991,seenA.size());
        assertEquals(991,seenB.size());
        assertFalse(seenA.stream().anyMatch(p->p instanceof Delta d && d.id()>=251 && d.id()<=260));
        assertFalse(seenB.stream().anyMatch(p->p instanceof Delta d && d.id()>=261 && d.id()<=270));
        for(int i=0;i<20;i++) group(64);
        tick();
        assertEquals(2,wire.delivered.get(a).size());
        assertEquals(2560,wire.read(a).size());
        network.unload(world);
        assertEquals(0,network.size());
        assertEquals(120,ends.size());
    }

    @Test void failedWriteDoesNotPoisonTheOtherConnection() {
        var a=player(1); var b=player(2);
        observers.addAll(List.of(a,b));
        group(3);
        wire.reject=b;
        tick();
        assertEquals(6,wire.read(a).size());
        assertInstanceOf(Remove.class,wire.read(b).getFirst());
        wire.reject=null;
        tick();
        assertTrue(wire.read(a).isEmpty());
        assertEquals(6,wire.read(b).size());
        wire.broken=true;
        group(2);
        tick();
        assertEquals(List.of(Reason.FAILURE),ends);
        assertEquals(1,network.size());
        network.close();
        assertEquals(List.of(Reason.FAILURE,Reason.SHUTDOWN),ends);
    }

    @Test void sharedMembershipStillUsesEachPositionAndConnection() {
        var a=player(1); var b=player(10);
        observers.addAll(List.of(a,b));
        var groups=new ArrayList<PacketDisplays.Group>();
        for(int i=0;i<8;i++) {
            var group=group(1);
            groups.add(group);
            group.move(new Location(world,i,10,0));
        }
        tick(); wire.read(a); wire.read(b);
        tick();
        assertEquals(2,lookups);
        assertEquals(4,locations);
        assertTrue(wire.delivered.isEmpty());
        assertEquals(4,groups.get(5).nearest);
        assertEquals(3,groups.get(7).nearest);
        groups.get(7).visible(b,false);
        assertInstanceOf(Remove.class,wire.read(b).getFirst());
        positions.put(a.getUniqueId(),-2.0);
        tick();
        assertEquals(9,groups.get(7).nearest);
        assertEquals(4,groups.get(6).nearest);
        var replacement=player(10);
        observers.set(1,replacement);
        wire.reject=replacement;
        tick();
        assertEquals(7,wire.read(b).size());
        assertEquals(7,wire.read(replacement).stream().filter(Remove.class::isInstance).count());
        wire.reject=null;
        tick();
        assertEquals(14,wire.read(replacement).size());
        groups.get(7).visible(replacement,true);
        tick();
        assertEquals(2,wire.read(replacement).size());
        tick();
        assertTrue(wire.delivered.isEmpty());
    }

    @Test void privateAudienceBeforeTrackAndOrdinaryVisibilityPersistByUuid() {
        var a=player(1); var b=player(2);
        observers.addAll(List.of(a,b));
        var hidden=network.create(at,(owner,reason)->ends.add(reason),()->wakes++);
        hidden.privateAudience();
        hidden.visible(a,true);
        hidden.add(null,pose(1));
        hidden.track();
        assertThrows(IllegalStateException.class,hidden::privateAudience);
        var ordinary=group(1);
        ordinary.visible(a,false);
        assertFalse(hidden.watching());
        network.begin();
        assertTrue(hidden.watching());
        network.flush();
        assertEquals(1,((Add)wire.read(a).getFirst()).id());
        assertEquals(2,((Add)wire.read(b).getFirst()).id());
        var reconnect=player(1);
        observers.set(0,reconnect);
        tick();
        assertInstanceOf(Remove.class,wire.read(a).getFirst());
        assertEquals(1,((Add)wire.read(reconnect).getFirst()).id());
        hidden.visible(reconnect,false);
        assertFalse(hidden.watching());
        ordinary.visible(reconnect,true);
        tick();
        var changed=wire.read(reconnect);
        assertInstanceOf(Remove.class,changed.getFirst());
        assertEquals(2,((Add)changed.get(1)).id());
        assertTrue(wire.read(b).isEmpty());
    }

    @Test void removalBacksOffBeforeRespawnAndOutlivesRetiredGroup() {
        var a=player(1); var b=player(2);
        observers.addAll(List.of(a,b));
        var g=group(2);
        tick(); wire.read(a); wire.read(b);
        wire.rejectRemoval=a;
        g.visible(a,false);
        g.visible(a,true);
        tick();
        assertEquals(2,wire.removalAttempts);
        assertTrue(wire.read(a).isEmpty());
        wire.rejectRemoval=null;
        tick();
        assertTrue(wire.read(a).isEmpty(),"retry delay must also gate full spawn");
        tick();
        var packets=wire.read(a);
        assertEquals(5,packets.size());
        assertInstanceOf(Remove.class,packets.getFirst());
        assertInstanceOf(Add.class,packets.get(1));
        assertTrue(wire.read(b).isEmpty());
        wire.rejectRemoval=a;
        g.close();
        assertEquals(0,network.size());
        assertInstanceOf(Remove.class,wire.read(b).getFirst());
        wire.rejectRemoval=null;
        tick();
        assertInstanceOf(Remove.class,wire.read(a).getFirst());
        tick();
        assertTrue(wire.delivered.isEmpty());
    }

    @Test void oldConnectionCleanupIsNeverAppliedToItsReplacement() {
        var a=player(1);
        observers.add(a);
        var g=group(1);
        tick(); wire.read(a);
        wire.rejectRemoval=a;
        g.visible(a,false);
        network.forget(a,false);
        var reconnect=player(1);
        observers.set(0,reconnect);
        g.visible(reconnect,true);
        wire.rejectRemoval=null;
        tick();
        assertEquals(1,wire.removalAttempts);
        assertTrue(wire.read(a).isEmpty());
        assertInstanceOf(Add.class,wire.read(reconnect).getFirst());
        wire.rejectRemoval=reconnect;
        g.close();
        wire.rejectRemoval=null;
        network.close();
        assertInstanceOf(Remove.class,wire.read(reconnect).getFirst());
    }

    @Test void removalRetryDoesNotFloodOneTickOrOverlayAReplacementView() {
        var viewer=player(2);
        observers.add(viewer);
        var crowd=new ArrayList<PacketDisplays.Group>();
        for(int i=0;i<65;i++) crowd.add(group(1));
        tick(); wire.read(viewer);
        wire.rejectRemoval=viewer;
        for(var g:crowd) g.close();
        var replacement=group(1);
        wire.rejectRemoval=null;
        tick();
        assertEquals(32,wire.read(viewer).size());
        assertFalse(replacement.watching());
        tick();
        assertEquals(32,wire.read(viewer).size());
        assertFalse(replacement.watching());
        tick();
        var packets=wire.read(viewer);
        assertEquals(3,packets.size());
        assertInstanceOf(Remove.class,packets.getFirst());
        assertInstanceOf(Add.class,packets.get(1));
    }

    private PacketDisplays.Group motion() {
        var group=network.create(at,(owner,reason)->ends.add(reason),()->wakes++);
        group.motion(48,2);
        return group;
    }
    private static Transformation scaled(float x,float size) {
        return new Transformation(new Vector3f(x,0,0),new Quaternionf(),new Vector3f(size),new Quaternionf());
    }
    private static void animate(DisplayPart part,Transformation value) {
        part.setInterpolationDuration(2);
        part.setInterpolationDelay(0);
        part.setTransformation(value);
    }

    @Test void perViewerMotionKeepsMovementAndMetadataAndUsesItsOwnPoseBaseline() {
        var near=player(2); var far=player(32); var sleeper=player(70);
        observers.addAll(List.of(near,far,sleeper));
        var group=motion();
        var part=group.add(null,pose(0));
        group.track();
        tick();
        for(var viewer:observers) assertEquals(2,wire.read(viewer).size());
        int[] samples={0};
        int[] counts=new int[3];
        for(int t=0;t<20;t++) {
            int now=t;
            group.move(new Location(world,t*.01+.01,10,0));
            if(t==0) part.setTeleportDuration(3);
            if(t==3) part.setBrightness(new Display.Brightness(6,7));
            if(t%2==0) {
                group.sample(4,i->{ samples[0]++; return scaled(now+4,now>=2?2:1); });
                animate(part,scaled(t+2,t>=2?2:1));
            }
            tick();
            for(int i=0;i<observers.size();i++) {
                var packets=wire.read(observers.get(i));
                assertInstanceOf(Delta.class,packets.getLast());
                assertEquals(1,packets.stream().filter(Delta.class::isInstance).count());
                if(t==0) assertTrue((((Data)packets.getFirst()).mask()&TELEPORT)!=0);
                if(t==3) assertEquals(BRIGHTNESS,((Data)packets.getFirst()).mask());
                for(var packet:packets) if(packet instanceof Data data && (data.mask()&TRANSFORM)!=0) {
                    counts[i]++;
                    assertTrue((data.mask()&START)!=0);
                    assertEquals(i==0?2:4,data.state().duration());
                    assertEquals(t+(i==0?2:4),data.state().transform().getTranslation().x);
                    if(i==1 && t==4) assertTrue((data.mask()&SCALE)!=0,"missed scale must be restored");
                }
            }
        }
        assertArrayEquals(new int[]{10,5,0},counts);
        assertEquals(5,samples[0]);
        group.syncPose();
        part.setInterpolationDuration(0);
        tick();
        assertEquals(DURATION,((Data)wire.read(near).getFirst()).mask());
        assertEquals(DURATION,((Data)wire.read(far).getFirst()).mask());
        var last=(Data)wire.read(sleeper).getFirst();
        assertEquals(TRANSLATION|SCALE,last.mask());
        assertEquals(20,last.state().transform().getTranslation().x);
        tick();
        assertTrue(wire.delivered.isEmpty());
    }

    @Test void pendingFinalPoseSurvivesQuietTicksAndWake() {
        var far=player(30); var sleeper=player(80);
        observers.addAll(List.of(far,sleeper));
        var g=motion();
        var part=g.add(null,pose(0));
        g.track();
        tick(); wire.read(far); wire.read(sleeper);
        g.sample(4); animate(part,pose(2)); tick();
        assertEquals(4,((Data)wire.read(far).getFirst()).state().duration());
        g.sample(4); animate(part,scaled(3,2)); tick();
        tick(); tick();
        assertTrue(wire.delivered.isEmpty());
        tick();
        var catchUp=(Data)wire.read(far).getFirst();
        assertEquals(TRANSLATION|SCALE|DURATION|START,catchUp.mask());
        assertEquals(3,catchUp.state().transform().getTranslation().x);
        assertTrue(wire.read(sleeper).isEmpty());
        positions.put(sleeper.getUniqueId(),20.0);
        tick();
        var wake=(Data)wire.read(sleeper).getFirst();
        assertEquals(TRANSLATION|SCALE|DURATION|START,wake.mask());
        assertEquals(3,wake.state().transform().getTranslation().x);
        tick();
        assertTrue(wire.delivered.isEmpty());
    }

    @Test void perConnectionHysteresisAndFarLookAheadWithoutNearDelta() {
        var viewer=player(23);
        observers.add(viewer);
        var g=motion();
        var part=g.add(null,pose(0));
        g.track();
        tick(); wire.read(viewer);
        int[] probes={0};
        double[] distances={25,27,23,21,51,49,48};
        int[] durations={2,4,0,2,0,0,4};
        for(int i=0;i<distances.length;i++) {
            int index=i;
            positions.put(viewer.getUniqueId(),distances[i]);
            g.sample(4,partId->{ probes[0]++; return pose(100+index); });
            if(i!=1) animate(part,pose(i+1));
            tick();
            var packets=wire.read(viewer);
            if(durations[i]==0) assertTrue(packets.isEmpty());
            else {
                var data=(Data)packets.getFirst();
                assertEquals(durations[i],data.state().duration());
                if(i==1) assertEquals(101,data.state().transform().getTranslation().x);
            }
        }
        assertEquals(2,probes[0]);
        assertEquals(2,wakes,"wake on first observation and on return to active range");
    }

    @Test void coalesceModelsEvenWhenNearAndFarHaveDifferentDeadlines() {
        var near=player(2); var far=player(32); var asleep=player(80);
        observers.addAll(List.of(near,far,asleep));
        var parts=new ArrayList<DisplayPart>();
        for(int i=0;i<100;i++) {
            var g=motion();
            parts.add(g.add(null,pose(0)));
            g.track();
        }
        tick();
        for(var viewer:observers) assertEquals(200,wire.read(viewer).size());
        for(int t=1;t<=3;t++) {
            for(var part:parts) {
                part.group.move(new Location(world,t,10,0));
                part.group.sample(4);
                animate(part,pose(t));
            }
            tick();
            for(var viewer:observers) {
                assertEquals(1,wire.delivered.get(viewer).size());
                assertEquals(viewer==near || viewer==far && t==1 ? 200 : 100,wire.read(viewer).size());
            }
        }
    }

    @Test void encodingFailureRetiresAllLanesBeforeAnyStaleUpdates() {
        observers.addAll(List.of(player(1),player(32),player(60)));
        var g=motion();
        var part=g.add(null,pose(0));
        g.track();
        tick();
        wire.delivered.clear();
        wire.broken=true;
        g.move(new Location(world,1,10,0));
        g.sample(4,i->pose(4));
        animate(part,pose(2));
        tick();
        assertEquals(List.of(Reason.FAILURE),ends);
        assertEquals(0,network.size());
        for(var viewer:observers) {
            var packets=wire.read(viewer);
            assertEquals(1,packets.size());
            assertInstanceOf(Remove.class,packets.getFirst());
        }
    }
}

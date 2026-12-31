package lab.modelcore;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.*;
import java.util.*;
import java.util.logging.Logger;
import lab.modelcore.api.EntityAttachment;
import lab.modelcore.api.ModelDisplay;
import lab.modelcore.api.ViewerBudget;
import lab.modelcore.render.packet.DeliveryPolicy;
import lab.modelcore.api.NativeDisplay.Reason;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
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
    record Mount(List<Integer> ids) {}
    final class Wire implements DisplayPackets {
        int next;
        Player reject,rejectRemoval;
        int removalAttempts,metadataCalls;
        boolean broken,enableMount;
        final Map<Player,List<Object>> delivered=new IdentityHashMap<>();
        public int nextId(World world) { return ++next; }
        public Object spawn(int id,UUID uuid,Location at) { return new Add(id,uuid,at.clone()); }
        public Object metadata(int id,State state,int mask) {
            metadataCalls++;
            return new Data(id,state,mask);
        }
        public Object relative(int id,short x,short y,short z,byte yaw,byte pitch,boolean pos,boolean rot) {
            return new Delta(id,x,y,z,yaw,pitch,pos,rot);
        }
        public Object teleport(int id,Location at) { return new Jump(id,at.clone()); }
        public Object remove(int[] ids) { return new Remove(ids); }
        public Object passengers(int[] ids) {
            return enableMount ? new Mount(Arrays.stream(ids).boxed().toList()) : null;
        }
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

    @Test void namedProfilesFollowThePhysicalGroupAndReloadAtomically() {
        var near=player(1);
        var far=player(12);
        observers.addAll(List.of(near,far));
        var policy=RenderProfiles.read(Map.of("furniture",Map.of("max-distance",8,"max-vertical-distance",4,
            "models",List.of("shop:chair")),"display",Map.of("max-distance",0)));
        network.profiles(policy);
        var chair=group(3);
        chair.model("shop__chair.native");
        var variant=group(1);
        variant.inherit(chair);
        var other=group(1);
        assertEquals(ModelDisplay.Delivery.Source.MODEL,chair.delivery().source());
        assertEquals(ModelDisplay.Delivery.Source.GLOBAL,other.delivery().source());
        assertEquals(2,chair.delivery().hysteresis());
        for(var x:new double[]{1,9.1,11.1,9.1,7.1}) {
            boolean expected=x<8 || x<10 && chair.delivered(near);
            positions.put(near.getUniqueId(),x);
            tick();
            for(var g:List.of(chair,variant)) {
                assertEquals(expected,g.delivered(near),"x="+x);
                assertFalse(g.delivered(far));
            }
            assertTrue(other.delivered(far));
        }
        chair.profile("display");
        tick();
        assertTrue(chair.delivered(far));
        assertTrue(variant.delivered(far));
        assertEquals(ModelDisplay.Delivery.Source.INSTANCE,variant.delivery().source());
        assertThrows(IllegalArgumentException.class,()->network.profiles(RenderProfiles.EMPTY));
        assertThrows(IllegalArgumentException.class,()->chair.profile("missing"));
        assertEquals("display",chair.delivery().profile());
        chair.profile("");
        tick();
        assertFalse(variant.delivered(far));
        chair.move(at.clone().add(0,7,0));
        tick();
        assertFalse(chair.watching());
        chair.move(at.clone());
        tick();
        assertTrue(chair.delivered(near));
        network.profiles(RenderProfiles.EMPTY);
        tick();
        assertTrue(variant.delivered(far));
    }

    @Test void protectedMultipartExceptionsAreCountedAndEqualWaitersTakeTurns() {
        var viewer=player(1);
        observers.add(viewer);
        var protectedGroup=group(5);
        var waiting=List.of(group(2),group(2),group(2));
        network.budget(viewer,new ViewerBudget(ViewerBudget.Mode.APPLY,0,0,1,5,Map.of(),Set.of(protectedGroup.firstId())));
        tick();
        var report=network.budget(viewer).orElseThrow();
        assertEquals(5,report.renderedParts());
        assertEquals(5,report.protectedParts());
        assertEquals(5,report.overBudgetParts());
        assertTrue(protectedGroup.delivered(viewer));
        assertTrue(waiting.stream().noneMatch(g->g.delivered(viewer)));
        protectedGroup.close();
        network.budget(viewer,new ViewerBudget(ViewerBudget.Mode.APPLY,2,2,2,5,Map.of(),Set.of()));
        var seen=new HashSet<PacketDisplays.Group>();
        for(int step=0;step<200;step++) {
            tick();
            for(var g:waiting) if(g.delivered(viewer)) seen.add(g);
            report=network.budget(viewer).orElseThrow();
            assertEquals(2,report.renderedParts());
            assertTrue(report.switches()<=2);
            assertEquals(0,report.overBudgetParts());
        }
        assertEquals(Set.copyOf(waiting),seen);
    }

    @Test void distanceAndVerticalLimitsDoNotShareMembershipOrReconnectHistory() {
        var owner=new PackPublisher(plugin,wire,new DeliveryPolicy(3,6,2,1),128);
        var local=owner.virtual;
        var left=player(1);
        var right=player(12);
        observers.addAll(List.of(left,right));
        var groups=new ArrayList<PacketDisplays.Group>();
        for(int i=0;i<7;i++) {
            var g=local.create(at.clone().add(i==6?12:0,0,0),(o,r)->ends.add(r),()->wakes++);
            g.motion(48,2);
            g.add(null,pose(0));
            if(i==6) g.add(null,pose(1)); // A four-packet spawn remains atomic above the soft cap.
            g.track();
            groups.add(g);
        }
        var first=groups.getFirst();
        var last=groups.getLast();
        local.begin(); local.flush();
        assertEquals(6,wire.delivered.get(left).size());
        assertEquals(1,wire.delivered.get(right).size());
        assertEquals(12,wire.read(left).size());
        assertEquals(4,wire.read(right).size());
        assertEquals(1,lookups);
        assertEquals(2,locations);
        assertTrue(first.delivered(left));
        assertFalse(first.delivered(right));
        assertTrue(last.delivered(right));
        positions.put(left.getUniqueId(),6.75);
        local.begin(); local.flush();
        assertTrue(first.inRange(left));
        assertTrue(first.delivered(left));
        assertTrue(last.delivered(left));
        assertEquals(4,wire.read(left).size());
        var replacement=player(1);
        observers.set(0,replacement);
        local.begin(); local.flush();
        assertFalse(first.delivered(left));
        assertFalse(first.delivered(replacement));
        assertFalse(first.inRange(replacement));
        assertEquals(4,wire.read(replacement).size());
        positions.put(replacement.getUniqueId(),6.);
        local.begin(); local.flush();
        assertEquals(12,wire.read(replacement).size());
        last.move(at.clone().add(12,3.01,0));
        local.begin(); local.flush();
        assertFalse(last.watching());
        assertInstanceOf(Remove.class,wire.read(right).getFirst());
        assertInstanceOf(Remove.class,wire.read(replacement).getFirst());
        last.move(at.clone().add(12,2.5,0));
        local.begin(); local.flush();
        assertFalse(last.watching());
        last.move(at.clone().add(12,2,0));
        local.begin(); local.flush();
        assertTrue(last.delivered(right));
        assertFalse(last.delivered(replacement));
        assertEquals(4,wire.read(right).size());
        assertTrue(ends.isEmpty());
    }

    @Test void packetPolicyThresholdsAndDisabledDefaults() {
        assertEquals(DeliveryPolicy.DEFAULT,DeliveryPolicy.read(new YamlConfiguration()));
        assertTrue(DeliveryPolicy.DEFAULT.visible(at,at.clone().add(0,4000,0),Double.MAX_VALUE,false));
        var vertical=new DeliveryPolicy(4096,0,2.5,1.5);
        assertTrue(vertical.visible(at,at.clone().add(0,-4,0),Double.MAX_VALUE,true));
        assertFalse(vertical.visible(at,at.clone().add(0,-4,0),Double.MAX_VALUE,false));
        assertFalse(new DeliveryPolicy(1,12,0,0).visible(at,at,145,true));
        for(var key:List.of("bundle-size","max-distance","max-vertical-distance","hysteresis")) {
            var config=new YamlConfiguration();
            for(Object value:List.of(-1,4097,Double.NaN,"3",Double.POSITIVE_INFINITY)) {
                config.set("network."+key,value);
                assertThrows(IllegalArgumentException.class,()->DeliveryPolicy.read(config));
            }
        }
    }

    // A token for the real wire's item-model reference. No registry or server singleton.
    private static final class Resource extends ItemStack {
        final String path;
        Resource(String path) { this.path=path; }
        @Override public String toString() { return path; }
        @Override public boolean equals(Object other) { return other instanceof Resource r && path.equals(r.path); }
        @Override public int hashCode() { return path.hashCode(); }
    }
    private static PacketDisplays.ItemSelector levels(String id) {
        var plan=new lab.modelcore.pack.NativeLod(2,List.of(
            new lab.modelcore.pack.NativeLod.Level(0,18,List.of(id)),
            new lab.modelcore.pack.NativeLod.Level(12,12,List.of("native_lod/"+id+"/1/0")),
            new lab.modelcore.pack.NativeLod.Level(28,6,List.of("native_lod/"+id+"/2/0"))));
        var selections=new PacketDisplays.ItemSelection[3];
        for(int i=0;i<3;i++) selections[i]=new PacketDisplays.ItemSelection(i,
            new ItemStack[]{new Resource(plan.levels().get(i).items().getFirst())});
        return (player,distance,previous)->selections[plan.choose(distance,previous)];
    }
    private static Data item(List<Object> packets,int id,int mask,String path) {
        var updates=packets.stream().filter(Data.class::isInstance).map(Data.class::cast)
            .filter(data->data.id()==id && (data.mask()&ITEM)!=0).toList();
        assertEquals(1,updates.size(),packets::toString);
        var data=updates.getFirst();
        assertEquals(mask,data.mask());
        assertEquals(new Resource(path),data.state().item());
        return data;
    }

    @Test void actualItemsFollowEachConnectionEvenWithSharedAudienceAndNoNewPose() {
        var near=player(4); var far=player(35);
        observers.addAll(List.of(near,far));
        // Exercise the verified-membership shortcut on the final group.
        for(int i=0;i<6;i++) group(1);
        var g=motion();
        var part=g.add(new Resource("model"),pose(3));
        g.items(levels("model"));
        g.track();
        assertEquals(-1,g.lod(near));
        tick();
        var a=item(wire.read(near),part.wireId,INITIAL,"model");
        var b=item(wire.read(far),part.wireId,INITIAL,"native_lod/model/2/0");
        assertSame(a.state().transform(),b.state().transform());
        assertEquals(0,g.lod(near));
        assertEquals(2,g.lod(far));
        tick();
        assertTrue(wire.delivered.isEmpty());
        positions.put(near.getUniqueId(),35.0);
        positions.put(far.getUniqueId(),4.0);
        tick();
        item(wire.read(near),part.wireId,ITEM,"native_lod/model/2/0");
        item(wire.read(far),part.wireId,ITEM,"model");
        assertEquals(1,g.switches(near));
        assertEquals(1,g.switches(far));
        for(double d:List.of(27.8,28.2,26.,29.9,27.)) {
            positions.put(near.getUniqueId(),d);
            tick();
            assertTrue(wire.delivered.isEmpty());
        }
        // A moving host crosses the distance boundary while its observers stand still.
        g.move(new Location(world,2,10,0));
        tick();
        var moved=wire.read(near);
        item(moved,part.wireId,ITEM,"native_lod/model/1/0");
        assertInstanceOf(Delta.class,moved.getLast());
        assertInstanceOf(Delta.class,wire.read(far).getFirst());
        assertEquals(2,g.switches(near));
        assertEquals(1,g.lod(near));
        assertEquals(2*lookups,locations);
    }

    @Test void changingGeometryDoesNotReplaceFarLookAheadOrResetInterpolation() {
        var near=player(4); var far=player(35); var same=player(36);
        observers.addAll(List.of(near,far,same));
        var g=motion();
        var part=g.add(new Resource("bird"),pose(0));
        g.items(levels("bird"));
        g.track();
        tick();
        wire.read(near);
        assertSame(wire.read(far).getLast(),wire.read(same).getLast(),"share initial metadata by selection");
        animate(part,pose(2));
        g.sample(4,i->pose(4));
        tick();
        var close=(Data)wire.read(near).getFirst();
        var distant=(Data)wire.read(far).getFirst();
        assertSame(distant,wire.read(same).getFirst());
        assertEquals(2,close.state().duration());
        assertEquals(4,distant.state().duration());
        assertEquals(4,distant.state().transform().getTranslation().x());
        // The animation cadence is still FAR and its next sample is not due.
        positions.put(far.getUniqueId(),25.);
        tick();
        item(wire.read(far),part.wireId,ITEM,"native_lod/bird/1/0");
        assertTrue(wire.delivered.isEmpty());
        part.setBrightness(new Display.Brightness(5,7));
        positions.put(far.getUniqueId(),35.);
        tick();
        var light=item(wire.read(far),part.wireId,ITEM|BRIGHTNESS,"native_lod/bird/2/0");
        assertEquals(new Display.Brightness(5,7),light.state().brightness());
        for(var other:List.of(near,same)) assertEquals(BRIGHTNESS,((Data)wire.read(other).getFirst()).mask());
        tick();
        positions.put(far.getUniqueId(),25.);
        animate(part,pose(6));
        g.sample(4,i->pose(8));
        tick();
        var mixed=item(wire.read(far),part.wireId,ITEM|TRANSLATION|START,"native_lod/bird/1/0");
        assertEquals(8,mixed.state().transform().getTranslation().x());
        assertEquals(4,mixed.state().duration());
        assertEquals(6,((Data)wire.read(near).getFirst()).state().transform().getTranslation().x());
    }

    @Test void staticModelCanStartReplaceAndStopLodAfterTracking() {
        var viewer=player(35);
        observers.add(viewer);
        var g=network.create(at,(owner,reason)->ends.add(reason),null);
        var part=g.add(new Resource("first"),pose(0));
        g.track();
        tick();
        item(wire.read(viewer),part.wireId,INITIAL,"first");
        g.items(levels("first"));
        tick();
        item(wire.read(viewer),part.wireId,ITEM,"native_lod/first/2/0");
        part.setItemStack(new Resource("second"));
        g.items(levels("second"));
        tick();
        item(wire.read(viewer),part.wireId,ITEM,"native_lod/second/2/0");
        part.setItemStack(new Resource("second-variant"));
        tick();
        assertTrue(wire.delivered.isEmpty(),"base stack changes must not overwrite active substitutions");
        g.items(null);
        tick();
        item(wire.read(viewer),part.wireId,ITEM,"second-variant");
        assertEquals(0,g.lod(viewer));
        part.setTransformation(pose(1));
        tick();
        assertEquals(TRANSLATION,((Data)wire.read(viewer).getFirst()).mask());
        assertTrue(ends.isEmpty());
    }

    @Test void failedLodWriteWaitsForDestroyThenReseedsAndNeverFollowsUuid() {
        var a=player(4); var b=player(35);
        observers.addAll(List.of(a,b));
        var g=motion();
        var part=g.add(new Resource("old"),pose(0));
        g.items(levels("old"));
        g.track();
        tick();
        wire.delivered.clear();
        wire.reject=a;
        wire.rejectRemoval=a;
        positions.put(a.getUniqueId(),35.);
        tick();
        assertEquals(-1,g.lod(a));
        assertEquals(2,g.lod(b));
        assertTrue(wire.delivered.isEmpty());
        wire.reject=null;
        tick();
        wire.rejectRemoval=null;
        tick();
        assertTrue(wire.delivered.isEmpty());
        tick();
        var retry=wire.read(a);
        assertInstanceOf(Remove.class,retry.getFirst());
        assertInstanceOf(Add.class,retry.get(1));
        item(retry,part.wireId,INITIAL,"native_lod/old/2/0");
        assertEquals(0,g.switches(a));
        g.visible(a,false);
        assertEquals(-1,g.lod(a));
        assertInstanceOf(Remove.class,wire.read(a).getFirst());
        g.visible(a,true);
        tick();
        item(wire.read(a),part.wireId,INITIAL,"native_lod/old/2/0");
        // Inside the dead zone a fresh connection starts at LOD1, the old one was LOD2.
        var replacement=player(4);
        observers.set(0,replacement);
        positions.put(replacement.getUniqueId(),27.);
        tick();
        assertEquals(-1,g.lod(a));
        assertEquals(1,g.lod(replacement));
        item(wire.read(replacement),part.wireId,INITIAL,"native_lod/old/1/0");
        assertInstanceOf(Remove.class,wire.read(a).getFirst());
        assertTrue(wire.read(b).isEmpty());
        g.close();
        assertEquals(-1,g.lod(replacement));
        assertEquals(0,network.size());
    }

    @Test void linearDeltaSharingComparesEveryAxisAndNeverMutatesPriorValues() throws Throwable {
        record Linear(short x,short y,short z) {}
        var type=MethodType.methodType(void.class,short.class,short.class,short.class);
        var create=MethodHandles.lookup().findConstructor(Linear.class,type)
            .asType(type.changeReturnType(Object.class));
        var cache=new VanillaPackets.LinearDeltas(create);
        short x=Short.MIN_VALUE,y=0,z=Short.MAX_VALUE;
        var original=cache.get(x,y,z);
        for(int i=1;i<10;i++) assertSame(original,cache.get(x,y,z));
        assertEquals(new Linear(y,y,z),cache.get(y,y,z));
        assertEquals(new Linear(y,x,z),cache.get(y,x,z));
        var last=cache.get(y,x,x);
        assertEquals(new Linear(y,x,x),last);
        assertEquals(new Linear(x,y,z),original);
        cache.clear();
        assertNotSame(last,cache.get(y,x,x));
    }

    @Test void bundleSnapshotSurvivesImmediateBufferReuseAndRejectsNulls() {
        for(int count:new int[]{2,15,16,BATCH_LIMIT}) {
            var pending=new ArrayList<Object>();
            for(int i=0;i<count;i++) pending.add(i);
            var snapshot=VanillaPackets.snapshot(pending);
            pending.set(count-1,null);
            assertThrows(NullPointerException.class,()->VanillaPackets.snapshot(pending));
            pending.clear();
            assertEquals(count,snapshot.size());
            assertEquals(count-1,snapshot.getLast());
            assertThrows(UnsupportedOperationException.class,()->snapshot.removeFirst());
        }
    }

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

    @Test void sceneCostsAreBoundedAndSeparateOwners() {
        var a=player(1); var b=player(2);
        observers.addAll(List.of(a,b));
        var first=group(1); var second=group(1);
        first.cost=new SceneCosts.Key("First","gear","native","world");
        second.cost=new SceneCosts.Key("Second","gear","native","world");
        packs.costs.start(2);
        tick();
        packs.costs.finishTick();
        assertEquals(4,packs.costs.row(first.cost).get(SceneCosts.Metric.PACKETS));
        assertEquals(2,packs.costs.row(second.cost).get(SceneCosts.Metric.OBSERVERS));
        assertEquals(1,packs.costs.row(first.cost).get(SceneCosts.Metric.INSTANCES));
        first.close();
        tick(); packs.costs.finishTick();
        assertFalse(packs.costs.active());
        assertTrue(second.delivered(b));
        assertEquals(4,packs.costs.row(second.cost).get(SceneCosts.Metric.PACKETS));
        var output=packs.costs.report(SceneCosts.Metric.PACKETS);
        assertTrue(output.getFirst().contains("keys=1"));
        assertTrue(output.get(1).startsWith("First "));
        assertFalse(output.toString().contains(a.getUniqueId().toString()));
        assertEquals("unknown",new SceneCosts.Key("private/path","gear","native","world").owner());
        second.close();
    }

    @Test void sceneBudgetReservesCleanupAndKeepsIndependentConnections() {
        var a=player(1); var b=player(2);
        observers.addAll(List.of(a,b));
        var first=group(1); var second=group(1); var third=group(1);
        first.items(levels("gear")); second.items(levels("gear")); third.items(levels("gear"));
        network.budget(a,new ViewerBudget(ViewerBudget.Mode.OBSERVE,1,2,8,0,Map.of(),Set.of()));
        network.budget(b,new ViewerBudget(ViewerBudget.Mode.APPLY,1,2,8,0,Map.of(),Set.of()));
        tick();
        assertEquals(3,network.budget(a).orElseThrow().renderedParts());
        assertEquals(2,network.budget(b).orElseThrow().renderedParts());
        assertEquals(0,second.lod(a));
        assertEquals(2,second.lod(b));
        assertTrue(third.delivered(a)); assertFalse(third.delivered(b));
        wire.read(a); wire.read(b);
        first.visible(b,false);
        tick();
        assertTrue(wire.read(b).stream().anyMatch(Remove.class::isInstance));
        assertTrue(first.delivered(a)); assertFalse(first.delivered(b));
        assertTrue(third.delivered(b));
        network.budget(b,ViewerBudget.OFF);
        tick();
        assertEquals(0,third.lod(b));
        assertTrue(network.budget(b).isEmpty());
        network.quit(a);
        assertTrue(network.budget(a).isEmpty());
        for(var g:List.of(first,second,third)) g.close();
        assertEquals(0,network.size());
    }
    @Test void tickerSamplesStopAtTheRequestedWindowAndClear() {
        var costs=new SceneCosts();
        costs.start(3);
        for(int i=0;i<4;i++){ costs.beginTick(); costs.finishTick(); }
        assertFalse(costs.active());
        var result=costs.report(SceneCosts.Metric.PACKETS);
        assertTrue(result.get(1).startsWith("ModelCore ticker n=3 p50/95/99/max ns="));
        assertTrue(result.get(1).contains("allocated-B="));
        costs.clear();
        assertEquals(1,costs.report(SceneCosts.Metric.PACKETS).size());
    }

    @Test void switchingFromObservationRespectsTheFirstFrameLimit() {
        var a=player(1); var b=player(2);
        observers.addAll(List.of(a,b));
        var models=new ArrayList<PacketDisplays.Group>();
        for(int i=0;i<100;i++) models.add(group(1));
        for(var mode:List.of(ViewerBudget.Mode.OBSERVE,ViewerBudget.Mode.APPLY)) {
            network.budget(a,new ViewerBudget(mode,20,50,10,6,Map.of(),Set.of()));
            network.budget(b,new ViewerBudget(mode,50,80,10,6,Map.of(),Set.of()));
            for(int step=0;step<20;step++) {
                tick();
                for(var connection:List.of(a,b)) {
                    var report=network.budget(connection).orElseThrow();
                    assertTrue(report.switches()<=10,mode+" tick "+step+" "+report);
                    assertEquals(models.stream().filter(g->g.delivered(connection)).count(),report.renderedParts());
                    if(mode==ViewerBudget.Mode.OBSERVE) assertEquals(100,report.renderedParts());
                    else if(step==0) {
                        assertEquals(90,report.renderedParts());
                        assertEquals(90,report.full());
                    }
                    wire.read(connection);
                }
            }
        }
        assertEquals(50,network.budget(a).orElseThrow().renderedParts());
        assertEquals(80,network.budget(b).orElseThrow().renderedParts());
        models.forEach(PacketDisplays.Group::close);
    }

    @Test void sceneBudgetBoundsSpawnAndProtectsInteraction() {
        var viewer=player(1);
        observers.add(viewer);
        var groups=new ArrayList<PacketDisplays.Group>();
        for(int i=0;i<10;i++) groups.add(group(1));
        network.budget(viewer,new ViewerBudget(ViewerBudget.Mode.APPLY,4,4,2,3,Map.of(),Set.of()));
        tick();
        var starts=wire.read(viewer).stream().filter(Add.class::isInstance).map(Add.class::cast).toList();
        assertEquals(2,starts.size());
        tick();
        assertEquals(4,network.budget(viewer).orElseThrow().renderedParts());
        network.budget(viewer,new ViewerBudget(ViewerBudget.Mode.APPLY,0,0,12,0,Map.of(),Set.of(starts.getFirst().uuid())));
        tick();
        assertTrue(groups.getFirst().delivered(viewer));
        assertEquals(1,network.budget(viewer).orElseThrow().renderedParts());
        viewing=world();
        tick();
        assertEquals(0,network.budget(viewer).orElseThrow().eligibleParts());
        groups.forEach(PacketDisplays.Group::close);
    }

    @Test void sceneBudgetHidesBeforeWakeAndReservesDwellSlots() {
        var viewer=player(1);
        observers.add(viewer);
        var first=group(1);
        var second=group(1);
        second.moveLoaded(new Location(world,12,10,0));
        network.budget(viewer,new ViewerBudget(ViewerBudget.Mode.APPLY,1,1,2,3,Map.of(),Set.of()));
        tick();
        assertEquals(1,wakes);
        assertTrue(first.delivered(viewer));
        assertEquals(Double.POSITIVE_INFINITY,second.nearest);
        positions.put(viewer.getUniqueId(),12.);
        for(int i=0;i<2;i++) {
            tick();
            assertEquals(1,wakes);
            assertFalse(second.delivered(viewer));
            assertEquals(1,network.budget(viewer).orElseThrow().renderedParts());
        }
        tick();
        assertEquals(2,wakes);
        assertTrue(second.delivered(viewer));
        assertFalse(first.delivered(viewer));
        assertEquals(2,network.budget(viewer).orElseThrow().switches());
        first.close(); second.close();
        tick();
        assertEquals(0,network.budget(viewer).orElseThrow().eligibleParts());
    }

    @Test void sceneBudgetRanksByPriorityThenCoverageAndCreationOrder() {
        var viewer=player(1);
        observers.add(viewer);
        var first=group(1);
        var second=group(1);
        var large=group(2);
        var distant=group(1);
        distant.moveLoaded(new Location(world,10,10,0));
        var high=Map.of(distant.firstId(),Integer.MAX_VALUE);
        network.budget(viewer,new ViewerBudget(ViewerBudget.Mode.APPLY,3,3,10,0,high,Set.of()));
        tick();
        assertTrue(distant.delivered(viewer));
        assertTrue(large.delivered(viewer));
        assertFalse(first.delivered(viewer));
        assertFalse(second.delivered(viewer));
        network.budget(viewer,new ViewerBudget(ViewerBudget.Mode.APPLY,1,1,10,0,
            Map.of(large.firstId(),Integer.MIN_VALUE),Set.of()));
        tick();
        assertTrue(first.delivered(viewer));
        assertFalse(second.delivered(viewer));
        assertFalse(large.delivered(viewer));
        assertFalse(distant.delivered(viewer));
        for(int i=0;i<65;i++) tick();
        assertTrue(second.delivered(viewer));
        assertFalse(first.delivered(viewer));
        for(var group:List.of(first,second,large,distant)) group.close();
        tick();
        assertEquals(0,network.budget(viewer).orElseThrow().eligibleParts());
    }

    @Test void sceneCostBench() {
        var a=player(1); var b=player(2);
        observers.addAll(List.of(a,b));
        var groups=new ArrayList<PacketDisplays.Group>();
        for(int i=0;i<100;i++) {
            var g=group(1);
            g.cost=new SceneCosts.Key(i%2==0?"A":"B","gear","native","world");
            groups.add(g);
        }
        for(String test:List.of("off","sample","observe","apply")) {
            var mode=test.equals("apply")?ViewerBudget.Mode.APPLY:test.equals("observe")?ViewerBudget.Mode.OBSERVE:ViewerBudget.Mode.OFF;
            network.budget(a,new ViewerBudget(mode,20,50,10,6,Map.of(),Set.of()));
            network.budget(b,new ViewerBudget(mode,50,80,10,6,Map.of(),Set.of()));
            if(test.equals("sample")) packs.costs.start(750);
            for(int round=0;round<3;round++) {
                long[] times=new long[200];
                long nA=0,nB=0;
                for(int i=-50;i<200;i++) {
                    int step=i;
                    long start=System.nanoTime();
                    for(var g:groups) g.moveLoaded(new Location(world,0,10,.002*step));
                    tick(); packs.costs.finishTick();
                    if(i>=0) times[i]=System.nanoTime()-start;
                    int left=wire.read(a).size(),right=wire.read(b).size();
                    if(i>=0) { nA+=left; nB+=right; }
                }
                Arrays.sort(times);
                System.out.printf(Locale.ROOT,"scene bench %s round=%d n=100 warm=50 ticks=200 P50/95/99/max-us=%.2f/%.2f/%.2f/%.2f sends=%d/%d%n",
                    test,round,times[99]/1000.,times[189]/1000.,times[197]/1000.,times[199]/1000.,nA,nB);
            }
        }
        groups.forEach(PacketDisplays.Group::close);
    }

    private enum Geometry { FULL, AUTO, SWITCH }

    /** Fixed positions and pose cadence. The wire records metadata, not encoded byte lengths.
     * Time covers simulated frame production, interest, selection and delivery to the fake wire.
     * Exclude spawn, warm-up, assertion/packet inspection and teardown from timed windows. */
    @Test void geometryTrafficAtFixedCadence() {
        var near=player(4); var far=player(35);
        observers.addAll(List.of(near,far));
        // Prime each hot path at the largest population before comparing smaller scenes.
        for(var mode:Geometry.values()) measureGeometry(100,mode,near,far,true);
        for(int count:new int[]{1,10,25,50,100}) for(var mode:Geometry.values())
            measureGeometry(count,mode,near,far,false);
        assertTrue(ends.isEmpty());
    }
    private void measureGeometry(int count,Geometry mode,Player near,Player far,boolean warmup) {
        var body=new Resource("body");
        var selections=new PacketDisplays.ItemSelection[3];
        var plan=new ArrayList<lab.modelcore.pack.NativeLod.Level>();
        for(int i=0;i<3;i++) {
            var trim=new Resource("trim"+i);
            selections[i]=new PacketDisplays.ItemSelection(i,new ItemStack[]{body,trim});
            plan.add(new lab.modelcore.pack.NativeLod.Level(i==0?0:i==1?12:28,18-6*i,List.of(body.path,trim.path)));
        }
        var lod=new lab.modelcore.pack.NativeLod(2,plan);
        int[] cycle={0,1,2,1},forced={0};
        PacketDisplays.ItemSelector selector=(viewer,distance,previous)->
            selections[mode==Geometry.SWITCH && viewer==far ? forced[0] : lod.choose(distance,previous)];
        var moving=new ArrayList<DisplayPart>();
        for(int i=0;i<count;i++) {
            var g=motion();
            moving.add(g.add(body,pose(0)));
            g.add(selections[0].items()[1],pose(1));
            if(mode!=Geometry.FULL) g.items(selector);
            g.track();
        }
        tick();
        var trim=selections[mode==Geometry.AUTO?2:0].items()[1];
        for(var viewer:observers) {
            var spawned=wire.read(viewer);
            assertEquals(count*4,spawned.size());
            for(var item:spawned) if(item instanceof Data data && data.state().item()!=body)
                assertSame(viewer==far?trim:selections[0].items()[1],data.state().item());
        }
        final int window=160,seconds=window/20;
        long[] times=new long[warmup?2:5];
        // Warm up one complete window. The schedule is phase-aligned across all modes.
        for(int run=-1;run<times.length;run++) {
            long nanos=0;
            int calls=wire.metadataCalls,positionsBefore=locations;
            int sends=0,items=0,nearPoses=0,farPoses=0;
            for(int t=0;t<window;t++) {
                int frame=(run+1)*window+t;
                forced[0]=cycle[t/20%cycle.length];
                long start=System.nanoTime();
                network.begin();
                if(t%2==0) for(var part:moving) {
                    animate(part,pose((frame+2)/1024f));
                    part.group.sample(4,i->i==0 ? pose((frame+4)/1024f) : null);
                }
                network.flush();
                nanos+=System.nanoTime()-start;
                for(var packets:wire.delivered.values()) sends+=packets.size();
                for(var packet:wire.read(near)) {
                    var data=(Data)packet;
                    assertEquals(TRANSLATION,data.mask()&(TRANSFORM|ITEM));
                    nearPoses++;
                }
                for(var packet:wire.read(far)) {
                    var data=(Data)packet;
                    if((data.mask()&ITEM)!=0) {
                        assertEquals(ITEM,data.mask());
                        assertSame(selections[forced[0]].items()[1],data.state().item());
                        items++;
                    } else {
                        assertEquals(TRANSLATION,data.mask()&TRANSFORM);
                        farPoses++;
                    }
                }
            }
            if(run<0) continue;
            times[run]=nanos;
            assertEquals(2*window,locations-positionsBefore);
            assertEquals(10*seconds*count,nearPoses);
            assertEquals(5*seconds*count,farPoses);
            assertEquals(mode==Geometry.SWITCH?count*seconds:0,items);
            assertEquals(nearPoses+farPoses+items,wire.metadataCalls-calls);
            assertEquals(15*seconds,sends,"extra trim metadata should share the far pose bundle");
            if(!warmup && run==times.length-1) {
                Arrays.sort(times);
                System.out.printf(Locale.ROOT,
                    "geometry instances=%d mode=%s windows=%dx%d near/s=%d far/s=%d items/s=%d metadata/s=%d sends/s=%d wall_us/tick(min,median,max)=%.2f,%.2f,%.2f%n",
                    count,mode,times.length,window,nearPoses/seconds,farPoses/seconds,items/seconds,
                    (wire.metadataCalls-calls)/seconds,sends/seconds,times[0]/(1000.*window),
                    times[times.length/2]/(1000.*window),times[times.length-1]/(1000.*window));
            }
        }
        for(var part:moving) part.group.close();
        wire.delivered.clear();
        assertEquals(0,network.size());
    }

    @Test void nativeMountKeepsPartsAndMetadataAndMovesOnlyOneRootPerObserver() {
        wire.enableMount=true;
        var near=player(1);
        var far=player(31);
        var asleep=player(60);
        observers.addAll(List.of(near,far,asleep));
        var g=motion();
        var parts=new ArrayList<DisplayPart>();
        for(int i=0;i<3;i++) parts.add(g.add(null,pose(i)));
        g.track();
        tick();
        for(var viewer:observers) {
            var spawn=wire.read(viewer);
            assertEquals(7,spawn.size());
            for(int i=0;i<3;i++) {
                assertEquals(i+1,((Add)spawn.get(2*i)).id());
                assertEquals(INITIAL,((Data)spawn.get(2*i+1)).mask());
            }
            assertEquals(new Mount(List.of(1,2,3)),spawn.getLast());
        }
        for(var part:parts) part.setTeleportDuration(2);
        g.move(new Location(world,1,10,0));
        g.sample(4,i->i==2?pose(9):null);
        animate(parts.getLast(),pose(4));
        tick();
        var move=new Delta(1,4096,0,0,(byte)0,(byte)0,true,false);
        for(var viewer:observers) {
            var messages=wire.read(viewer);
            assertEquals(4,messages.size());
            assertEquals(TELEPORT,((Data)messages.getFirst()).mask());
            assertEquals(move,messages.get(1));
            var last=(Data)messages.getLast();
            assertEquals(3,last.id());
            assertTrue((last.mask()&TELEPORT)!=0);
            if(viewer==asleep) assertEquals(TELEPORT,last.mask());
            else {
                assertTrue((last.mask()&START)!=0);
                assertEquals(viewer==near?4:9,last.state().transform().getTranslation().x);
                assertEquals(viewer==near?2:4,last.state().duration());
            }
        }
        g.move(new Location(world,2,10,0));
        tick();
        for(var viewer:observers) assertEquals(List.of(move),wire.read(viewer));
        g.close();
        for(var viewer:observers) assertArrayEquals(new int[]{1,2,3},((Remove)wire.read(viewer).getFirst()).ids());
    }

    @Test void nativeMountRebasesWithQuantizedAnglesAndCoordinatesAfterTurnsSnapsAndJumps() {
        wire.enableMount=true;
        var viewer=player(1);
        observers.add(viewer);
        var g=motion();
        var root=g.add(null,pose(0));
        var child=g.add(null,pose(1));
        g.move(new Location(world,0,10.00002,0));
        root.setTeleportDuration(2);
        child.setTeleportDuration(2);
        g.track();
        tick(); wire.read(viewer);
        g.move(new Location(world,1,10.00004,0));
        tick();
        assertEquals(1,wire.read(viewer).size());
        g.move(new Location(world,2.00003,10.00007,0,91,-1));
        tick();
        var sync=wire.read(viewer);
        assertEquals(2,sync.size());
        for(int i=0;i<2;i++) {
            var jump=(Jump)sync.get(i);
            assertEquals(i+1,jump.id());
            assertEquals(2,jump.at().getX());
            assertEquals(10.00002,jump.at().getY());
            assertEquals(90,jump.at().getYaw());
            assertEquals(-360f/256f,jump.at().getPitch());
        }
        // Additional moves must restart both clocks until the turn has settled.
        g.move(new Location(world,3,10,0,91,-1));
        tick();
        var turning=wire.read(viewer);
        assertEquals(2,turning.size());
        assertEquals(4096,((Delta)turning.getLast()).x());
        root.setTeleportDuration(1);
        child.setTeleportDuration(1);
        g.move(new Location(world,4,10,0,91,-1));
        tick();
        assertEquals(2,wire.read(viewer).stream().filter(Delta.class::isInstance).count());
        g.move(new Location(world,5,10,0,91,-1));
        tick();
        assertEquals(1,wire.read(viewer).size());
        root.setTeleportDuration(0);
        child.setTeleportDuration(0);
        g.move(new Location(world,6,10,0,91,-1));
        tick();
        var snaps=wire.read(viewer);
        for(int i=0;i<2;i++) {
            assertEquals(TELEPORT,((Data)snaps.get(2*i)).mask());
            assertEquals(6,((Jump)snaps.get(2*i+1)).at().getX());
        }
        root.setTeleportDuration(1);
        child.setTeleportDuration(1);
        g.move(new Location(world,7,10,0,91,-1));
        tick();
        assertEquals(1,wire.read(viewer).stream().filter(Delta.class::isInstance).count());
        g.move(new Location(world,33.333,10,0,91,-1));
        tick();
        var absolute=wire.read(viewer);
        assertEquals(2,absolute.size());
        for(var message:absolute) {
            assertEquals(33.333,((Jump)message).at().getX());
            assertEquals(91,((Jump)message).at().getYaw());
        }
    }

    @Test void nativeMountRespawnsOnlyAfterCleanupAndNeverAppliesToSinglePartsOrOtherBackends() {
        wire.enableMount=true;
        var viewer=player(3);
        observers.add(viewer);
        var other=group(2);
        var single=motion();
        single.add(null,pose(0));
        single.track();
        tick();
        assertEquals(6,wire.read(viewer).size());
        other.close();
        single.close();
        wire.read(viewer);
        var g=motion();
        g.add(null,pose(0)).setTeleportDuration(2);
        g.add(null,pose(1)).setTeleportDuration(2);
        g.track();
        tick();
        var link=(Mount)wire.read(viewer).getLast();
        wire.reject=viewer;
        wire.rejectRemoval=viewer;
        g.move(new Location(world,1,10,0));
        tick();
        wire.reject=null;
        tick();
        assertTrue(wire.read(viewer).isEmpty());
        wire.rejectRemoval=null;
        g.move(new Location(world,2,10,0));
        tick(); tick();
        var restart=wire.read(viewer);
        assertEquals(6,restart.size());
        assertInstanceOf(Remove.class,restart.getFirst());
        assertEquals(2,((Add)restart.get(1)).at().getX());
        assertEquals(link,restart.getLast());
        var replacement=player(3);
        observers.set(0,replacement);
        tick();
        assertInstanceOf(Remove.class,wire.read(viewer).getFirst());
        assertEquals(link,wire.read(replacement).getLast());
    }

    @Test void movementBetweenSamplesPreservesBandsDeadlinesAndEveryPart() {
        var viewer=player(30);
        observers.add(viewer);
        var g=motion();
        var part=g.add(null,pose(0));
        g.add(null,pose(1));
        g.track();
        tick(); wire.read(viewer);
        g.sample(4);
        animate(part,pose(2));
        tick();
        assertEquals(4,((Data)wire.read(viewer).getFirst()).state().duration());
        // A move-only tick enters NEAR and cancels the old FAR deadline.
        positions.put(viewer.getUniqueId(),20.0);
        g.move(new Location(world,1,10,0,90,0));
        tick();
        var first=wire.read(viewer);
        assertEquals(List.of(new Delta(1,4096,0,0,(byte)64,(byte)0,true,true),
                             new Delta(2,4096,0,0,(byte)64,(byte)0,true,true)),first);
        // Crossing back to FAR before the deadline must send a fresh pose.
        positions.put(viewer.getUniqueId(),30.0);
        g.sample(4);
        animate(part,pose(4));
        tick();
        var fresh=(Data)wire.read(viewer).getFirst();
        assertEquals(4,fresh.state().duration());
        assertEquals(4,fresh.state().transform().getTranslation().x);
        // Even a move-only teleport must advance hysteresis. The next
        // observation is in the dead band and should retain NEAR.
        g.move(new Location(world,10,10,0));
        tick();
        var jumps=wire.read(viewer);
        assertEquals(2,jumps.size());
        assertInstanceOf(Jump.class,jumps.getFirst());
        assertInstanceOf(Jump.class,jumps.getLast());
        positions.put(viewer.getUniqueId(),35.0);
        g.sample(4);
        animate(part,pose(6));
        tick();
        assertEquals(2,((Data)wire.read(viewer).getFirst()).state().duration());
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

    @Test void equalConnectionsInDifferentChunkIterationOrdersStillShareABundle() {
        // Two UUIDs in the same HashMap bin. The server can return either order per chunk.
        var a=player(1); var b=player(17);
        byChunkX.put(0,List.of(a,b));
        byChunkX.put(1,List.of(b,a));
        var one=group(1);
        var two=group(1);
        two.move(new Location(world,16,10,0));
        tick();
        for(var viewer:List.of(a,b)) {
            assertEquals(1,wire.delivered.get(viewer).size());
            assertEquals(4,wire.read(viewer).size());
        }
        for(int i=1;i<=20;i++) {
            one.move(new Location(world,i*.1,10,0));
            two.move(new Location(world,16+i*.1,10,0));
            tick();
            for(var viewer:List.of(a,b)) {
                assertEquals(1,wire.delivered.get(viewer).size());
                var moves=wire.read(viewer);
                assertEquals(2,moves.size());
                assertEquals(1,((Delta)moves.getFirst()).id());
                assertEquals(2,((Delta)moves.getLast()).id());
            }
        }
        var next=player(17);
        byChunkX.put(1,List.of(next,a));
        tick();
        assertEquals(1,wire.read(b).size());
        assertEquals(2,wire.read(next).size());
        one.move(new Location(world,3,10,0));
        two.move(new Location(world,19,10,0));
        tick();
        assertEquals(1,((Delta)wire.read(b).getFirst()).id());
        assertEquals(2,((Delta)wire.read(next).getFirst()).id());
    }

    @Test void unorderedLargeAudienceRechecksConnectionIdentityAfterDispatch() {
        var viewers=new ArrayList<Player>();
        for(int i=1;i<=9;i++) viewers.add(player(i));
        viewers.add(player(17));
        byChunkX.put(0,viewers);
        var reversed=new ArrayList<>(viewers.reversed());
        byChunkX.put(1,reversed);
        var first=group(1);
        var second=group(1);
        second.move(new Location(world,16,10,0));
        tick();
        for(var viewer:viewers) {
            assertEquals(1,wire.delivered.get(viewer).size());
            assertEquals(4,wire.read(viewer).size());
        }
        var replacement=player(17);
        reversed.set(0,replacement);
        tick();
        wire.delivered.clear();
        first.move(new Location(world,1,10,0));
        second.move(new Location(world,17,10,0));
        tick();
        assertEquals(List.of(new Delta(1,4096,0,0,(byte)0,(byte)0,true,false)),wire.read(viewers.getLast()));
        assertEquals(List.of(new Delta(2,4096,0,0,(byte)0,(byte)0,true,false)),wire.read(replacement));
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

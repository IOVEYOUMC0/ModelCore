package lab.modelcore;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import static java.lang.invoke.MethodHandles.collectArguments;
import static java.lang.invoke.MethodHandles.filterReturnValue;
import static java.lang.invoke.MethodHandles.insertArguments;
import static java.lang.invoke.MethodType.methodType;

/** Paper's Mojang-mapped transport. Only the server's ID allocator sees these displays. */
class VanillaPackets implements DisplayPackets {
    private static final String GAME = "net.minecraft.network.protocol.game.";
    private static final String ENTITY = "net.minecraft.world.entity.";
    private static final String DATA = "net.minecraft.network.syncher.";
    private static final String CRAFT = "org.bukkit.craftbukkit.";
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.publicLookup();

    private final MethodHandle allocate, send, spawn, metadata, itemCopy, remove, bundle;
    private final MethodHandle position, rotation, positionRotation, absolute;
    private final LinearDeltas deltas;
    private final MethodHandle[] values = new MethodHandle[Integer.bitCount(INITIAL | START)];
    private final Object start, context;
    private final PoseFields poses = new PoseFields();
    private Passengers passengers;

    // The public constructor takes a real entity. Decode the two protocol fields
    // with the server's codec once per model, never allocate a carrier entity.
    private static final class Passengers {
        private final MethodHandle allocate, wrap, vehicle, riders, decode, release;

        Passengers() throws ReflectiveOperationException {
            var raw = Class.forName("io.netty.buffer.ByteBuf");
            var buf = Class.forName("net.minecraft.network.FriendlyByteBuf");
            allocate = LOOKUP.findStatic(Class.forName("io.netty.buffer.Unpooled"), "buffer", methodType(raw, int.class));
            wrap = LOOKUP.findConstructor(buf, methodType(void.class, raw));
            vehicle = LOOKUP.findVirtual(buf, "writeVarInt", methodType(buf, int.class));
            riders = LOOKUP.findVirtual(buf, "writeVarIntArray", methodType(buf, int[].class));
            release = LOOKUP.findVirtual(raw, "release", methodType(boolean.class));
            var packet = Class.forName(GAME + "ClientboundSetPassengersPacket");
            var decoder = Class.forName("net.minecraft.network.codec.StreamDecoder");
            decode = LOOKUP.findVirtual(decoder, "decode", methodType(Object.class, Object.class))
                .bindTo(packet.getField("STREAM_CODEC").get(null));
        }

        Object create(int[] ids) throws Throwable {
            Object raw = allocate.invoke(5 * (ids.length + 1));
            try {
                Object buf = wrap.invoke(raw);
                vehicle.invoke(buf, ids[0]);
                riders.invoke(buf, java.util.Arrays.copyOfRange(ids, 1, ids.length));
                return decode.invokeExact(buf);
            } finally { release.invoke(raw); }
        }
    }

    void enableSharedMovement() throws ReflectiveOperationException {
        var codec = new Passengers();
        // Probe the optional codec before any model relies on it.
        try { codec.create(new int[]{1, 2}); }
        catch (Throwable error) { throw failure(error); }
        passengers = codec;
    }

    @Override public Object passengers(int[] ids) {
        if (passengers == null) return null;
        try { return passengers.create(ids); }
        catch (Throwable error) { throw failure(error); }
    }

    /** Shared Native targets are immutable. A collision only costs one extra encode.
     * No entity IDs, item stacks, players, mutable lists or connection state are cached. */
    static final class PoseFields {
        private static final int CAPACITY = 256;
        private final Object[] keys = new Object[CAPACITY];
        private final int[] masks = new int[CAPACITY], durations = new int[CAPACITY];
        private final List<?>[] values = new List<?>[CAPACITY];
        private boolean used;

        int slot(State state, int mask) {
            if ((mask & TRANSFORM) == 0 || (mask & ~(TRANSFORM | START | DURATION)) != 0) return -1;
            return System.identityHashCode(state.transform()) & (CAPACITY - 1);
        }
        List<?> get(int slot, State state, int mask) {
            if (slot < 0 || keys[slot] != state.transform() || masks[slot] != mask
                    || durations[slot] != state.duration()) return null;
            return values[slot];
        }
        List<?> put(int slot, State state, int mask, List<?> fields) {
            if (slot < 0) return fields;
            used = true;
            keys[slot] = state.transform();
            masks[slot] = mask;
            durations[slot] = state.duration();
            return values[slot] = List.copyOf(fields);
        }
        void clear() {
            if (!used) return;
            java.util.Arrays.fill(keys, null);
            java.util.Arrays.fill(values, null);
            used = false;
        }
    }

    // Since 26.3 each movement packet wraps three shorts in a VecDelta.Linear
    // record. All the parts of one moving model use the same delta. Only share
    // the immutable record, never the packet containing the individual ID/angles.
    static final class LinearDeltas {
        private final MethodHandle create;
        private short x, y, z;
        private Object last;

        LinearDeltas(MethodHandle create) { this.create = create; }

        Object get(short dx, short dy, short dz) throws Throwable {
            if (last == null || x != dx || y != dy || z != dz) {
                last = create.invokeExact(dx, dy, dz);
                x = dx;
                y = dy;
                z = dz;
            }
            return last;
        }
        void clear() { last = null; }
    }

    @Override public void endFrame() {
        poses.clear();
        if (deltas != null) deltas.clear();
    }

    VanillaPackets() throws ReflectiveOperationException {
        var level = Class.forName("net.minecraft.server.level.ServerLevel");
        var world = getter(Class.forName(CRAFT + "CraftWorld"), "getHandle", level);
        MethodHandle ids;
        try {
            ids = filterReturnValue(world, getter(level, "getNextEntityId", int.class))
                .asType(methodType(int.class, World.class));
        } catch (NoSuchMethodException legacy) {
            var counter = LOOKUP.findStatic(Class.forName(ENTITY + "Entity"), "nextEntityId", methodType(int.class));
            ids = MethodHandles.dropArguments(counter, 0, World.class);
        }
        allocate = ids;

        var player = Class.forName("net.minecraft.server.level.ServerPlayer");
        var connection = Class.forName("net.minecraft.server.network.ServerGamePacketListenerImpl");
        var handle = getter(Class.forName(CRAFT + "entity.CraftPlayer"), "getHandle", player);
        var listener = filterReturnValue(handle, LOOKUP.findGetter(player, "connection", connection));
        var submit = LOOKUP.findVirtual(connection, "send", methodType(void.class, Class.forName("net.minecraft.network.protocol.Packet")));
        send = collectArguments(submit, 0, listener).asType(methodType(void.class, Player.class, Object.class));

        var type = Class.forName(ENTITY + "EntityType");
        Class<?> types;
        try { types = Class.forName(ENTITY + "EntityTypes"); }
        catch (ClassNotFoundException legacy) { types = type; }
        Object displayType = types.getField("ITEM_DISPLAY").get(null);
        var vector = Class.forName("net.minecraft.world.phys.Vec3");
        Object zero = vector.getField("ZERO").get(null);
        spawn = insertArguments(packet("AddEntity", int.class, UUID.class, double.class, double.class, double.class,
            float.class, float.class, type, int.class, vector, double.class), 7, displayType, 0, zero);
        remove = packet("RemoveEntities", int[].class);
        bundle = packet("Bundle", Iterable.class);
        metadata = packet("SetEntityData", int.class, List.class);
        itemCopy = LOOKUP.findStatic(Class.forName(CRAFT + "inventory.CraftItemStack"), "asNMSCopy",
            methodType(Class.forName("net.minecraft.world.item.ItemStack"), ItemStack.class))
            .asType(methodType(Object.class, ItemStack.class));

        var display = Class.forName(ENTITY + "Display");
        var item = Class.forName(ENTITY + "Display$ItemDisplay");
        bind(display, START, "TRANSFORMATION_INTERPOLATION_START_DELTA_TICKS");
        bind(display, DURATION, "TRANSFORMATION_INTERPOLATION_DURATION");
        bind(display, TELEPORT, "POS_ROT_INTERPOLATION_DURATION");
        bind(display, TRANSLATION, "TRANSLATION");
        bind(display, SCALE, "SCALE");
        bind(display, LEFT, "LEFT_ROTATION");
        bind(display, RIGHT, "RIGHT_ROTATION");
        bind(display, BRIGHTNESS, "BRIGHTNESS_OVERRIDE");
        bind(display, RANGE, "VIEW_RANGE");
        bind(display, WIDTH, "WIDTH");
        bind(display, HEIGHT, "HEIGHT");
        bind(item, ITEM, "ITEM_STACK");
        bind(item, CONTEXT, "ITEM_DISPLAY");
        var contexts = Class.forName("net.minecraft.world.item.ItemDisplayContext");
        String name = lab.modelcore.pack.PackTarget.parse(org.bukkit.Bukkit.getMinecraftVersion()).fixed() ? "FIXED" : "NONE";
        context = value(CONTEXT, contexts.getMethod("getId").invoke(contexts.getField(name).get(null)));
        start = value(START, 0);

        // From 26.3 the same three signed short deltas are wrapped in VecDelta.Linear.
        rotation = packet("MoveEntityPacket$Rot", int.class, byte.class, byte.class, boolean.class);
        Class<?> delta;
        try { delta = Class.forName(GAME + "VecDelta"); }
        catch (ClassNotFoundException legacy) { delta = null; }
        if (delta == null) {
            deltas = null;
            position = packet("MoveEntityPacket$Pos", int.class, short.class, short.class, short.class, boolean.class);
            positionRotation = packet("MoveEntityPacket$PosRot", int.class, short.class, short.class, short.class,
                byte.class, byte.class, boolean.class);
        } else {
            deltas = new LinearDeltas(constructor(GAME + "VecDelta$Linear", short.class, short.class, short.class));
            position = packet("MoveEntityPacket$Pos", int.class, delta, boolean.class)
                .asType(methodType(Object.class, int.class, Object.class, boolean.class));
            positionRotation = packet("MoveEntityPacket$PosRot", int.class, delta, byte.class, byte.class, boolean.class)
                .asType(methodType(Object.class, int.class, Object.class, byte.class, byte.class, boolean.class));
        }
        absolute = absolute(vector, zero, delta != null);
    }

    /** PositionSync resets the client's relative movement base and honors display interpolation. */
    private static MethodHandle absolute(Class<?> vector, Object zero, boolean paths) throws ReflectiveOperationException {
        MethodHandle sync;
        if (paths) {
            var path = Class.forName(ENTITY + "PositionPath");
            var of = LOOKUP.findStatic(path, "of", methodType(path, vector));
            try {
                sync = packet("EntityPositionSync", int.class, path, float.class, float.class, boolean.class);
            } catch (NoSuchMethodException withHeadRotation) {
                // 26.4 adds yHeadRot after yRot, xRot. Use the same yaw as the spawn packet.
                var full = packet("EntityPositionSync", int.class, path, float.class, float.class, float.class, boolean.class);
                sync = MethodHandles.permuteArguments(full, methodType(Object.class,
                    int.class, path, float.class, float.class, boolean.class), 0, 1, 2, 3, 2, 4);
            }
            sync = collectArguments(sync, 1, of);
        } else {
            var motion = Class.forName(ENTITY + "PositionMoveRotation");
            var atRest = insertArguments(LOOKUP.findConstructor(motion,
                methodType(void.class, vector, vector, float.class, float.class)), 1, zero);
            sync = collectArguments(packet("EntityPositionSync", int.class, motion, boolean.class), 1, atRest);
        }
        var point = LOOKUP.findConstructor(vector, methodType(void.class, double.class, double.class, double.class));
        return collectArguments(sync, 1, point);
    }

    private static MethodHandle getter(Class<?> owner, String name, Class<?> result) throws ReflectiveOperationException {
        return LOOKUP.findVirtual(owner, name, methodType(result));
    }

    private static MethodHandle constructor(String name, Class<?>... types) throws ReflectiveOperationException {
        return LOOKUP.findConstructor(Class.forName(name), methodType(void.class, types)).asFixedArity()
            .asType(methodType(Object.class, types));
    }

    private static MethodHandle packet(String name, Class<?>... types) throws ReflectiveOperationException {
        return constructor(GAME + "Clientbound" + name + (name.contains("$") ? "" : "Packet"), types);
    }

    /** Use the running server's accessor IDs and serializers. The item was already copied by CraftItemStack. */
    private void bind(Class<?> owner, int bit, String name) throws ReflectiveOperationException {
        var field = owner.getDeclaredField("DATA_" + name + "_ID");
        field.setAccessible(true);
        Object accessor = field.get(null);
        var create = constructor(DATA + "SynchedEntityData$DataValue", int.class,
            Class.forName(DATA + "EntityDataSerializer"), Object.class);
        values[Integer.numberOfTrailingZeros(bit)] = insertArguments(create, 0,
            accessor.getClass().getMethod("id").invoke(accessor),
            accessor.getClass().getMethod("serializer").invoke(accessor));
    }

    private Object value(int bit, Object data) {
        try { return values[Integer.numberOfTrailingZeros(bit)].invokeExact(data); }
        catch (Throwable error) { throw failure(error); }
    }

    @Override public int nextId(World world) {
        try { return (int) allocate.invokeExact(world); }
        catch (Throwable error) { throw failure(error); }
    }

    @Override public Object spawn(int id, UUID uuid, Location at) {
        try {
            return spawn.invokeExact(id, uuid, at.getX(), at.getY(), at.getZ(), at.getPitch(), at.getYaw(), (double) at.getYaw());
        } catch (Throwable error) { throw failure(error); }
    }

    @Override public Object metadata(int id, State state, int mask) {
        if (mask == 0 || (mask & ~(INITIAL | START)) != 0) throw new IllegalArgumentException("Display metadata mask " + mask);
        // The owner never mutates a published transform. Netty may still be reading these vectors next tick.
        int slot = poses.slot(state, mask);
        List<?> cached = poses.get(slot, state, mask);
        if (cached != null) return packetData(id, cached);
        var transform = state.transform();
        var data = new ArrayList<Object>(Integer.bitCount(mask));
        if ((mask & START) != 0) data.add(start);
        if ((mask & DURATION) != 0) data.add(value(DURATION, state.duration()));
        if ((mask & TELEPORT) != 0) data.add(value(TELEPORT, state.teleport()));
        if ((mask & TRANSLATION) != 0) data.add(value(TRANSLATION, transform.getTranslation()));
        if ((mask & SCALE) != 0) data.add(value(SCALE, transform.getScale()));
        if ((mask & LEFT) != 0) data.add(value(LEFT, transform.getLeftRotation()));
        if ((mask & RIGHT) != 0) data.add(value(RIGHT, transform.getRightRotation()));
        if ((mask & BRIGHTNESS) != 0) {
            var light = state.brightness();
            data.add(value(BRIGHTNESS, light == null ? -1 : (light.getBlockLight() << 4) | (light.getSkyLight() << 20)));
        }
        if ((mask & RANGE) != 0) data.add(value(RANGE, state.range()));
        if ((mask & WIDTH) != 0) data.add(value(WIDTH, state.width()));
        if ((mask & HEIGHT) != 0) data.add(value(HEIGHT, state.height()));
        try {
            if ((mask & ITEM) != 0) data.add(value(ITEM, itemCopy.invokeExact(state.item())));
            if ((mask & CONTEXT) != 0) data.add(context);
        } catch (Throwable error) { throw failure(error); }
        return packetData(id, poses.put(slot, state, mask, data));
    }

    private Object packetData(int id, List<?> fields) {
        try { return metadata.invokeExact(id, fields); }
        catch (Throwable error) { throw failure(error); }
    }

    @Override public Object teleport(int id, Location at) {
        try { return absolute.invokeExact(id, at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch(), false); }
        catch (Throwable error) { throw failure(error); }
    }

    @Override public Object relative(int id, short dx, short dy, short dz, byte yaw, byte pitch, boolean pos, boolean rot) {
        if (!pos && !rot) throw new IllegalArgumentException("Empty display move");
        try {
            if (!pos) return rotation.invokeExact(id, yaw, pitch, false);
            if (deltas != null) {
                Object delta = deltas.get(dx, dy, dz);
                if (!rot) return position.invokeExact(id, delta, false);
                return positionRotation.invokeExact(id, delta, yaw, pitch, false);
            }
            if (!rot) return position.invokeExact(id, dx, dy, dz, false);
            return positionRotation.invokeExact(id, dx, dy, dz, yaw, pitch, false);
        } catch (Throwable error) { throw failure(error); }
    }

    @Override public Object remove(int[] ids) {
        try { return remove.invokeExact(ids.clone()); }
        catch (Throwable error) { throw failure(error); }
    }

    @Override public Object bundle(List<Object> packets) {
        if (packets.size() == 1) return packets.getFirst();
        if (packets.isEmpty() || packets.size() > 4096) throw new IllegalArgumentException("Display bundle size " + packets.size());
        try { return bundle.invokeExact((Iterable<?>) snapshot(packets)); }
        catch (Throwable error) { throw failure(error); }
    }

    // Large batches come from the reusable ArrayList in PacketDisplays. On
    // Java 21/25 List.copyOf first calls toArray and then copies the array again.
    static List<Object> snapshot(List<Object> packets) {
        if (packets.size() < 16) return List.copyOf(packets);
        var copy = new ArrayList<>(packets);
        if (copy.contains(null)) throw new NullPointerException("Null display packet");
        return Collections.unmodifiableList(copy);
    }

    @Override public void send(Player viewer, Object packet) {
        try { send.invokeExact(viewer, packet); }
        catch (Throwable error) { throw failure(error); }
    }

    private static RuntimeException failure(Throwable error) {
        if (error instanceof Error fatal) throw fatal;
        if (error instanceof RuntimeException problem) return problem;
        return new IllegalStateException("Paper display packet failure", error);
    }
}

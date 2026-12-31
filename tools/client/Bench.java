import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.TimerQuery;
import com.mojang.serialization.JsonOps;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.components.debug.DebugScreenEntryList;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastManager;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.dialog.DialogScreen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.ServerLevelData;

/** Starts the unmodified client in this JVM and drives it with a JSON script. */
public final class Bench {
    private static final boolean LOOPBACK = Boolean.getBoolean("modelcore.loopback");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final int IDLE_FPS = Math.clamp(Integer.getInteger("modelcore.idleFps",60),10,260);
    private static Minecraft mc;
    private static Path out;
    private static final JsonObject results = new JsonObject();
    private static final JsonArray steps = new JsonArray();
    private static final Hook hook = new Hook();

    /**
     * Keep every window of this process outside the screen, inactive and off the taskbar, from the moment it
     * exists. A hidden Windows desktop would be cleaner, but OpenGL contexts cannot be created there.
     */
    private static final class Aside {
        private static final java.lang.foreign.ValueLayout.OfInt INT = java.lang.foreign.ValueLayout.JAVA_INT;
        private static final java.lang.foreign.ValueLayout.OfLong LONG = java.lang.foreign.ValueLayout.JAVA_LONG;
        private final java.lang.foreign.MemorySegment owner = java.lang.foreign.Arena.global().allocate(INT);
        private final java.lang.foreign.MemorySegment rect = java.lang.foreign.Arena.global().allocate(INT, 4);
        private final java.lang.invoke.MethodHandle next = bind("FindWindowExW", LONG, LONG, LONG, LONG, LONG);
        private final java.lang.invoke.MethodHandle process = bind("GetWindowThreadProcessId", INT, LONG, java.lang.foreign.ValueLayout.ADDRESS);
        private final java.lang.invoke.MethodHandle visible = bind("IsWindowVisible", INT, LONG);
        private final java.lang.invoke.MethodHandle bounds = bind("GetWindowRect", INT, LONG, java.lang.foreign.ValueLayout.ADDRESS);
        private final java.lang.invoke.MethodHandle style = bind("GetWindowLongPtrW", LONG, LONG, INT);
        private final java.lang.invoke.MethodHandle restyle = bind("SetWindowLongPtrW", LONG, LONG, INT, LONG);
        private final java.lang.invoke.MethodHandle move = bind("SetWindowPos", INT, LONG, LONG, INT, INT, INT, INT, INT);
        private final int self = (int) ProcessHandle.current().pid();
        private final java.lang.invoke.MethodHandle forward = bind("CallWindowProcW", LONG, LONG, LONG, INT, LONG, LONG);
        private final java.lang.invoke.MethodHandle property = bind("GetPropW", LONG, LONG, java.lang.foreign.ValueLayout.ADDRESS);
        private final java.lang.foreign.MemorySegment ready = java.lang.foreign.Arena.global().allocateFrom("SDL_WindowData", StandardCharsets.UTF_16LE);
        private final Set<Long> kept = new java.util.HashSet<>();
        private long known, original;

        private static java.lang.invoke.MethodHandle bind(String name, java.lang.foreign.MemoryLayout result, java.lang.foreign.MemoryLayout... arguments) {
            var user = java.lang.foreign.SymbolLookup.libraryLookup("user32", java.lang.foreign.Arena.global());
            return java.lang.foreign.Linker.nativeLinker().downcallHandle(user.find(name).orElseThrow(), java.lang.foreign.FunctionDescriptor.of(result, arguments));
        }

        /** Hooks of the calling thread, installed before it creates the window: born outside, kept outside, never activated. */
        void hook() throws Throwable {
            var linker = java.lang.foreign.Linker.nativeLinker();
            var shape = java.lang.foreign.FunctionDescriptor.of(LONG, INT, LONG, LONG);
            var type = java.lang.invoke.MethodType.methodType(long.class, int.class, long.class, long.class);
            var lookup = java.lang.invoke.MethodHandles.lookup();
            var kernel = java.lang.foreign.SymbolLookup.libraryLookup("kernel32", java.lang.foreign.Arena.global());
            int thread = (int) linker.downcallHandle(kernel.find("GetCurrentThreadId").orElseThrow(), java.lang.foreign.FunctionDescriptor.of(INT)).invokeExact();
            var set = bind("SetWindowsHookExW", LONG, INT, java.lang.foreign.ValueLayout.ADDRESS, LONG, INT);
            for (var entry : java.util.Map.of(5, "born", 4, "sent").entrySet()) {
                var stub = linker.upcallStub(lookup.findVirtual(Aside.class, entry.getValue(), type).bindTo(this), shape, java.lang.foreign.Arena.global());
                if ((long) set.invokeExact((int) entry.getKey(), stub, 0L, thread) == 0) throw new IllegalStateException("hook refused");
            }
        }

        private static java.lang.foreign.MemorySegment at(long address, long size) { return java.lang.foreign.MemorySegment.ofAddress(address).reinterpret(size); }

        // WH_CBT. Returning 1 refuses the activation.
        private long born(int code, long window, long data) {
            if (code == 5) return 1;
            if (code == 3) {
                var create = at(at(data, 8).get(LONG, 0), 80);
                if (create.get(LONG, 24) == 0) {   // top level: y, x
                    create.set(INT, 40, -30000);
                    create.set(INT, 44, -30000);
                }
            }
            return 0;
        }

        // WH_CALLWNDPROC. SDL has set up its own window procedure once the window carries this property.
        private long sent(int code, long own, long data) {
            try {
                var message = at(data, 32);
                long target = message.get(LONG, 24);
                if (code >= 0 && !kept.contains(target) && (long) property.invokeExact(target, ready) != 0) {
                    var type = java.lang.invoke.MethodType.methodType(long.class, long.class, int.class, long.class, long.class);
                    var stub = java.lang.foreign.Linker.nativeLinker().upcallStub(
                        java.lang.invoke.MethodHandles.lookup().findVirtual(Aside.class, "handle", type).bindTo(this),
                        java.lang.foreign.FunctionDescriptor.of(LONG, LONG, INT, LONG, LONG), java.lang.foreign.Arena.global());
                    kept.add(target);
                    original = (long) style.invokeExact(target, -4);
                    long before = (long) restyle.invokeExact(target, -4, stub.address());
                }
                return 0;
            } catch (Throwable error) {
                return fail(error);
            }
        }

        // The window procedure. WM_WINDOWPOSCHANGING points to the position which is about to apply.
        private long handle(long target, int message, long own, long data) {
            try {
                if (message == 0x46) {
                    var place = at(data, 40);
                    place.set(INT, 16, -30000);
                    place.set(INT, 20, -30000);
                    place.set(INT, 32, place.get(INT, 32) | 0x10);
                }
                return (long) forward.invokeExact(original, target, message, own, data);
            } catch (Throwable error) {
                return fail(error);
            }
        }

        private static long fail(Throwable error) {
            System.out.println("[bench] cannot keep the window aside, stopping: " + error);
            Runtime.getRuntime().halt(97);
            return 0;
        }

        void keep() throws Throwable {
            if (known != 0) { place(known); return; }
            for (long window = 0; (window = (long) next.invokeExact(0L, window, 0L, 0L)) != 0; ) {
                int thread = (int) process.invokeExact(window, owner);
                if (owner.get(INT, 0) != self || (int) visible.invokeExact(window) == 0) continue;
                place(window);
                known = window;
            }
        }

        private void place(long window) throws Throwable {
            if ((int) bounds.invokeExact(window, rect) == 0) { known = 0; return; }
            if (rect.getAtIndex(INT, 0) <= -20000) return;
            long quiet = 0x08000000L | 0x80L, now = (long) style.invokeExact(window, -20);   // NOACTIVATE, TOOLWINDOW
            if ((now & quiet) != quiet) { long before = (long) restyle.invokeExact(window, -20, now & ~0x40000L | quiet); }
            int done = (int) move.invokeExact(window, 1L, -30000, -30000, 0, 0, 0x4000 | 0x10 | 0x1);   // bottom, async, no activation, same size
        }
    }

    /** The client locks and moves the cursor only while it believes its window has the focus. */
    private static void unfocus() throws Exception {
        Minecraft client = Minecraft.getInstance();
        Window window = client == null ? null : client.getWindow();
        if (window == null) return;
        if (focused == null) {
            focused = Window.class.getDeclaredField("focused");
            focused.setAccessible(true);
        }
        focused.setBoolean(window, false);
        if (!grabbed && client.mouseHandler != null && client.mouseHandler.isMouseGrabbed()) {
            grabbed = true;
            System.out.println("[bench] WARNING the client grabbed the mouse");
        }
    }

    private static java.lang.reflect.Field focused;
    private static boolean grabbed;

    public static void main(String[] args) throws Exception {
        // args: script.json, output dir, driver pid, vanilla client arguments
        JsonObject script = JsonParser.parseString(Files.readString(Path.of(args[0]))).getAsJsonObject();
        out = Path.of(args[1]);
        long driver = Long.parseLong(args[2]);
        daemon("bench-driver", () -> {
            while (ProcessHandle.of(driver).map(ProcessHandle::isAlive).orElse(false)) Thread.sleep(500);
            Runtime.getRuntime().halt(98);
        });
        daemon("bench", () -> {
            try { drive(script); }
            catch (Throwable failure) {
                failure.printStackTrace();
                if (mc != null) mc.execute(mc::stop);
                else Runtime.getRuntime().halt(96);
            }
        });
        if (System.getProperty("os.name").startsWith("Windows") && !Boolean.getBoolean("modelcore.visible")) {
            Aside aside = new Aside();
            Thread keeper = new Thread(() -> {
                try {
                    while (true) { aside.keep(); unfocus(); Thread.sleep(1); }
                } catch (Throwable error) {
                    System.out.println("[bench] cannot keep the window aside, stopping: " + error);
                    Runtime.getRuntime().halt(97);
                }
            }, "bench-aside");
            keeper.setDaemon(true);
            keeper.start();
            try {
                aside.hook();
            } catch (Throwable error) {
                throw new IllegalStateException("cannot keep the window aside", error);
            }
        } else daemon("bench-focus", () -> { while (true) { unfocus(); Thread.sleep(2); } });
        net.minecraft.client.main.Main.main(Arrays.copyOfRange(args, 3, args.length));
    }

    interface Job { void run() throws Exception; }

    private static void daemon(String name, Job job) {
        Thread thread = new Thread(() -> {
            try { job.run(); } catch (Throwable error) { error.printStackTrace(); }
        }, name);
        thread.setDaemon(true);
        thread.start();
    }

    // ---- client access ----

    private static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private static <T> T await(CompletableFuture<T> future, long seconds) throws Exception {
        try { return future.get(seconds, TimeUnit.SECONDS); }
        catch (java.util.concurrent.ExecutionException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw error;
        }
    }

    private static <T> CompletableFuture<T> on(java.util.concurrent.Executor executor, Callable<T> job) {
        CompletableFuture<T> future = new CompletableFuture<>();
        executor.execute(() -> {
            try { future.complete(job.call()); } catch (Throwable error) { future.completeExceptionally(error); }
        });
        return future;
    }

    private static <T> T client(Callable<T> job) throws Exception { return await(on(mc, job), 60); }
    private static <T> T server(Callable<T> job) throws Exception { return await(on(mc.getSingleplayerServer(), job), 60); }
    private static ServerPlayer player() { return mc.getSingleplayerServer().getPlayerList().getPlayers().getFirst(); }

    private static void until(String what, double seconds, BooleanSupplier done) throws Exception {
        long end = System.nanoTime() + (long) (seconds * 1e9);
        while (!done.getAsBoolean()) {
            if (System.nanoTime() > end) throw new IllegalStateException("等待超时：" + what);
            Thread.sleep(2);
        }
    }

    private static void frames(int count) throws Exception {
        long target = hook.frame + count;
        until(count + " 帧", 10 + count / 5.0, () -> hook.frame >= target);
    }

    private static void ticks(int count) throws Exception {
        if (LOOPBACK) {
            long target = mc.level.getGameTime() + count;
            until("回环世界时钟", 10 + count / 10.0, () -> mc.level != null && mc.level.getGameTime() >= target);
            frames(2);
            return;
        }
        IntegratedServer server = mc.getSingleplayerServer();
        int target = server.getTickCount() + count;
        until(count + " 刻（暂停界面会停住服务端）", 10 + count / 10.0, () -> server.getTickCount() >= target);
        frames(2);
    }

    /** A never-drawn toast is the only public per-frame callback. It fills all five slots, so no real toast shows. */
    private static final class Hook implements Toast {
        volatile long frame;
        double mouseX, mouseY;
        private Field xpos, ypos;
        private TimerQuery timer;
        private List<Object> enabled;
        private int rotation = -1;
        private long last;
        private int skip, count;
        private long[] cpu, render, gpu;
        private int gpuCount;
        private long untilTick,firstTick,lastTick;
        private volatile CompletableFuture<Void> done;

        @SuppressWarnings("unchecked")
        void install() throws Exception {
            xpos = MouseHandler.class.getDeclaredField("xpos");
            ypos = MouseHandler.class.getDeclaredField("ypos");
            xpos.setAccessible(true);
            ypos.setAccessible(true);
            timer = (TimerQuery) field(mc, "timerQuery");
            enabled = (List<Object>) field(mc.debugEntries, "currentlyEnabled");
            mc.gui.toastManager().addToast(this);
        }

        CompletableFuture<Void> measure(int warmup, int frames, int ticks) {
            skip = warmup;
            untilTick = -ticks;
            firstTick = -1;
            count = gpuCount = 0;
            cpu = new long[frames];
            render = new long[frames];
            gpu = new long[frames];
            done = new CompletableFuture<>();
            mc.schedule(this::arm);
            return done;
        }

        // The client only runs its own GPU timer while this debug entry is on. It is on at the start
        // of the frame and off again before the HUD is extracted, so its text is never drawn.
        private void arm() { if (done != null) enabled.add(DebugScreenEntries.GPU_UTILIZATION); }

        @Override public void update(ToastManager manager, long visible) {
            long now = System.nanoTime();
            ++frame;
            try {
                Window window = mc.getWindow();
                unfocus();
                xpos.setDouble(mc.mouseHandler, mouseX * window.getScreenWidth() / window.getGuiScaledWidth());
                ypos.setDouble(mc.mouseHandler, mouseY * window.getScreenHeight() / window.getGuiScaledHeight());
                if (done != null) sample(now);
            } catch (Exception error) {
                throw new IllegalStateException(error);
            }
            last = now;
        }

        private void sample(long now) throws Exception {
            enabled.remove(DebugScreenEntries.GPU_UTILIZATION);
            int current = (Integer) field(timer, "currentRotationIndex");
            boolean fresh = rotation >= 0 && current != rotation;
            long value = fresh ? ((long[]) field(timer, "results"))[rotation] : 0;
            rotation = current;
            if (skip > 0) {
                --skip;
            } else {
                if (firstTick < 0) {
                    firstTick=mc.level.getGameTime();
                    if(untilTick<0) untilTick=firstTick-untilTick;
                }
                if (fresh && gpuCount < gpu.length) gpu[gpuCount++] = value;
                cpu[count] = now - last;
                render[count++] = mc.getFrameTimeNs();
                lastTick=mc.level.getGameTime();
                if (count == cpu.length || untilTick>0 && lastTick>=untilTick) {
                    rotation = -1;
                    CompletableFuture<Void> finished = done;
                    done = null;
                    finished.complete(null);
                    return;
                }
            }
            mc.schedule(this::arm);
        }

        void cancel() { done = null; }
        @Override public Visibility getWantedVisibility() { return Visibility.SHOW; }
        @Override public void extractRenderState(GuiGraphicsExtractor graphics, Font font, long visible) { }
        @Override public int occcupiedSlotCount() { return 5; }
    }

    // ---- script ----

    /** Optional QA only. Count decoded local menu traffic, never retain packet payloads. */
    private static final class MenuTraffic extends io.netty.channel.ChannelDuplexHandler {
        private final java.util.Map<String,Integer> counts=new java.util.concurrent.ConcurrentHashMap<>();
        private static final String NAME="modelcore_menu_metrics";
        @Override public void channelRead(io.netty.channel.ChannelHandlerContext ctx,Object msg) throws Exception {
            count(msg);
            super.channelRead(ctx,msg);
        }
        @Override public void write(io.netty.channel.ChannelHandlerContext ctx,Object msg,
                                    io.netty.channel.ChannelPromise promise) throws Exception {
            count(msg);
            super.write(ctx,msg,promise);
        }
        private void count(Object msg) {
            String name=msg.getClass().getSimpleName();
            if(name.contains("Screen") || name.contains("Container") || name.contains("ResourcePack"))
                counts.merge(name,1,Integer::sum);
        }
        private static JsonObject observe(boolean reset) throws Exception {
            if(!LOOPBACK) throw new IllegalArgumentException("Menu metrics require the managed loopback server");
            var channel=(io.netty.channel.Channel)field(mc.getConnection().getConnection(),"channel");
            var pipeline=channel.pipeline();
            var metrics=(MenuTraffic)pipeline.get(NAME);
            if(metrics==null) {
                metrics=new MenuTraffic();
                pipeline.addBefore("packet_handler",NAME,metrics);
            }
            if(reset) metrics.counts.clear();
            var row=new JsonObject();
            row.add("packets",GSON.toJsonTree(metrics.counts));
            identity(row);
            return row;
        }
    }
    /** Managed, local connection only. Byte counters never copy or retain packet contents. */
    private static final class Traffic {
        private static final String NAME="modelcore_wire_metrics";
        private final long start=System.nanoTime();
        private final java.util.Map<String,Long> types=new java.util.TreeMap<>();
        private long rx,tx,decoded,frames,groups,logical,bucket,peak,window;
        private synchronized void bytes(Object msg,int index) {
            if(!(msg instanceof io.netty.buffer.ByteBuf buffer))return;
            int n=buffer.readableBytes();
            if(index==1) { decoded+=n; frames++; return; }
            if(index==2) { tx+=n; return; }
            rx+=n;
            long next=(System.nanoTime()-start)/50_000_000L;
            if(window!=next){ bucket=0; window=next; }
            bucket+=n;
            peak=Math.max(peak,bucket);
        }
        private synchronized void packet(Object msg) {
            groups++;
            if(msg instanceof net.minecraft.network.protocol.BundlePacket<?> b)
                for(var child:b.subPackets()) one(child);
            else one(msg);
        }
        private void one(Object packet) {
            logical++;
            String type=packet.getClass().getSimpleName();
            if(type.contains("Entity") || type.contains("Entities") || type.contains("Display") ||
                    type.contains("Container") || type.contains("Screen") || type.contains("Bundle"))
                types.merge(type,1L,Long::sum);
        }
        private synchronized JsonObject result() {
            var json=new JsonObject();
            json.addProperty("elapsed_ns",System.nanoTime()-start);
            json.addProperty("received",rx);
            json.addProperty("sent",tx);
            json.addProperty("peak_received_50ms",peak);
            json.addProperty("decoded_bytes",decoded);
            json.addProperty("decoded_frames",frames);
            json.addProperty("after_bundling",groups);
            json.addProperty("logical",logical);
            json.add("packets",GSON.toJsonTree(types));
            return json;
        }
        private static final class Counter extends io.netty.channel.ChannelDuplexHandler {
            volatile Traffic totals;
            private final int index;
            Counter(int index,Traffic current) { this.index=index; this.totals=current; }
            @Override public void channelRead(io.netty.channel.ChannelHandlerContext ctx,Object msg) throws Exception {
                if(index==2) totals.packet(msg); else totals.bytes(msg,index);
                super.channelRead(ctx,msg);
            }
            @Override public void write(io.netty.channel.ChannelHandlerContext ctx,Object msg,
                                        io.netty.channel.ChannelPromise promise) throws Exception {
                if(index==0) totals.bytes(msg,2);
                super.write(ctx,msg,promise);
            }
        }
        static JsonObject observe(boolean reset) throws Exception {
            if(!LOOPBACK) throw new IllegalArgumentException("Network metrics require a managed local server");
            var channel=(io.netty.channel.Channel)field(mc.getConnection().getConnection(),"channel");
            return channel.eventLoop().submit(()->{
                var pipeline=channel.pipeline();
                var first=(Counter)pipeline.get(NAME);
                if(first==null) {
                    if(pipeline.get("decoder")==null || pipeline.get("packet_handler")==null)
                        throw new IllegalStateException("Unsupported local packet pipeline "+pipeline.names());
                    var totals=new Traffic();
                    first=new Counter(0,totals);
                    pipeline.addFirst(NAME,first);
                    pipeline.addBefore("decoder",NAME+"_decoded",new Counter(1,totals));
                    pipeline.addBefore("packet_handler",NAME+"_logical",new Counter(2,totals));
                } else if(reset) {
                    var totals=new Traffic();
                    first.totals=totals;
                    ((Counter)pipeline.get(NAME+"_decoded")).totals=totals;
                    ((Counter)pipeline.get(NAME+"_logical")).totals=totals;
                }
                var result=first.totals.result();
                result.addProperty("compression",pipeline.get("decompress")!=null);
                return result;
            }).get(5,TimeUnit.SECONDS);
        }
    }
    private static void identity(JsonObject row) {
        row.addProperty("container_id",mc.player.containerMenu.containerId);
        row.addProperty("screen_identity",System.identityHashCode(mc.gui.screen()));
        row.addProperty("menu_identity",System.identityHashCode(mc.player.containerMenu));
        row.addProperty("tick",mc.level.getGameTime());
        row.addProperty("frame",hook.frame);
    }

    private static void drive(JsonObject script) throws Exception {
        results.addProperty("finished", false);
        results.add("steps", steps);
        try {
            until("客户端启动", 120, () -> (mc = Minecraft.getInstance()) != null && mc.isGameLoadFinished());
            if (LOOPBACK) {
                until("回环世界", 90, () -> mc.level != null && mc.player != null);
                until("加载服务器资源包", 90, () -> mc.gui.overlay() == null && mc.gui.screen() == null
                    && mc.getResourcePackRepository().getSelectedIds().stream().anyMatch(id -> id.startsWith("server/")));
                // A warm download can select the server pack before the reload starts.
                // Reload clears pending toasts. Install the frame probe only after the
                // same world has advanced with its server pack and no loading screen.
                long settledAt = Long.MIN_VALUE;
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
                while (true) {
                    long tick = client(() -> mc.level != null && mc.player != null && mc.gui.overlay() == null
                        && mc.gui.screen() == null && mc.getResourcePackRepository().getSelectedIds()
                            .stream().anyMatch(id -> id.startsWith("server/")) ? mc.level.getGameTime() : Long.MIN_VALUE);
                    if (tick == Long.MIN_VALUE || settledAt == Long.MIN_VALUE || tick < settledAt) settledAt = tick;
                    else if (tick - settledAt >= 20) break;
                    if (System.nanoTime() > deadline) throw new IllegalStateException("服务器资源包未稳定加载");
                    Thread.sleep(20);
                }
            } else {
                // Datapack registries (dialogs) make the disposable world "experimental": skip its backup prompt.
                until("世界加载", 60, () -> mc.level != null || mc.gui.screen() instanceof BackupConfirmScreen);
                if (mc.gui.screen() instanceof BackupConfirmScreen prompt)
                    client(() -> { ((BackupConfirmScreen.Listener) field(prompt, "onProceed")).proceed(false, false); return null; });
                until("进入世界", 60, () -> mc.level != null && mc.player != null && mc.getSingleplayerServer() != null
                    && mc.gui.screen() == null && mc.gui.overlay() == null);
            }
        } catch (Exception error) {
            results.addProperty("error", error.getMessage() + "，界面 " + (mc == null ? "无" : String.valueOf(mc.gui.screen())));
            if (mc != null) try { shot("load-failed.png"); } catch (Exception ignored) { }
            finish();
            return;
        }
        try {
            client(() -> { hook.install(); mc.getFramerateLimitTracker().setFramerateLimit(IDLE_FPS); return null; });
            if (!LOOPBACK) {
                for (String rule : List.of("send_command_feedback", "advance_time", "advance_weather", "spawn_mobs", "log_admin_commands"))
                    command("gamerule " + rule + " false");
                command("time set noon");
                command("weather clear");
                tp(0, 0, 0, 0, 0);
                ticks(20);
            } else frames(5);
            results.add("environment", environment());
            save();
        } catch (Exception error) {
            error.printStackTrace();
            results.addProperty("error", "初始化失败：" + error);
            finish();
            return;
        }
        boolean ok = true, stop = script.has("stop_on_error") && script.get("stop_on_error").getAsBoolean();
        for (JsonElement element : script.getAsJsonArray("steps")) {
            JsonObject step = element.getAsJsonObject(), result = new JsonObject();
            result.add("step", step);
            long start = System.nanoTime();
            try {
                JsonObject data = step(step);
                if (data != null) result.add("result", data);
                result.addProperty("ok", true);
            } catch (Throwable error) {
                result.addProperty("ok", false);
                result.addProperty("error", String.valueOf(error.getMessage() == null ? error : error.getMessage()));
                System.out.println("[bench] 步骤失败 " + step + "\n" + error);
                if (!step.has("optional")) ok = false;
            }
            result.addProperty("ms", (System.nanoTime() - start) / 1_000_000);
            steps.add(result);
            save();
            if (!ok && stop) break;
        }
        results.addProperty("ok", ok);
        results.addProperty("finished", true);
        finish();
    }

    private static synchronized void save() throws Exception {
        Path file = out.resolve("bench.json"), temp = out.resolve("bench.json.tmp");
        Files.writeString(temp, GSON.toJson(results), StandardCharsets.UTF_8);
        // A reader on Windows may briefly deny deletion while looking at the previous snapshot.
        // Never truncate the destination or change the pass/fail result on a failed write.
        for (int attempt = 0; ; attempt++) {
            try {
                Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                           java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (java.nio.file.FileSystemException busy) {
                if (attempt == 7) throw busy;
                Thread.sleep(10L << attempt);
            }
        }
    }

    private static void finish() throws Exception {
        save();
        System.out.println("[bench] 完成");
        if (mc != null) mc.execute(mc::stop);
        Thread.sleep(30_000);
        Runtime.getRuntime().halt(0);
    }

    private static JsonObject environment() throws Exception {
        return client(() -> {
            var device = RenderSystem.getDevice().getDeviceInfo();
            var json = new JsonObject();
            json.addProperty("version", net.minecraft.SharedConstants.getCurrentVersion().name());
            json.addProperty("backend", device.backendName());
            json.addProperty("gpu", device.name());
            json.addProperty("driver", device.driverInfo());
            json.addProperty("java", System.getProperty("java.version"));
            json.add("packs", GSON.toJsonTree(mc.getResourcePackRepository().getSelectedIds()));
            json.addProperty("vsync", mc.options.enableVsync().get());
            json.addProperty("fov", mc.options.fov().get());
            json.addProperty("render_distance", mc.options.renderDistance().get());
            view(json);
            return json;
        });
    }

    private static void view(JsonObject json) {
        Window window = mc.getWindow();
        json.addProperty("width", window.getWidth());
        json.addProperty("height", window.getHeight());
        json.addProperty("gui_scale", window.getGuiScale());
    }

    private static int displays() {
        int count=0;
        for(var entity:mc.level.entitiesForRendering())
            if(entity instanceof net.minecraft.world.entity.Display) count++;
        return count;
    }

    // 26.4 added a repeat flag to the keyboard event.
    private static net.minecraft.client.input.KeyEvent escapeKey() throws ReflectiveOperationException {
        var type = net.minecraft.client.input.KeyEvent.class;
        try {
            return type.getConstructor(int.class, int.class, int.class).newInstance(InputConstants.KEY_ESCAPE, 0, 0);
        } catch (NoSuchMethodException newer) {
            return type.getConstructor(int.class, int.class, int.class, boolean.class)
                .newInstance(InputConstants.KEY_ESCAPE, 0, 0, false);
        }
    }

    // Opt in for pose/seat checks. These are received interpolation targets, not measured pixels.
    private static JsonObject subjects() {
        var result = new JsonObject();
        result.addProperty("fov", mc.options.fov().get());
        var list = new JsonArray();
        for (var entity : mc.level.entitiesForRendering()) {
            boolean player = entity instanceof net.minecraft.world.entity.player.Player;
            if (!player && !(entity instanceof net.minecraft.world.entity.Display)
                    && !(entity instanceof net.minecraft.world.entity.decoration.ArmorStand)) continue;
            var obj = new JsonObject();
            obj.addProperty("id", entity.getId());
            obj.addProperty("type", entity.getClass().getSimpleName());
            obj.add("position", GSON.toJsonTree(new double[]{entity.getX(), entity.getY(), entity.getZ()}));
            obj.addProperty("yaw", entity.getYRot());
            obj.addProperty("pitch", entity.getXRot());
            if (player) {
                obj.addProperty("eye", entity.getEyeY());
                obj.addProperty("self", entity == mc.player);
                obj.addProperty("mounted", entity.isPassenger());
            }
            if (entity instanceof net.minecraft.world.entity.Display display && display.renderState() != null) {
                var target = display.renderState().transformation().get(1f).getMatrix();
                obj.add("target", GSON.toJsonTree(target.get(new float[16])));
            }
            list.add(obj);
        }
        result.add("entities", list);
        identity(result);
        return result;
    }

    private static JsonObject step(JsonObject s) throws Exception {
        String key = s.keySet().iterator().next();
        JsonElement value = s.get(key);
        switch (key) {
            case "iris_status" -> {
                return client(()->{
                    Class<?> iris=Class.forName("net.irisshaders.iris.Iris");
                    var status=new JsonObject();
                    status.addProperty("name",String.valueOf(iris.getMethod("getCurrentPackName").invoke(null)));
                    status.addProperty("selected",((java.util.Optional<?>)iris.getMethod("getCurrentPack").invoke(null)).isPresent());
                    status.addProperty("fallback",(Boolean)iris.getMethod("isFallback").invoke(null));
                    System.out.println("[bench] IRIS "+status);
                    return status;
                });
            }
            // Paired loopback scripts write into fresh sibling output folders A and B.
            // A marker must be new, so reusing a stale run fails instead of skipping a rendezvous.
            case "barrier" -> {
                String side=out.getFileName().toString(), name=value.getAsString();
                if (!LOOPBACK || !side.matches("[AB]") || !name.matches("[a-zA-Z0-9_-]{1,72}"))
                    throw new IllegalArgumentException("Use a fresh A/B output pair and a simple barrier ID");
                Path peer=out.resolveSibling(side.equals("A")?"B":"A");
                String flag="sync-"+name;
                Files.createFile(out.resolve(flag));
                long start=System.nanoTime();
                while(!Files.isRegularFile(peer.resolve(flag), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    if(System.nanoTime()-start>TimeUnit.SECONDS.toNanos(100))
                        throw new IllegalStateException("Peer did not reach "+name);
                    Thread.sleep(25);
                }
            }
            case "network" -> { return Traffic.observe(value.getAsBoolean()); }
            case "menu_traffic" -> { return client(()->MenuTraffic.observe(value.getAsBoolean())); }
            case "wait_displays" -> {
                int expected=value.getAsInt();
                long start=System.nanoTime();
                int count;
                while((count=client(Bench::displays))!=expected) {
                    if(System.nanoTime()-start>TimeUnit.SECONDS.toNanos(20))
                        throw new IllegalStateException("Expected "+expected+" displays, got "+count);
                    Thread.sleep(50);
                }
                var json=new JsonObject();
                json.addProperty("displays",count);
                return json;
            }
            case "state" -> {
                return client(() -> {
                    JsonObject state = new JsonObject();
                    state.addProperty("screen", mc.gui.screen() == null ? "-" : screen().getClass().getSimpleName());
                    state.add("packs", GSON.toJsonTree(mc.getResourcePackRepository().getSelectedIds()));
                    state.addProperty("displays", displays());
                    state.addProperty("vehicle",mc.player.isPassenger());
                    var at=mc.player.position();
                    state.addProperty("x",at.x);
                    state.addProperty("y",at.y);
                    state.addProperty("z",at.z);
                    state.addProperty("world",mc.level.dimension().toString());
                    identity(state);
                    view(state);
                    return state;
                });
            }
            case "subjects" -> { return client(Bench::subjects); }
            case "fov" -> {
                int degrees = value.getAsInt();
                if (degrees < 30 || degrees > 110) throw new IllegalArgumentException("FOV must be 30..110");
                client(() -> { mc.options.fov().set(degrees); return null; });
            }
            case "angle" -> {
                var angles = value.getAsJsonArray();
                float yaw = angles.get(0).getAsFloat(), pitch = angles.get(1).getAsFloat();
                if (!Float.isFinite(yaw) || !(pitch >= -90 && pitch <= 90))
                    throw new IllegalArgumentException("Expected finite yaw and pitch in -90..90");
                client(() -> { mc.player.setYRot(yaw); mc.player.setXRot(pitch); return null; });
            }
            case "wait_screen" -> until(value.getAsString(), 15, () ->
                mc.gui.screen() != null && mc.gui.screen().getClass().getSimpleName().equals(value.getAsString()));
            case "command" -> { return command(value.getAsString()); }
            case "keys" -> {client(()->{
                String k=value.getAsString();
                mc.options.keyUp.setDown(k.contains("w"));mc.options.keyDown.setDown(k.contains("s"));
                mc.options.keyLeft.setDown(k.contains("a"));mc.options.keyRight.setDown(k.contains("d"));
                mc.options.keyJump.setDown(k.contains("j"));mc.options.keyShift.setDown(k.contains("x"));
                mc.options.keyUse.setDown(k.contains("u"));return null;
            });}
            case "batch" -> {
                var all=new JsonArray();
                long start=System.nanoTime();
                for(var item:value.getAsJsonArray()) {
                    var seq=item.getAsJsonArray();
                    long left=seq.get(0).getAsLong()-(System.nanoTime()-start)/1000000;
                    if(left>0)Thread.sleep(left);
                    client(()->{
                        for(int i=1;i<seq.size();i++){
                            int n=seq.get(i).getAsInt();
                            JsonObject event=new JsonObject();
                            event.addProperty("t",System.currentTimeMillis());
                            event.addProperty("slot",n);
                            event.addProperty("cid",mc.player.containerMenu.containerId);
                            boolean ok=false;
                            if(mc.gui.screen() instanceof ContainerScreen){
                                if(n<0)ok=screen().keyPressed(escapeKey());
                                else{
                                    hook.mouseX=(screen().width-176)/2+16+18*(n%9);
                                    hook.mouseY=(screen().height-222)/2+26+18*(n/9);
                                    var e=new MouseButtonEvent(hook.mouseX,hook.mouseY,new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT,0));
                                    ok=screen().mouseClicked(e,false);
                                    if(mc.gui.screen()!=null)mc.gui.screen().mouseReleased(e);
                                }
                            }
                            event.addProperty("accepted",ok);all.add(event);
                        }
                        hook.mouseX=hook.mouseY=0;return null;
                    });
                }
                JsonObject o=new JsonObject();o.add("events",all);return o;
            }
            case "items" -> {return client(()->{
                var p=mc.player;
                var o=new JsonObject();
                var co=p.containerMenu;
                o.addProperty("id",co.containerId);
                o.addProperty("cursor",co.getCarried().toString());
                int total=co.getCarried().getCount();
                var slots=new JsonArray();
                for(int i=0;i<co.slots.size();i++) {
                    var ss=co.getSlot(i);
                    if(ss.container==p.getInventory() && ss.hasItem()) {slots.add(i+"="+ss.getItem().toString());total+=ss.getItem().getCount();}
                }
                o.add("inventory",slots);o.addProperty("sum",total);return o;
            });}
            case "action" -> {client(()->{
                for(var act:value.getAsJsonArray()){
                    var row=act.getAsJsonArray();
                    mc.gameMode.handleContainerInput(mc.player.containerMenu.containerId,row.get(0).getAsInt(),row.get(1).getAsInt(),
                      net.minecraft.world.inventory.ContainerInput.valueOf(row.get(2).getAsString()),mc.player);
                }
                return null;});Thread.sleep(190);}
            case "slot" -> {client(()->{
                if(!(screen() instanceof ContainerScreen))throw new IllegalStateException("Expected chest");
                int n=value.getAsInt(),rows=(mc.player.containerMenu.slots.size()-36)/9;
                hook.mouseX=(screen().width-176)/2+16+18*(n%9);hook.mouseY=(screen().height-(114+18*rows))/2+26+18*(n/9);
                return null;});frames(2);
                if(!s.has("hover"))client(()->{
                   var e=new MouseButtonEvent(hook.mouseX,hook.mouseY,new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT,0));
                   screen().mouseClicked(e,false);
                   if(mc.gui.screen()!=null)mc.gui.screen().mouseReleased(e);return null;});
                frames(3);if(!s.has("hover")){hook.mouseX=0;hook.mouseY=0;Thread.sleep(140);}
            }
            case "commands" -> { for (JsonElement c : value.getAsJsonArray()) command(c.getAsString()); }
            case "tp", "camera" -> {
                JsonArray a = value.getAsJsonArray();
                double y = a.get(1).getAsDouble() - (key.equals("camera") ? 1.62 : 0);
                tp(a.get(0).getAsDouble(), y, a.get(2).getAsDouble(),
                    a.size() > 3 ? a.get(3).getAsFloat() : 0, a.size() > 4 ? a.get(4).getAsFloat() : 0);
            }
            case "wait_ticks" -> ticks(value.getAsInt());
            case "wait_frames" -> frames(value.getAsInt());
            case "wait_ms" -> Thread.sleep(value.getAsLong());
            case "screenshot" -> { frames(s.has("frames") ? s.get("frames").getAsInt() : 3); return shot(value.getAsString()); }
            case "open_dialog" -> dialog(value);
            case "open_container_title" -> container(value, s);
            case "close_screen" -> close();
            case "gui_scale" -> {
                client(() -> { mc.options.guiScale().set(value.getAsInt()); mc.resizeGui(); return null; });
                frames(2);
                return client(() -> { var json = new JsonObject(); view(json); return json; });
            }
            case "window" -> { return window(value.getAsJsonArray().get(0).getAsInt(), value.getAsJsonArray().get(1).getAsInt()); }
            case "hide_hud" -> client(() -> { if (mc.gui.hud.isHidden() != value.getAsBoolean()) mc.gui.hud.toggle(); return null; });
            case "time" -> command("time set " + value.getAsString());
            case "game_time" -> { return gameTime(value.getAsLong()); }
            case "freeze" -> {
                boolean freeze = value.getAsBoolean();
                command("tick " + (freeze ? "freeze" : "unfreeze"));
                until("tick freeze", 5, () -> mc.level.tickRateManager().runsNormally() != freeze);
                frames(2);
            }
            case "tick_step" -> {
                long target = mc.level.getGameTime() + value.getAsInt();
                command("tick step " + value.getAsInt());
                until("单步推进", 5 + value.getAsInt() / 5.0, () -> mc.level.getGameTime() >= target && !mc.level.tickRateManager().runsNormally());
                frames(2);
            }
            case "hover" -> { point(value); frames(2); }
            case "click" -> {
                point(value);
                int button = s.has("button") ? s.get("button").getAsInt() : InputConstants.MOUSE_BUTTON_LEFT;
                client(() -> {
                    var event = new MouseButtonEvent(hook.mouseX, hook.mouseY, new MouseButtonInfo(button, 0));
                    screen().mouseClicked(event, false);
                    if (mc.gui.screen() != null) mc.gui.screen().mouseReleased(event);
                    return null;
                });
                frames(3);
            }
            case "drag" -> drag(value.getAsJsonArray());
            case "scroll" -> {
                if (s.has("at")) point(s.get("at"));
                client(() -> screen().mouseScrolled(hook.mouseX, hook.mouseY, 0, value.getAsDouble()));
                frames(2);
            }
            case "measure" -> { return measure(value.getAsJsonObject()); }
            case "reload" -> { client(() -> { mc.reloadResourcePacks(); return null; }); Thread.sleep(200); until("资源重载", 90, () -> mc.gui.overlay() == null); }
            case "log" -> System.out.println("[bench] " + value.getAsString());
            default -> throw new IllegalArgumentException("未知步骤 " + key);
        }
        return null;
    }

    private static Screen screen() {
        Screen screen = mc.gui.screen();
        if (screen == null) throw new IllegalStateException("当前没有打开的界面");
        return screen;
    }

    private static void point(JsonElement value) {
        hook.mouseX = value.isJsonArray() ? value.getAsJsonArray().get(0).getAsDouble() : 0;
        hook.mouseY = value.isJsonArray() ? value.getAsJsonArray().get(1).getAsDouble() : 0;
    }

    private static void drag(JsonArray a) throws Exception {
        double x = a.get(0).getAsDouble(), y = a.get(1).getAsDouble(), dx = a.get(2).getAsDouble() - x, dy = a.get(3).getAsDouble() - y;
        client(() -> screen().mouseClicked(new MouseButtonEvent(x, y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0)), false));
        for (int i = 1; i <= 8; ++i) {
            hook.mouseX = x + dx * i / 8;
            hook.mouseY = y + dy * i / 8;
            client(() -> screen().mouseDragged(new MouseButtonEvent(hook.mouseX, hook.mouseY, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0)), dx / 8, dy / 8));
            frames(1);
        }
        client(() -> screen().mouseReleased(new MouseButtonEvent(hook.mouseX, hook.mouseY, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0))));
        frames(2);
    }

    private static JsonObject command(String text) throws Exception {
        if (LOOPBACK) {
            client(() -> { mc.getConnection().sendCommand(text); return null; });
            JsonObject sent = new JsonObject();
            sent.addProperty("submitted", text);
            return sent;
        }
        List<String> messages = new ArrayList<>();
        int[] outcome = {-1, 0};
        CommandSource sink = new CommandSource() {
            @Override public void sendSystemMessage(Component message) { messages.add(message.getString()); }
            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        };
        server(() -> {
            var source = player().createCommandSourceStack().withSource(sink).withPermission(PermissionSet.ALL_PERMISSIONS)
                .withCallback((success, value) -> { outcome[0] = success ? 1 : 0; outcome[1] = value; });
            mc.getSingleplayerServer().getCommands().performPrefixedCommand(source, text);
            return null;
        });
        if (outcome[0] < 1) throw new IllegalStateException("命令失败：" + text + " → " + String.join(" ", messages));
        var json = new JsonObject();
        json.addProperty("value", outcome[1]);
        json.addProperty("message", String.join("\n", messages));
        return json;
    }

    private static void tp(double x, double y, double z, float yaw, float pitch) throws Exception {
        if (LOOPBACK) {
            command("minecraft:teleport @s " + x + " " + y + " " + z + " " + yaw + " " + pitch);
        } else server(() -> {
            ServerPlayer p = player();
            p.getAbilities().flying = p.getAbilities().mayfly;
            p.onUpdateAbilities();
            p.teleportTo(p.level(), x, y, z, Set.of(), yaw, pitch, true);
            return null;
        });
        until("传送", 10, () -> mc.player.position().distanceToSqr(x, y, z) < 1e-4
            && Math.abs(Math.IEEEremainder(mc.player.getYRot() - yaw, 360)) < 0.01
            && Math.abs(mc.player.getXRot() - pitch) < 0.01);
        client(() -> { mc.mouseHandler.releaseMouse(); return null; });
        ticks(5);
        until("区块编译", 20, () -> mc.levelExtractor.countRenderedSections() > 0 && mc.levelRenderer.hasRenderedAllSections());
        frames(5);
    }

    private static JsonObject gameTime(long time) throws Exception {
        // A frozen client renders at partial tick 1, so store one tick less to get GameTime = time / 24000.
        long raw = mc.level.tickRateManager().runsNormally() ? time : Math.floorMod(time - 1, 24000L);
        server(() -> { ((ServerLevelData) mc.getSingleplayerServer().overworld().getLevelData()).setGameTime(raw); return null; });
        client(() -> { mc.level.setTimeFromServer(raw); return null; });
        frames(2);
        var json = new JsonObject();
        json.addProperty("client_game_time", mc.level.getGameTime());
        return json;
    }

    private static void dialog(JsonElement value) throws Exception {
        if (value.isJsonPrimitive()) {
            Screen before = mc.gui.screen();
            command("dialog show @s " + value.getAsString());
            until("对话框打开", 5, () -> mc.gui.screen() instanceof DialogScreen<?> && mc.gui.screen() != before);
        } else {
            Screen before = mc.gui.screen();
            server(() -> {
                var ops = mc.getSingleplayerServer().registryAccess().createSerializationContext(JsonOps.INSTANCE);
                player().openDialog(Holder.direct(Dialog.DIRECT_CODEC.parse(ops, value).getOrThrow()));
                return null;
            });
            until("对话框打开", 5, () -> mc.gui.screen() instanceof DialogScreen<?> && mc.gui.screen() != before);
        }
        frames(3);
    }

    private static void container(JsonElement title, JsonObject s) throws Exception {
        int rows = s.has("rows") ? s.get("rows").getAsInt() : 6;
        List<MenuType<ChestMenu>> types = List.of(MenuType.GENERIC_9x1, MenuType.GENERIC_9x2, MenuType.GENERIC_9x3,
            MenuType.GENERIC_9x4, MenuType.GENERIC_9x5, MenuType.GENERIC_9x6);
        Screen before = mc.gui.screen();
        server(() -> {
            var ops = mc.getSingleplayerServer().registryAccess().createSerializationContext(JsonOps.INSTANCE);
            Component text = ComponentSerialization.CODEC.parse(ops, title).getOrThrow();
            var box = new SimpleContainer(rows * 9);
            if (s.has("items")) for (var entry : s.getAsJsonObject("items").entrySet()) {
                JsonElement item = entry.getValue();
                if (item.isJsonPrimitive()) { var id = new JsonObject(); id.add("id", item); item = id; }
                box.setItem(Integer.parseInt(entry.getKey()), ItemStack.CODEC.parse(ops, item).getOrThrow());
            }
            player().openMenu(new SimpleMenuProvider((id, inventory, p) -> new ChestMenu(types.get(rows - 1), id, inventory, box, rows), text));
            return null;
        });
        until("箱子打开", 5, () -> mc.gui.screen() instanceof ContainerScreen && mc.gui.screen() != before);
        ticks(2);
    }

    private static void close() throws Exception {
        client(() -> {
            if (mc.player.containerMenu != mc.player.inventoryMenu) mc.player.closeContainer();
            mc.gui.setScreen(null);
            mc.mouseHandler.releaseMouse();
            return null;
        });
        hook.mouseX = hook.mouseY = 0;
        ticks(2);
    }

    private static JsonObject window(int width, int height) throws Exception {
        client(() -> { mc.getWindow().setWindowed(width, height); return null; });
        try { until("窗口尺寸", 5, () -> mc.getWindow().getWidth() == width && mc.getWindow().getHeight() == height); }
        catch (IllegalStateException error) {
            throw new IllegalStateException("窗口只能到 " + mc.getWindow().getWidth() + "×" + mc.getWindow().getHeight());
        }
        frames(5);
        return client(() -> { var json = new JsonObject(); view(json); return json; });
    }

    private static JsonObject shot(String name) throws Exception {
        CompletableFuture<NativeImage> future = new CompletableFuture<>();
        var json = new JsonObject();
        client(() -> {
            if(mc.player!=null && mc.level!=null) identity(json);
            Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), future::complete);
            return null;
        });
        try (NativeImage image = await(future, 20)) {
            Path file = out.resolve(name);
            Files.createDirectories(file.getParent());
            image.writeToFile(file);
        }
        client(() -> {
            view(json);
            if (mc.level != null) json.addProperty("game_time", mc.level.getGameTime());
            if (mc.player != null) {
                var at = mc.gameRenderer.mainCamera().position();
                json.addProperty("camera", at.x + " " + at.y + " " + at.z + " " + mc.player.getYRot() + " " + mc.player.getXRot());
            }
            json.addProperty("screen", mc.gui.screen() == null ? "" : mc.gui.screen().getClass().getSimpleName());
            return null;
        });
        return json;
    }

    private static JsonObject measure(JsonObject spec) throws Exception {
        String name = spec.has("name") ? spec.get("name").getAsString() : "measure" + steps.size();
        int count = spec.has("frames") ? spec.get("frames").getAsInt() : 600, warmup = spec.has("warmup") ? spec.get("warmup").getAsInt() : 200;
        int ticks=spec.has("ticks")?spec.get("ticks").getAsInt():0;
        if(ticks<0 || ticks>2400 || !name.matches("[a-zA-Z0-9_.-]{1,120}")) throw new IllegalArgumentException("Invalid measurement window");
        if(ticks>0) count=32*ticks+100;
        double limit = spec.has("max_seconds") ? spec.get("max_seconds").getAsDouble() : 60;
        var tracker = mc.getFramerateLimitTracker();
        client(() -> { System.gc(); tracker.setFramerateLimit(260); return null; });
        int capacity=count;
        CompletableFuture<Void> done = client(() -> hook.measure(warmup, capacity,ticks));
        try { done.get((long) (limit * 1000), TimeUnit.MILLISECONDS); }
        catch (java.util.concurrent.TimeoutException error) { throw new IllegalStateException("测量未在 " + limit + " 秒内取满 " + count + " 帧"); }
        finally { client(() -> { hook.cancel(); tracker.setFramerateLimit(IDLE_FPS); mc.debugEntries.rebuildCurrentList(); return null; }); }
        var json = new JsonObject();
        json.addProperty("name", name);
        count=hook.count;
        json.addProperty("first_tick",hook.firstTick);
        // The server may correct the world clock while the driver thread is waking up.
        // Validate against the frame that actually ended this measurement.
        json.addProperty("last_tick",hook.lastTick);
        if(ticks>0 && hook.lastTick<hook.untilTick) throw new IllegalStateException("Frame capacity exhausted at "
            +count+" frames and "+(hook.lastTick-hook.firstTick)+"/"+ticks+" ticks");
        view(json);
        json.addProperty("screen", mc.gui.screen() == null ? "" : mc.gui.screen().getClass().getSimpleName());
        json.addProperty("throttle", tracker.getThrottleReason().name());
        json.add("frame_ms", stats(hook.cpu, count));
        json.add("render_cpu_ms", stats(hook.render, count));
        json.add("gpu_ms", stats(hook.gpu, hook.gpuCount));
        var raw = new JsonObject();
        raw.add("frame_ms", raw(hook.cpu, count));
        raw.add("render_cpu_ms", raw(hook.render, count));
        raw.add("gpu_ms", raw(hook.gpu, hook.gpuCount));
        Files.writeString(out.resolve("measure-" + name + ".json"), raw.toString(), StandardCharsets.UTF_8);
        return json;
    }

    private static JsonArray raw(long[] values, int count) {
        var array = new JsonArray();
        for (int i = 0; i < count; ++i) array.add(new JsonPrimitive(values[i] / 1e6));
        return array;
    }

    private static JsonObject stats(long[] values, int count) {
        var json = new JsonObject();
        json.addProperty("n", count);
        if (count == 0) return json;
        double[] sorted = new double[count];
        double sum = 0, square = 0;
        for (int i = 0; i < count; ++i) sum += sorted[i] = values[i] / 1e6;
        double mean = sum / count;
        for (double v : sorted) square += (v - mean) * (v - mean);
        Arrays.sort(sorted);
        json.addProperty("mean", mean);
        json.addProperty("std", Math.sqrt(square / count));
        json.addProperty("min", sorted[0]);
        for (int p : new int[] {50, 95, 99}) json.addProperty("p" + p, sorted[(int) Math.min(count - 1, Math.round(p / 100.0 * (count - 1)))]);
        json.addProperty("max", sorted[count - 1]);
        return json;
    }
}

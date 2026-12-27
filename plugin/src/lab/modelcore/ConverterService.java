package lab.modelcore;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import lab.modelcore.pack.PackBuilder;
import lab.modelcore.pack.PackTarget;
import org.bukkit.plugin.Plugin;

/** A single flight covers the worker, pending main-thread callback, installation and runtime commit. */
final class ConverterService {
    record Result(Path staging, ArtifactStore.Build build, String error) {}
    private final Plugin plugin;
    private final Consumer<Runnable> dispatch;
    private final Path data;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofPlatform()
        .daemon().name("ModelCore converter").factory());
    private volatile Future<?> active;
    private volatile Path building;
    private volatile boolean closed;
    private volatile boolean busy;
    private volatile Path pending;

    ConverterService(Plugin plugin) {
        this.plugin = plugin;
        data = ModelCoreStorage.data(plugin);
        dispatch = task -> plugin.getServer().getScheduler().runTask(plugin, task);
    }

    ConverterService(Path data, Consumer<Runnable> dispatch) {
        plugin = null;
        this.data = data;
        this.dispatch = dispatch;
    }

    void run(boolean convert, Path existing, Consumer<Result> callback) {
        if (closed || busy) {
            callback.accept(new Result(null, null, "转换或重载任务仍在运行。"));
            return;
        }
        var config = plugin.getConfig();
        Path staging = convert ? data.resolve(".converter-" + UUID.randomUUID()) : null;
        Path root = ModelCoreStorage.resolve(data, config.getString("converter.project-root", ""));
        int timeout = Math.clamp(config.getInt("converter.timeout-seconds", 600), 10, 3600);
        int jobs = Math.clamp(config.getInt("converter.jobs", Math.min(4,
            Math.max(1, Runtime.getRuntime().availableProcessors() / 2))), 1, 16);
        long memory = Math.clamp(config.getLong("converter.memory-mb", 512), 64, 65536);
        int raySteps = Math.clamp(config.getInt("converter.ray-steps", 900), 900, 8192);
        PackBuilder.Profile profile;
        try {
            profile = PackBuilder.Profile.valueOf(config.getString("converter.profile", "mixed").trim()
                .replace('-', '_').toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException error) {
            callback.accept(new Result(null, null, "converter.profile 仅支持 mixed 或 native-only。"));
            return;
        }
        if (convert && (!config.getBoolean("converter.enabled") || root == null)) {
            callback.accept(new Result(null, null, "请先配置并开启 converter。"));
            return;
        }
        String client=config.getString("converter.target", "26.3").strip();
        String server=plugin.getServer().getMinecraftVersion();
        Path cache=ModelCoreStorage.resolve(data,config.getString("converter.cache-directory",".model-cache"));
        submit(staging, () -> {
            if (!convert && !Files.isDirectory(existing)) return ArtifactStore.Build.manual(existing);
            var target=target(client,server);
            if (convert) {
                build(staging, root, new PackBuilder.Options(jobs, raySteps, Duration.ofSeconds(timeout),
                    memory << 20, cache, profile, target));
                return ArtifactStore.validate(staging,target);
            }
            return ArtifactStore.validate(existing,target);
        }, callback);
    }

    static PackTarget target(String client,String server) {
        var target=PackTarget.parse(client);
        if(!server.equals(client))
            throw new IllegalArgumentException("converter.target 为 "+client+"，当前服务端为 "+server+"，请使用同版本资源包。");
        return target;
    }

    synchronized void submit(Path staging, Callable<ArtifactStore.Build> operation, Consumer<Result> callback) {
        if (closed || busy) {
            callback.accept(new Result(null, null, "转换或重载任务仍在运行。"));
            return;
        }
        busy = true;
        building = staging;
        active = worker.submit(() -> {
            Result result;
            try {
                if (closed) {
                    ArtifactStore.deleteTree(staging, data);
                    return;
                }
                result = new Result(staging, operation.call(), null);
            } catch (Exception | LinkageError e) {
                result = new Result(staging, null, e.toString());
            }
            queue(result, callback);
        });
    }

    private synchronized void queue(Result result, Consumer<Result> callback) {
        if (!closed) {
            pending = result.staging();
            try {
                dispatch.accept(() -> {
                    try {
                        if (!closed) callback.accept(result);
                    } finally {
                        pending = null;
                        busy = false;
                        if (Objects.equals(building, result.staging())) building = null;
                        active = null;
                        if (!closed) cleanup(result.staging()); // close owns a pending stage
                    }
                });
                return;
            } catch (RuntimeException e) {
                pending = null;
                busy = false;
                if (Objects.equals(building, result.staging())) building = null;
                active = null;
                System.getLogger("ModelCore").log(System.Logger.Level.WARNING, "Cannot schedule commit", e);
            }
        }
        ArtifactStore.deleteTree(result.staging(), data);
    }

    private void build(Path staging, Path root, PackBuilder.Options options) throws IOException {
        PackBuilder.build(root, staging, options, (completed, total, current) -> {
                if (plugin != null) plugin.getLogger().fine("ModelCore compile " + completed + "/" + total + " " + current);
        });
    }

    synchronized void cleanup(Path path) {
        if (path != null) {
            if (closed) Thread.ofPlatform().daemon().start(() -> ArtifactStore.deleteTree(path, data));
            else worker.execute(() -> ArtifactStore.deleteTree(path, data));
        }
    }

    synchronized void close() {
        if (closed) return;
        closed = true;
        Future<?> flight = active;
        if (flight != null) flight.cancel(true);
        Path current = building;
        Path path = pending;
        // Keep queued cleanup operations. cancel(true) above targets only the active build.
        worker.shutdown();
        if (current != null || path != null) {
            // Let the interrupted compiler unwind before cleanup. Deleting concurrently can race a
            // writer on Windows and leave newly created files behind.
            Thread.ofPlatform().daemon().name("ModelCore converter cleanup").start(() -> {
                try { worker.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); }
                if (current != null) ArtifactStore.deleteTree(current, data);
                if (path != null && !path.equals(current)) ArtifactStore.deleteTree(path, data);
            });
        }
    }
}

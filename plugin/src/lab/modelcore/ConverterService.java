package lab.modelcore;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import lab.modelcore.api.BoneSampler;
import lab.modelcore.compiler.Budget;
import lab.modelcore.pack.BuildSnapshot;
import lab.modelcore.pack.PackBuilder;
import lab.modelcore.pack.PackTarget;
import lab.modelcore.pack.ResourceProject;
import org.bukkit.plugin.Plugin;
import org.bukkit.entity.Player;

/** A single flight covers the worker, pending main-thread callback, installation and runtime commit. */
final class ConverterService {
    record Result(Path staging, ArtifactStore.Build build, String error, String summary) {
        Result(Path staging,ArtifactStore.Build build,String error) { this(staging,build,error,""); }
    }
    interface Query { String read(Path root,PackBuilder.Options options) throws IOException; }
    enum Mode { LOAD, CONVERT, IMPORT, CHECK, QUERY }
    private BuildSnapshot snapshot; // worker only
    SourceRegistry resources; // Paper main thread
    private SourceRegistry.Batch publishing;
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
    private final Map<CompletableFuture<?>,Future<?>> preparations=new HashMap<>();

    ConverterService(Plugin plugin) {
        this.plugin = plugin;
        data = ModelCoreStorage.data(plugin);
        dispatch = task -> RuntimeThreads.global(plugin, task);
        if(plugin.getConfig().getBoolean("converter.enabled")) enableSources();
    }
    boolean busy() { return busy; }
    void enableSources() {
        var root=ModelCoreStorage.project(plugin);
        if(!closed && root!=null && root.startsWith(data)) {
            var logger=plugin.getLogger();
            worker.execute(()->{
                if(closed) return;
                try { ModelCoreStorage.directory(data,root.resolve("blueprints")); }
                catch(IOException error) { logger.warning("无法创建 blueprints 目录 · "+error); }
            });
        }
    }

    ConverterService(Path data, Consumer<Runnable> dispatch) {
        plugin = null;
        this.data = data;
        this.dispatch = dispatch;
    }

    void run(boolean convert, Path existing, Consumer<Result> callback) {
        run(convert?Mode.CONVERT:Mode.LOAD,existing,null,null,null,callback);
    }

    private record Settings(Path root,Path cache,String client,String server,int jobs,int raySteps,
                            Duration timeout,long bytes,PackBuilder.Profile profile) {
        PackBuilder.Options options(PackTarget target) {
            return new PackBuilder.Options(jobs,raySteps,timeout,bytes,cache,profile,target);
        }
    }
    private Settings settings(boolean requireProject) {
        var config = plugin.getConfig();
        Path root = ModelCoreStorage.project(plugin);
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
            throw new IllegalArgumentException("converter.profile 仅支持 mixed 或 native-only。");
        }
        if (requireProject && (!config.getBoolean("converter.enabled") || root == null))
            throw new IllegalArgumentException("请在 config.yml 开启 converter.enabled 并执行 /modelcore admin modules reload。project-root 留空即可使用插件目录。");
        String client=config.getString("converter.target", "26.3").strip();
        String server=plugin.getServer().getMinecraftVersion();
        Path cache=ModelCoreStorage.cache(plugin);
        return new Settings(root,cache,client,server,jobs,raySteps,Duration.ofSeconds(timeout),memory<<20,profile);
    }

    CompletionStage<BoneSampler> prepareBones(String id,String key,List<String> clips,List<String> nodes) {
        var settings=settings(true);
        var selected=List.copyOf(nodes);
        var files=resources==null?List.<ResourceProject.Input>of():resources.inputs();
        return prepare(()->withProject(settings.root,files,null,root->{
            var options=settings.options(target(settings.client,settings.server));
            var program=PackBuilder.prepareBones(root,options,id,key,selected);
            if(!program.clips().stream().map(String::strip).toList().equals(clips))
                throw new IllegalArgumentException("Animation catalog changed for "+id);
            return new RuntimeBones(id,key,selected,program);
        }));
    }

    private interface ProjectAction<T> { T run(Path project) throws Exception; }
    private <T> T withProject(Path root,List<ResourceProject.Input> inputs,SourceRegistry.Batch sources,
                              ProjectAction<T> action) throws Exception {
        if(inputs.isEmpty()) return action.run(root);
        Path temporary=Files.createTempDirectory(data,".sources-");
        try {
            Path combined=temporary.resolve("project");
            var result=ResourceProject.assemble(root,combined,inputs);
            if(sources!=null) sources.compiled(result);
            return action.run(combined);
        } finally { ArtifactStore.deleteTree(temporary,data); }
    }

    void published(ArtifactStore.Build build) {
        if(publishing!=null && build.pack()!=null) publishing.publish(build.pack().hash());
    }

    void retireSources() {
        if(resources!=null) {
            var previous=resources;
            resources=null;
            previous.close();
        }
    }

    // Share the converter worker. Never overlap image decoding with another heavy build or
    // retain completed programs in a plugin-wide cache. Only the requesting plugin owns them.
    synchronized <T> CompletionStage<T> prepare(Callable<T> operation) {
        if(closed || preparations.size()>=8)
            return CompletableFuture.failedFuture(new RejectedExecutionException("ModelCore preparation queue closed or full"));
        var result=new CompletableFuture<T>();
        preparations.put(result,worker.submit(()->{
            T value=null;
            Throwable failure=null;
            try {
                if(!closed) value=operation.call();
            } catch(Throwable error) { failure=error; }
            synchronized(ConverterService.this) {
                if(preparations.remove(result)==null) return;
            }
            if(failure==null) result.complete(value);
            else result.completeExceptionally(failure);
        }));
        return result.minimalCompletionStage();
    }

    void run(Mode mode,Path existing,ArtifactStore.Build current,String selected,Query query,Consumer<Result> callback) {
        run(mode,existing,current,selected,query,null,callback);
    }

    void run(Mode mode,Path existing,ArtifactStore.Build current,String selected,Query query,
             Player owner,Consumer<Result> callback) {
        if (closed || busy) {
            callback.accept(new Result(null, null, "转换或重载任务仍在运行。"));
            return;
        }
        Settings settings;
        try { settings=settings(mode!=Mode.LOAD); }
        catch(IllegalArgumentException error) { callback.accept(new Result(null,null,error.getMessage())); return; }
        boolean convert=mode!=Mode.LOAD && mode!=Mode.QUERY;
        Path staging = convert ? data.resolve(".converter-" + UUID.randomUUID()) : null;
        Path published=ModelCoreStorage.published(plugin);
        if(convert && !ModelCoreStorage.separate(data,settings.root,published,settings.cache)) {
            callback.accept(new Result(null,null,"输出必须是独立的直接子目录，不能与输入或缓存重叠。"));
            return;
        }
        var deadline=new Budget(settings.timeout,settings.bytes);
        boolean publication=mode==Mode.CONVERT || mode==Mode.IMPORT;
        var batch=mode==Mode.LOAD || resources==null?null:resources.batch(publication);
        var files=batch==null?List.<ResourceProject.Input>of():batch.files;
        timed(staging,deadline,owner, () -> withProject(settings.root,files,batch,root->{
            if(mode==Mode.LOAD && !Files.isDirectory(existing))
                return new Result(null,ArtifactStore.Build.manual(existing),null);
            var target=target(settings.client,settings.server);
            if(mode==Mode.LOAD) return new Result(null,ArtifactStore.validate(existing,target,deadline,false),null);
            var options=settings.options(target);
            if(mode==Mode.QUERY) return new Result(null,null,null,query.read(root,options));
            long start=System.nanoTime();
            boolean importing=mode==Mode.IMPORT;
            if(files.isEmpty() && mode!=Mode.CHECK && current!=null && snapshot!=null && current.receiptHash()!=null) {
                try {
                    var candidate=current.withCurrentStamps(published);
                    if(snapshot.matches(root,published,options,current.receiptHash(),importing)) {
                        candidate.checkUnchanged(published);
                        return new Result(null,candidate,null,"输入及 5 份制品哈希一致，复用已验证资源 · "+millis(start)+" ms");
                    }
                } catch(IOException changed) {
                    // A missing or altered deployment must be repaired via the regular staging path.
                    if(Thread.currentThread().isInterrupted()) throw changed;
                }
            }
            var next=mode==Mode.CHECK || !files.isEmpty()?null:new BuildSnapshot();
            var built=PackBuilder.build(root,staging,options,(completed,total,id)->
                plugin.getLogger().fine("ModelCore compile "+completed+"/"+total+" "+id),next,selected,importing);
            var build=ArtifactStore.validate(staging,target,deadline,mode==Mode.CHECK);
            if(mode!=Mode.CHECK) snapshot=next;
            return new Result(staging,build,null,"模型 "+built.models().size()+" · 时装 "+built.outfits()
                +" · 模型缓存 "+built.cacheHits()+"/"+built.models().size()+" · ZIP "+built.bytes()
                +" B · 编译和校验 "+millis(start)+" ms");
        }),result->{
            if(batch==null) { callback.accept(result); return; }
            try {
                if(!batch.current()) {
                    callback.accept(new Result(staging,null,"Resource registrations changed during build. Run pack build again."));
                    return;
                }
                if(publication) publishing=batch;
                callback.accept(result);
            } finally {
                publishing=null;
                batch.finish(result.error());
            }
        });
    }

    private static long millis(long start) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start); }

    void timed(Path staging,Budget budget,Callable<Result> operation,Consumer<Result> callback) {
        timed(staging,budget,null,operation,callback);
    }

    private void timed(Path staging,Budget budget,Player owner,Callable<Result> operation,Consumer<Result> callback) {
        schedule(staging,owner,()->{
            try(var scope=budget.enter()) {
                budget.check();
                var result=operation.call();
                budget.check();
                return result;
            }
        },result->{
            if(result.error()==null) {
                try { budget.check(); }
                catch(CancellationException expired) {
                    callback.accept(new Result(staging,null,expired.getMessage()));
                    return;
                }
            }
            callback.accept(result);
        });
    }

    static PackTarget target(String client,String server) {
        var target=PackTarget.parse(client);
        if(!server.equals(client))
            throw new IllegalArgumentException("converter.target 为 "+client+"，当前服务端为 "+server+"，请使用同版本资源包。");
        return target;
    }

    void submit(Path staging, Callable<ArtifactStore.Build> operation, Consumer<Result> callback) {
        schedule(staging,null,()->new Result(staging,operation.call(),null),callback);
    }

    private void schedule(Path staging,Player owner,Callable<Result> operation,Consumer<Result> callback) {
        synchronized(this) {
            if(!closed && !busy) {
                busy=true;
                building=staging;
                active=worker.submit(()->compile(staging,owner,operation,callback));
                return;
            }
        }
        callback.accept(new Result(null, null, "转换或重载任务仍在运行。"));
    }

    private void compile(Path staging,Player owner,Callable<Result> operation,Consumer<Result> callback) {
        Result result;
        try {
            if(closed) return; // close waits for this worker before removing its staging directory
            result=operation.call();
        } catch(Exception | LinkageError error) {
            result=new Result(staging,null,error.toString());
        }
        queue(result,owner,callback);
    }

    private synchronized void finish(Path staging) {
        pending = null;
        building = null;
        active = null;
        if (!closed) cleanup(staging);
        busy = false;
    }

    private void queue(Result result, Player owner, Consumer<Result> callback) {
        synchronized(this) {
            if(!closed) pending=result.staging();
            else {
                // The build may have returned a different staging path. Defer deletion
                // of the active writer's own path to close().
                if(!Objects.equals(building,result.staging())) cleanup(result.staging());
                return;
            }
        }
        // Never hold the converter monitor while scheduling or calling a plugin.
        // Even a dispatcher which enqueues and then throws cannot commit a stale result.
        var claimed=new java.util.concurrent.atomic.AtomicBoolean();
        Runnable cancel=()->{
            if(claimed.compareAndSet(false,true)) finish(result.staging());
        };
        Runnable commit=()->{
            if(!claimed.compareAndSet(false,true)) return;
            try {
                if(!closed) callback.accept(result);
            } finally { finish(result.staging()); }
        };
        try {
            if(closed) cancel.run();
            else if(owner==null || !RuntimeThreads.REGIONS) dispatch.accept(commit);
            else if(!owner.getScheduler().execute(plugin,commit,cancel,1)) cancel.run();
        } catch(RuntimeException | LinkageError error) {
            cancel.run();
            System.getLogger("ModelCore").log(System.Logger.Level.WARNING,"Cannot schedule commit",error);
        }
    }

    synchronized void cleanup(Path path) {
        if (path != null) {
            if (closed) Thread.ofPlatform().daemon().start(() -> ArtifactStore.deleteTree(path, data));
            else worker.execute(() -> ArtifactStore.deleteTree(path, data));
        }
    }

    void close() {
        List<CompletableFuture<?>> cancelled;
        Path current, path;
        synchronized(this) {
            if (closed) return;
            closed = true;
            cancelled=List.copyOf(preparations.keySet());
            for(var task:preparations.values()) task.cancel(true);
            preparations.clear();
            Future<?> flight = active;
            if (flight != null) flight.cancel(true);
            current = building;
            path = pending;
            // Keep queued cleanup operations. Only cancel builds and preparations.
            worker.shutdown();
        }
        // A dependent stage may invoke another plugin synchronously on this thread.
        for(var result:cancelled) result.cancel(false);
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

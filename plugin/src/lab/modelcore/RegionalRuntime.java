package lab.modelcore;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.ref.WeakReference;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import lab.modelcore.api.*;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.Plugin;

/**
 * Experimental Native packet producer. Each host or anchor owns one copy of the
 * mutable display engine. Only immutable catalog data and the viewer hub are shared.
 */
final class RegionalRuntime implements Listener {
    @FunctionalInterface interface Transport { DisplayPackets create() throws ReflectiveOperationException; }
    private final Plugin plugin;
    private final PackPublisher audience;
    private final ModelCoreServiceImpl api;
    private final Transport transport;
    private final int limit,total;
    private final Set<Instance> instances=ConcurrentHashMap.newKeySet();
    private final Map<Plugin,Integer> charged=new IdentityHashMap<>();
    private int count;
    private volatile boolean stopped;
    private record Generation(ModelCoreServiceImpl.Snapshot api,Map<String,List<String>> banks,Set<String> grouped) {
        Generation(ModelCoreServiceImpl.Snapshot snapshot) {
            this(snapshot,PackPublisher.banks(snapshot.build()),Set.copyOf(snapshot.build().rigs().keySet()));
        }
    }
    private volatile Generation generation;
    private final LongAdder rejected=new LongAdder(),retired=new LongAdder();
    final ModelCoreService service;

    RegionalRuntime(Plugin plugin,PackPublisher audience,ModelCoreServiceImpl api,Transport transport) {
        this.plugin=plugin;
        this.audience=audience;
        this.api=api;
        generation=new Generation(api.current());
        this.transport=transport;
        audience.virtual.regional();
        var config=plugin.getConfig();
        limit=config.getInt("api.max-displays-per-plugin",256);
        total=Math.min(config.getInt("api.max-displays-total",1024),config.getInt("native-motion.max-entities-total",256));
        service=proxy(ModelCoreService.class,this::dispatch);
    }
    private static <T> T proxy(Class<T> type,InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},handler));
    }
    private static Object call(Object target,Method method,Object[] args) throws Throwable {
        try { return method.invoke(target,args); }
        catch(InvocationTargetException error) { throw error.getCause(); }
    }
    private static Object object(Object self,Method method,Object[] args) {
        return switch(method.getName()) {
            case "equals" -> self==args[0];
            case "hashCode" -> System.identityHashCode(self);
            default -> "ModelCore regional "+self.getClass().getInterfaces()[0].getSimpleName();
        };
    }
    private static UnsupportedOperationException unsupported(String operation) {
        return new UnsupportedOperationException("Folia test build supports packet Native PARTS only: "+operation);
    }
    @SuppressWarnings("unchecked")
    private Object dispatch(Object self,Method method,Object[] args) throws Throwable {
        if(method.getDeclaringClass()==Object.class) return object(self,method,args);
        if(stopped) throw new IllegalStateException("ModelCore is disabled");
        return switch(method.getName()) {
            case "partInteractions","openMenuPreview" -> Optional.empty();
            case "sceneCapabilities" -> InvocationHandler.invokeDefault(self,method,args);
            case "menuAvailability","renderMode","renderPlan" -> {
                requireOwner((Player)args[0]);
                // Use the safe service defaults, with this proxy's reduced feature set.
                // A private plan can never authorize a shared regional display.
                yield InvocationHandler.invokeDefault(self,method,args);
            }
            case "viewerBudget" -> {
                if(args.length==1) yield Optional.empty();
                throw unsupported(method.getName());
            }
            case "apiVersion","apiRevision","role","actions","models","model","modelForBackend","worldModel",
                 "modelsWith","inspect","details","image","nativeMotion","nativeSampler","runtimeSupport","resourceVersion",
                 "template","templateIds","tooltip","renderTemplate","packState","confirmPack" -> {
                if(args!=null) for(Object arg:args) if(arg instanceof Player viewer) requireOwner(viewer);
                yield call(api,method,args);
            }
            case "features" -> {
                var available=EnumSet.copyOf(api.features());
                available.removeIf(feature->switch(feature.name()) {
                    case "PLUGIN_RESOURCES","PRIVATE_PREVIEW","ISOLATED_PREVIEW","GUI_SLOT","MENU_PREVIEW","COMPONENT_SELECTION","PART_INTERACTIONS","ENTITY_BINDING","ENTITY_REPLACEMENT","PERSISTENT_BINDING",
                         "DYNAMIC_ATTACHMENTS","VIEWER_APPEARANCE","HOSTED_MODELS","ANIMATION_SYNC","FOLIA","CPU_MOLANG","CPU_LAYERS","CPU_BONE_CONTROL","CPU_TRANSITION" -> true;
                    default -> false;
                });
                yield Set.copyOf(available);
            }
            case "supportsFolia","supportsStandalonePreview" -> false;
            case "clear" -> clear((Plugin)args[0]);
            case "submit" -> {
                for(var instance:instances) if(instance.handle==args[0])
                    yield instance.enqueue((Consumer<ModelDisplay>)Objects.requireNonNull(args[1]));
                yield CompletableFuture.failedFuture(new IllegalStateException("Display retired or owned by another runtime"));
            }
            case "placeNative","display","attach" -> open(method,args);
            default -> throw unsupported(method.getName());
        };
    }

    private static void requireOwner(Entity entity) {
        if(!Bukkit.isOwnedByCurrentRegion(entity))
            throw new IllegalStateException("Use the entity scheduler, or ModelCoreService.submit for a live display");
    }
    private static void requireAnchor(World world,int x,int z) {
        if(!Bukkit.isOwnedByCurrentRegion(world,x,z))
            throw new IllegalStateException("Use the anchor region scheduler, or ModelCoreService.submit for a live display");
    }
    private NativeDisplay open(Method method,Object[] args) throws Throwable {
        var owner=(Plugin)Objects.requireNonNull(args[0]);
        if(!owner.isEnabled()) throw new IllegalStateException("Owner disabled");
        var host=args[1] instanceof Entity e?e:null;
        if(host!=null) requireOwner(host);
        var at=host==null?(Location)args[1]:host.getLocation();
        var world=Objects.requireNonNull(at.getWorld());
        int x=at.getBlockX()>>4,z=at.getBlockZ()>>4;
        requireAnchor(world,x,z);
        var token=generation;
        if(token==null) throw new IllegalStateException("ModelCore deployment in progress");
        var snapshot=token.api;
        var id=(String)args[2];
        var mode=method.getName().equals("placeNative")?ModelDisplay.Renderer.NATIVE:(ModelDisplay.Renderer)args[3];
        int index=switch(mode) {
            case NATIVE -> snapshot.nativeIndex(id);
            case CATALOG -> snapshot.index(id);
            default -> throw unsupported(mode.name());
        };
        var rig=index<0?null:snapshot.build().rigs().get(snapshot.models().get(index).id());
        if(rig==null) throw unsupported("compiled Native motion required for "+id);
        var instance=new Instance(owner,host,world,x,z,rig.groups(),token);
        reserve(instance);
        try {
            instance.start(method,args);
            if(!instance.live() || !owner.isEnabled()) throw new IllegalStateException("Placement invalidated");
            return instance.handle;
        } catch(Throwable failure) {
            instance.finish();
            throw failure;
        }
    }
    // This monitor covers numeric reservations only. No API callback, scheduler
    // operation, world query or plugin method is invoked while it is held.
    private void reserve(Instance instance) {
        synchronized(charged) {
            int n=charged.getOrDefault(instance.owner,0);
            if(count+instance.size>total || n+instance.size>limit) throw new IllegalStateException("Native display budget exhausted");
            if(stopped || instance.generation!=generation) throw new IllegalStateException("Stale deployment");
            charged.put(instance.owner,n+instance.size);
            count+=instance.size;
            instances.add(instance);
        }
    }
    private void release(Instance instance) {
        synchronized(charged) {
            if(!instances.remove(instance)) return;
            int n=charged.get(instance.owner)-instance.size;
            if(n==0) charged.remove(instance.owner); else charged.put(instance.owner,n);
            count-=instance.size;
        }
    }
    int size() { synchronized(charged) { return count; } }
    Map<String,?> status() {
        int attached=0,waiting=0;
        for(var i:instances) {
            if(i.host!=null) attached++;
            waiting+=i.commands.size();
        }
        var viewer=audience.virtual.regionalStats();
        return Map.of("instances",instances.size(),"attached",attached,"parts",size(),"waiting",waiting,
            "connections",viewer.connections(),"ids",viewer.ids(),"rejected",rejected.sum()+viewer.rejected(),
            "resets",viewer.resets(),"failures",viewer.failures(),"retired",retired.sum());
    }
    private int clear(Plugin owner) {
        int removed=0;
        for(var instance:instances) if(instance.owner==owner && instance.stop()) removed+=instance.size;
        return removed;
    }
    @EventHandler public void disabled(PluginDisableEvent event) { clear(event.getPlugin()); }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void unload(ChunkUnloadEvent event) {
        int x=event.getChunk().getX(),z=event.getChunk().getZ();
        for(var i:instances)
            if(i.host==null && i.world==event.getWorld() && i.x==x && i.z==z) i.stop();
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void unload(WorldUnloadEvent event) {
        for(var i:instances) if(i.world==event.getWorld()) i.stop();
    }
    void sweep() {
        audience.virtual.reapConnections();
        for(var i:instances) if(i.ended) i.stop();
    }
    void publish(Runnable publish) {
        generation=null;
        for(var i:instances) i.stop();
        try { publish.run(); }
        finally { if(!stopped) generation=new Generation(api.current()); }
    }
    void close() {
        stopped=true;
        generation=null;
        for(var i:instances) i.stop();
        HandlerList.unregisterAll(this);
    }

    private record Work(Consumer<ModelDisplay> task,CompletableFuture<Void> result) {}
    // A retained API handle must not keep a retired deployment, world or player
    // reachable. While active, the instance index owns each producer strongly.
    private static final class Owned extends WeakReference<Instance> implements InvocationHandler {
        Owned(Instance instance) { super(instance); }
        @Override public Object invoke(Object self,Method method,Object[] args) throws Throwable {
            if(method.getDeclaringClass()==Object.class) return object(self,method,args);
            var instance=get();
            if(instance!=null && instance.live()) {
                instance.requireThread();
                if(instance.available()) return instance.invoke(instance.guards.get(this),method,args);
                instance.stop();
            }
            return switch(method.getName()) {
                case "isAlive","active" -> false;
                case "close","remove" -> null;
                default -> throw new IllegalStateException("Regional display retired");
            };
        }
    }
    private final class Instance {
        final Plugin owner;
        final Entity host;
        final World world;
        final int x,z,size;
        final Generation generation;
        final ArrayBlockingQueue<Work> commands=new ArrayBlockingQueue<>(64);
        final AtomicBoolean released=new AtomicBoolean();
        final Map<Owned,Object> guards=new WeakHashMap<>(); // accessed on the owning scheduler
        volatile boolean ended;
        volatile ScheduledTask scheduled;
        volatile PacketDisplays packets;
        volatile NativeDisplay handle;
        ExternalDisplays displays;
        NativeDisplay target;
        Instance(Plugin owner,Entity host,World world,int x,int z,int size,Generation generation) {
            this.owner=owner; this.host=host; this.world=world;
            this.x=x; this.z=z; this.size=size; this.generation=generation;
        }
        boolean live() { return !ended && !stopped && generation==RegionalRuntime.this.generation; }
        void requireThread() {
            if(host!=null) requireOwner(host);
            else requireAnchor(world,x,z);
        }
        boolean available() {
            // A synchronous caller may arrive in the destination world before
            // the next scheduled tick has retired the old instance.
            return live() && plugin.isEnabled() && owner.isEnabled() &&
                (host==null?world.isChunkLoaded(x,z):host.isValid() && host.getWorld()==world);
        }
        void start(Method method,Object[] args) throws Throwable {
            var build=generation.api.build();
            var local=new PackPublisher(plugin,transport.create(),audience);
            packets=local.virtual;
            packets.shareViewers(audience.virtual);
            local.metadata(build,generation.banks);
            displays=new ExternalDisplays(plugin,limit,local,true);
            displays.migrate(build.catalog(),generation.grouped);
            var service=new ModelCoreServiceImpl(generation.api,displays,local);
            target=(NativeDisplay)call(service,method,args);
            if(!target.virtual() || target.entityIds().size()!=size) throw unsupported("unexpected display count or transport");
            handle=guard(NativeDisplay.class,target);
            ScheduledTask task;
            try {
                task=host==null
                    ?plugin.getServer().getRegionScheduler().runAtFixedRate(plugin,world,x,z,ignored->tick(),1,1)
                    :host.getScheduler().runAtFixedRate(plugin,ignored->tick(),this::signal,1,1);
            } catch(RuntimeException | LinkageError failure) {
                rejected.increment();
                throw failure;
            }
            if(task==null) {
                rejected.increment();
                throw new IllegalStateException("Host scheduler rejected the display");
            }
            scheduled=task;
            if(!live()) task.cancel();
        }
        <T> T guard(Class<T> type,T target) {
            var handler=new Owned(this);
            guards.put(handler,target);
            return proxy(type,handler);
        }
        @SuppressWarnings("unchecked")
        Object invoke(Object receiver,Method method,Object[] args) throws Throwable {
            String name=method.getName();
            if(args!=null) for(int i=0;i<args.length;i++) {
                Object arg=args[i];
                if(arg instanceof Player viewer) requireOwner(viewer);
                if(arg instanceof Location at && (host!=null || at.getWorld()!=world
                        || at.getBlockX()>>4!=x || at.getBlockZ()>>4!=z)) throw unsupported("moving an anchor outside its chunk");
                if(receiver instanceof AnimationController && arg instanceof Consumer<?> listener)
                    args[i]=(Consumer<Object>)event->{
                        if(live() && plugin.isEnabled() && owner.isEnabled()) ((Consumer<Object>)listener).accept(event);
                    };
            }
            // A retired scheduler cannot guarantee delivery of a user callback.
            if(name.equals("onRetire")) throw unsupported("onRetire");
            if(name.equals("supports")) return args[0]==NativeDisplay.Representation.PARTS;
            if(name.equals("representation") && args.length>1 && args[1]!=NativeDisplay.Representation.PARTS)
                throw unsupported("per-viewer representation");
            Object value=call(receiver,method,args);
            if(value instanceof BonePoint point) return guard(BonePoint.class,point);
            if(value instanceof BoneSpring spring) return guard(BoneSpring.class,spring);
            if(name.equals("springs") && value instanceof Map<?,?> springs) {
                Map<String,BoneSpring> guarded=new LinkedHashMap<>();
                springs.forEach((key,spring)->guarded.put((String)key,guard(BoneSpring.class,(BoneSpring)spring)));
                return Map.copyOf(guarded);
            }
            if(value instanceof AnimationController controller) return guard(AnimationController.class,controller);
            if(value instanceof AnimationController.Handle playback) return guard(AnimationController.Handle.class,playback);
            if(value instanceof AnimationController.Subscription listener) return guard(AnimationController.Subscription.class,listener);
            if(receiver==target && (name.equals("remove") || name.equals("close"))) finish();
            return value;
        }
        CompletionStage<Void> enqueue(Consumer<ModelDisplay> command) {
            var result=new CompletableFuture<Void>();
            var work=new Work(command,result);
            if(!live() || !commands.offer(work)) {
                rejected.increment();
                result.completeExceptionally(new RejectedExecutionException("Regional display retired or command limit reached"));
            } else if(!live() && commands.remove(work)) result.cancel(false);
            return result;
        }
        void tick() {
            if(!live()) { stop(); return; }
            try {
                requireThread();
                if(!available()) {
                    // The entity may now belong to a different world. No calls back
                    // into the previous region are safe from the new scheduler.
                    stop();
                    return;
                }
                for(int i=commands.size();i>0 && live();i--) {
                    var work=commands.poll();
                    if(work==null) break;
                    if(!live()) { work.result.cancel(false); break; }
                    if(work.result.isCancelled()) continue;
                    try { work.task.accept(handle); work.result.complete(null); }
                    catch(RuntimeException | LinkageError error) { work.result.completeExceptionally(error); }
                }
                if(!live()) return;
                ModelCoreRuntime.tick(displays,null,packets);
                if(!target.isAlive()) finish();
            } catch(RuntimeException | LinkageError error) {
                plugin.getLogger().warning("Regional display stopped: "+error);
                stop();
            }
        }
        // Entity retirement may run inside scheduler internals. Only invalidate
        // the token and the viewer interest. Global maintenance releases the slot.
        void signal() {
            ended=true;
            var queue=packets;
            if(queue!=null) queue.signalRetired();
        }
        boolean stop() {
            signal();
            if(!released.compareAndSet(false,true)) return false;
            var queue=packets;
            if(queue!=null) queue.revokeProducer();
            release(this);
            retired.increment();
            var task=scheduled;
            if(task!=null) task.cancel();
            Work work;
            while((work=commands.poll())!=null) work.result.cancel(false);
            return true;
        }
        void finish() {
            stop();
            if(displays!=null) displays.clearAll();
            if(packets!=null) packets.close();
        }
    }
}

package lab.modelcore;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import lab.modelcore.api.ModelResources;
import lab.modelcore.api.ModelResources.*;
import lab.modelcore.pack.ResourceProject;
import org.bukkit.event.*;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/** Main-thread ownership of declarations. A build gets an immutable list of disk inputs. */
final class SourceRegistry implements Listener,AutoCloseable {
    private final Plugin engine;
    private final BooleanSupplier busy;
    private final Runnable build;
    private final Consumer<Set<String>> withdraw;
    private final Map<String,Handle> handles=new LinkedHashMap<>();
    private long revision;
    private boolean closed;
    private BukkitTask queued;

    SourceRegistry(Plugin engine,BooleanSupplier busy,Runnable build,Consumer<Set<String>> withdraw) {
        this.engine=engine;
        this.busy=busy;
        this.build=build;
        this.withdraw=withdraw;
    }
    static Path location(Plugin owner,Source source) {
        if(source.kind()==Kind.DIRECTORY) return owner.getDataFolder().toPath().toAbsolutePath().normalize();
        try {
            var code=owner.getClass().getProtectionDomain().getCodeSource();
            if(code!=null && "file".equals(code.getLocation().getProtocol()))
                return Path.of(code.getLocation().toURI()).toAbsolutePath().normalize();
        } catch(URISyntaxException e) { throw new IllegalArgumentException("Invalid plugin JAR path",e); }
        throw new IllegalArgumentException("Expected a plugin JAR for "+owner.getName());
    }
    ModelResources register(Plugin owner,Source source) {
        ExternalDisplays.requireMain();
        if(closed || !owner.isEnabled()) throw new IllegalStateException("Inactive source owner or registry");
        var input=new ResourceProject.Input(source.namespace(),location(owner,source),source.kind()==Kind.JAR,
            source.root(),source.dependencies());
        var old=handles.get(source.namespace());
        if(old!=null) {
            if(old.owner==owner && old.source.equals(source) && old.input.equals(input)) return old;
            if(!source.replace()) throw new IllegalArgumentException("Namespace "+source.namespace()
                +" is owned by "+old.owner.getName()+" at "+old.input.container()+"!/"+old.source.root()
                +", requested by "+owner.getName()+" at "+input.container()+"!/"+source.root());
        }
        var next=new Handle(owner,source,input);
        if(handles.isEmpty()) engine.getServer().getPluginManager().registerEvents(this,engine);
        handles.put(source.namespace(),next);
        revision++;
        if(old!=null) retire(old);
        return next;
    }
    private final class Handle implements ModelResources {
        final Plugin owner;
        final Source source;
        final ResourceProject.Input input;
        volatile State state=new State(Phase.PENDING,"",Set.of(),"");
        volatile Map<String,String> docs=Map.of();
        Handle(Plugin owner,Source source,ResourceProject.Input input) {
            this.owner=owner;
            this.source=source;
            this.input=input;
        }
        @Override public Plugin owner() { return owner; }
        @Override public Source source() { return source; }
        @Override public State state() { return state; }
        @Override public Optional<String> document(String path) { return Optional.ofNullable(docs.get(path)); }
        @Override public void requestBuild() {
            ExternalDisplays.requireMain();
            if(closed || !owner.isEnabled() || handles.get(source.namespace())!=this)
                throw new IllegalStateException("Retired source "+source.namespace());
            queue(1);
        }
        @Override public void close() {
            ExternalDisplays.requireMain();
            if(!handles.remove(source.namespace(),this)) return;
            revision++;
            if(handles.isEmpty()) stopListening();
            retire(this);
        }
    }
    private void retire(Handle handle) {
        var retiring=new LinkedHashSet<String>();
        retiring.add(handle.source.namespace());
        // Withdraw dependants too. Removing a parent does not retire other plugins.
        boolean changed;
        do {
            changed=false;
            for(var child:handles.values()) if(!Collections.disjoint(child.source.dependencies(),retiring))
                changed|=retiring.add(child.source.namespace());
        } while(changed);
        var keys=new HashSet<>(handle.state.models());
        handle.state=new State(Phase.RETIRED,"",Set.of(),"");
        handle.docs=Map.of();
        for(var id:retiring) {
            var other=handles.get(id);
            if(other!=null) {
                keys.addAll(other.state.models());
                other.docs=Map.of();
                other.state=new State(Phase.PENDING,"",Set.of(),"Source changed: "+handle.source.namespace());
            }
        }
        if(!keys.isEmpty()) withdraw.accept(Set.copyOf(keys));
    }
    private void queue(int delay) {
        if(queued==null) queued=engine.getServer().getScheduler().runTaskLater(engine,()->{
            queued=null;
            if(closed || handles.isEmpty()) return;
            if(busy.getAsBoolean()) queue(5);
            else build.run();
        },delay);
    }
    @EventHandler public void disabled(PluginDisableEvent event) {
        for(var h:List.copyOf(handles.values())) if(h.owner==event.getPlugin()) h.close();
    }
    private void stopListening() {
        if(queued!=null) { queued.cancel(); queued=null; }
        HandlerList.unregisterAll(this);
    }
    @Override public void close() {
        closed=true;
        for(var h:List.copyOf(handles.values())) h.close();
    }

    List<ResourceProject.Input> inputs() { return handles.values().stream().map(h->h.input).toList(); }
    final class Batch {
        final long generation=revision;
        final List<ResourceProject.Input> files=inputs();
        final boolean publication;
        volatile Map<String,ResourceProject.Content> content=Map.of();
        boolean installed;
        Batch(boolean publication) {
            this.publication=publication;
            if(publication) {
                if(queued!=null) { queued.cancel(); queued=null; }
                phase(Phase.VALIDATING,"");
            }
        }
        boolean current() {
            return !closed && revision==generation && handles.values().stream().allMatch(h->h.owner.isEnabled());
        }
        void phase(Phase phase,String problem) {
            if(!publication || !current()) return;
            for(var h:handles.values()) h.state=new State(phase,h.state.resourceVersion(),h.state.models(),problem);
        }
        void compiled(Map<String,ResourceProject.Content> result) {
            content=result;
            if(publication) RuntimeThreads.global(engine,()->{ if(!installed) phase(Phase.COMPILING,""); });
        }
        void publish(String version) {
            if(!publication || !current()) return;
            installed=true;
            for(var h:handles.values()) {
                var c=content.get(h.source.namespace());
                h.docs=c.documents();
                h.state=new State(Phase.PUBLISHED,version,c.keys(),"");
            }
        }
        void finish(String problem) {
            if(installed || !publication) return;
            installed=true;
            if(!current()) {
                for(var h:handles.values()) if(h.state.phase()==Phase.COMPILING || h.state.phase()==Phase.VALIDATING)
                    h.state=new State(Phase.PENDING,h.state.resourceVersion(),h.state.models(),"Registration changed");
                return;
            }
            phase(Phase.FAILED,problem==null?"Publication cancelled":problem);
        }
    }
    Batch batch(boolean publication) { return new Batch(publication); }
}

package lab.modelcore.ce;

import java.util.*;
import lab.modelcore.FurnitureRuntime;
import net.momirealms.craftengine.core.plugin.CraftEngine;
import net.momirealms.craftengine.core.plugin.compatibility.PluginTask;

/** Entered only from onLoad when CraftEngine is present. CE has no public unregister
 * for these keys. Its retained factories reference only an invalidatable delegate. */
public final class CraftFurniture {
    static final String PLUGIN="ModelCore";
    private volatile FurnitureRuntime runtime;
    private final String version;
    private final boolean provider,elements;
    private boolean registered;

    CraftFurniture(FurnitureRuntime runtime,String version,boolean provider,boolean elements) {
        this.runtime=runtime;
        this.version=version;
        this.provider=provider;
        this.elements=elements;
    }
    public static Runnable register(FurnitureRuntime runtime,String version,boolean provider,boolean elements) {
        var bridge=new CraftFurniture(runtime,version,provider,elements);
        if(!provider && !elements) return bridge::close;
        try {
            var tasks=CraftEngine.instance().beforeEnableTaskRegistry();
            if(Arrays.asList(tasks.getExecutionOrder().split(" -> ")).contains(PLUGIN))
                throw new IllegalStateException("Pre-enable task already registered for "+PLUGIN);
            tasks.registerTask(PluginTask.create(bridge::enable,PLUGIN));
        } catch(NoSuchMethodError | NoClassDefFoundError unavailable) {
            runtime.warning("CraftEngine "+version+" has no pre-enable registry, attempting early registration: "+unavailable);
            bridge.enable();
        }
        return bridge::close;
    }
    synchronized void enable() {
        if(runtime==null || registered) return;
        registered=true;
        if(provider) hook("ModelProvider",()->CraftModels.register(this,CraftEngine.instance().compatibilityManager()));
        if(elements) hook("modelcore:model",()->CraftElements.register(this));
    }
    private void hook(String name,Runnable task) {
        String label="CraftEngine "+version+" "+name;
        try { task.run(); runtime.report(label+" registered"); }
        catch(LinkageError | RuntimeException e) {
            runtime.warning(label+" unavailable, check the API version or duplicate keys and restart: "+e);
        }
    }
    void submit(FurnitureRuntime.Target target) {
        var sink=runtime;
        if(sink!=null) sink.submit(target);
    }
    boolean open() { var sink=runtime; return sink!=null && sink.open(); }
    synchronized void close() { runtime=null; }
}

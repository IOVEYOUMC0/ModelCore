package example;

import java.util.*;
import lab.modelcore.api.*;
import org.bukkit.entity.Player;

/** Paper main thread, one instance per owner session. Call close on menu close,
 * player departure, resource replacement or consumer disable. */
public final class SceneControls implements AutoCloseable {
    private final Components.Layers layers=new Components.Layers();
    private final ModelCoreService api;
    private final Player player;
    private MenuPreview menu;

    public SceneControls(ModelCoreService api,Player player,MenuPreview handle) {
        this.api=api;
        this.player=player;
        this.menu=handle;
    }

    public Components.Layers.Handle add(boolean shared,int priority,Components.Query query,
                                        Components.Style requested,boolean compatible) {
        var page=menu.page();
        String id=page.appearance().model().isEmpty()?page.modelId():page.appearance().model();
        var decision=api.sceneCapabilities(id,SceneCapabilities.Target.MENU,api.packState(player),compatible,requested);
        decision.requireExact();
        var effect=new Components.Highlight(query,requested,Components.Color.CYAN,true);
        var handle=layers.put(shared?null:player.getUniqueId(),priority,effect);
        try {
            redraw();
            return handle;
        } catch(RuntimeException failure) {
            handle.close();
            throw failure;
        }
    }

    public Components.Style remove(Components.Layers.Handle handle) {
        handle.close();
        return redraw();
    }

    private Components.Style redraw() {
        var next=menu.page().highlight(layers.effective(player.getUniqueId()).orElse(null));
        menu=menu.update(next).orElseThrow(()->new IllegalStateException("Preview closed or access denied"));
        return menu.render().actualStyle();
    }

    /** A single connection-wide policy. The caller coordinates ownership across plugins. */
    public static void observe(ModelCoreService api,Player viewer,NativeDisplay focus) {
        UUID id=focus.entityIds(viewer).getFirst();
        api.viewerBudget(viewer,new ViewerBudget(ViewerBudget.Mode.OBSERVE,20,50,4,20,
            Map.of(id,5),Set.of(id)));
    }

    public static Optional<ViewerBudget.Report> finishObservation(ModelCoreService api,Player viewer) {
        var report=api.viewerBudget(viewer);
        if(viewer.isOnline()) api.viewerBudget(viewer,ViewerBudget.OFF);
        return report;
    }

    @Override public void close() {
        layers.close();
        menu.close();
    }
}

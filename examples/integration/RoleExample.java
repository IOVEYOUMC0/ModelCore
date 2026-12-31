package example;

import lab.modelcore.api.*;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.function.Consumer;

/** Paper main thread. The caller owns the host, the display and any authoritative game state. */
public final class RoleExample {
    private RoleExample() {}

    public static ModelRole require(ModelCoreService api,String id) {
        var role=api.role(id).orElseThrow();
        if(!role.ready()) throw new IllegalArgumentException(id+" "+role.issues());
        return role;
    }

    public static PartInteractions.Binding clicks(ModelCoreService api,Plugin owner,Entity host,
            NativeDisplay display,Consumer<PartHit> onHit) {
        var role=require(api,display.modelId());
        return api.partInteractions().orElseThrow().bind(owner,host,display,role.regions(),4,
            (viewer,part)->viewer.hasPermission("example.use."+part),onHit);
    }

    /** Keep one task per logical operation, even across skin changes or late viewers.
     * This example deliberately chooses the caller's clock as the only trigger. */
    public static final class Operation {
        private final double cue;
        private boolean consumed;
        public Operation(ModelRole role,String action) {
            cue=role.actions().get(action).cuePhase().orElseThrow();
        }
        public void show(ModelRole role,NativeDisplay target,String action,double progress,ItemStack tool) {
            var clip=role.actions().get(action);
            role.attach(target,"main_hand",tool);
            role.play(target,action,false).orElseThrow().seek(clip.seconds()*progress);
        }
        public boolean advance(double progress) {
            if(consumed || !(progress>=cue && progress<=1)) return false;
            consumed=true;
            return true;
        }
    }

    public static final class Machine implements AutoCloseable {
        private final ModelParameters values;
        private final ModelParameters.Projection projection;
        public Machine(ModelRole role,NativeDisplay display) {
            values=role.parametersState();
            projection=values.project(display);
        }
        public Map<String,String> update(double progress,boolean open,ItemStack contents) {
            values.set("progress",progress).set("lid_open",open).item("contents",contents);
            return projection.apply();
        }
        public MenuPreview.Page page() {
            var frame=values.frame();
            return new MenuPreview.Page(frame.modelId()).frame(frame).camera(MenuPreview.Camera.PRODUCT);
        }
        @Override public void close() { projection.close(); }
    }
}

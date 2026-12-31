package lab.modelcore.api;

import java.util.*;
import org.bukkit.inventory.ItemStack;

/** One immutable mapping against a deployed catalog. Reacquire on pack or template reload.
 * Slots and regions are in the logical Native skeleton, even when a viewer uses a cheaper representation. */
public record ModelRole(String modelId,String physicalId,String role,boolean ready,boolean runtime,
                        Map<String,Slot> slots,Map<String,Action> actions,List<PartRegion> regions,
                        Map<String,Parameter> parameters,List<String> issues) {
    public record Slot(String node,ModelAttachment.Placement placement) {}
    /** A cue is in clip seconds, never an instruction to mutate gameplay. An absent cue is empty. */
    public record Action(String clip,int index,double seconds,String marker,OptionalDouble cue,boolean fallback) {
        public OptionalDouble cuePhase() {
            return cue.isPresent() && seconds>0?OptionalDouble.of(cue.getAsDouble()/seconds):OptionalDouble.empty();
        }
    }
    public enum Type { PROGRESS, BOOLEAN, ITEM, VISIBILITY }
    public record Parameter(Type type,String target,String layer,int priority,boolean menu) {}
    public ModelRole {
        slots=Map.copyOf(slots);
        actions=Map.copyOf(actions);
        regions=List.copyOf(regions);
        parameters=Map.copyOf(parameters);
        issues=List.copyOf(issues);
    }
    void check(ModelDisplay display) {
        if(!ready) throw new IllegalStateException("Disabled role "+role+" for "+modelId+": "+issues);
        if(!display.modelId().equals(physicalId) && !display.modelId().equals(modelId))
            throw new IllegalArgumentException("Role resolved for "+modelId+", got "+display.modelId());
    }
    public ModelAttachment attach(NativeDisplay display,String slot,ItemStack item) {
        check(display);
        var point=slots.get(slot);
        if(point==null) throw new IllegalArgumentException("Unavailable slot "+slot);
        return display.attachItem(slot,point.node(),item,point.placement());
    }
    /** Play a semantic action. A runtime layer can opt into real authored events.
     * Legacy playback follows the catalog mode and does not synthesize markers. */
    public Optional<AnimationController.Handle> play(ModelDisplay display,String action,boolean events) {
        check(display);
        var choice=actions.get(action);
        if(choice==null) throw new IllegalArgumentException("Unavailable action "+action);
        if(runtime && display instanceof NativeDisplay) {
            var track=new AnimationController.Track("modelcore:role",choice.clip(),AnimationController.Loop.ONCE,
                AnimationController.Blend.OVERRIDE,1,"",1,1,0,events);
            return Optional.of(display.controller().play(track));
        }
        display.playAnimation(choice.clip());
        return Optional.empty();
    }
    public ModelParameters parametersState() { return new ModelParameters(this); }
}

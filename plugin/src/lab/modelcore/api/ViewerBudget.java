package lab.modelcore.api;

import java.util.*;

/** Optional policy for one Paper connection. Limits count Display parts, never gameplay entities.
 * Priorities and protected targets are keyed by the first UUID in display.entityIds(viewer). */
public record ViewerBudget(Mode mode,int fullParts,int visibleParts,int maxChanges,int residenceTicks,
                           Map<UUID,Integer> priority,Set<UUID> interacting) {
    public enum Mode { OFF, OBSERVE, APPLY }
    public static final ViewerBudget OFF=new ViewerBudget(Mode.OFF,0,0,1,0,Map.of(),Set.of());
    public ViewerBudget {
        Objects.requireNonNull(mode);
        if(fullParts<0 || visibleParts<fullParts || visibleParts>1000000 || maxChanges<1 || maxChanges>4096 ||
            residenceTicks<0 || residenceTicks>1200 || priority.size()>4096 || interacting.size()>4096)
            throw new IllegalArgumentException("Invalid viewer budget");
        priority=Map.copyOf(priority);
        interacting=Set.copyOf(interacting);
    }
    /** Groups and parts are distinct. Overages include a protected group or residents draining after a change. */
    public record Report(Mode mode,int eligibleParts,int renderedParts,int full,int reduced,int held,int hidden,
                         int switches,long messages,long estimatedBytes,int protectedParts,int overBudgetParts,int extraSwitches) {
        public Report(Mode mode,int eligibleParts,int renderedParts,int full,int reduced,int held,int hidden,
                      int switches,long messages,long estimatedBytes) {
            this(mode,eligibleParts,renderedParts,full,reduced,held,hidden,switches,messages,estimatedBytes,0,0,0);
        }
    }
}

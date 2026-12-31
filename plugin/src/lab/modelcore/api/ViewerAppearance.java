package lab.modelcore.api;

import java.util.*;

/**
 * A visual-only layer on one Paper connection. Empty strings, empty collections and
 * a null representation inherit the next lower value. Fields merge independently,
 * higher priority first and newest write first on ties. Node rules are applied in
 * list order within a layer. No rule can widen the model's audience.
 * A different action samples the base phase, without starting an event player.
 */
public record ViewerAppearance(String model,String animation,NativeDisplay.Representation representation,
                               List<Visibility> nodes,Map<String,Boolean> attachments,BoneConstraints constraints) {
    /** Original API constructor. A null constraints field inherits the lower priority plan. */
    public ViewerAppearance(String model,String animation,NativeDisplay.Representation representation,
                            List<Visibility> nodes,Map<String,Boolean> attachments) {
        this(model,animation,representation,nodes,attachments,null);
    }
    /** One local visual constraint plan. Higher priority replaces the entire inherited plan. */
    public static ViewerAppearance pose(BoneConstraints constraints) {
        return new ViewerAppearance("","",null,List.of(),Map.of(),Objects.requireNonNull(constraints));
    }
    public record Visibility(String node,boolean subtree,boolean visible) {
        public Visibility {
            if(node==null || node.isBlank()) throw new IllegalArgumentException("Missing node");
        }
    }
    public ViewerAppearance {
        if(model==null || animation==null || model.length()>256 || animation.length()>256 ||
                nodes.size()>128 || attachments.size()>128)
            throw new IllegalArgumentException("Invalid appearance");
        nodes=List.copyOf(nodes);
        attachments=Map.copyOf(attachments);
    }
    public static ViewerAppearance action(String name) {
        return new ViewerAppearance("",name,null,List.of(),Map.of());
    }
    public static ViewerAppearance attachment(String slot,boolean visible) {
        return new ViewerAppearance("","",null,List.of(),Map.of(slot,visible));
    }
    /** Effective rendered selection. Hidden node keys are canonical. This describes
     * the server-side target, independent of network latency and interpolation. */
    public record State(String model,String animation,double phase,NativeDisplay.Representation representation,
                        Set<String> hiddenNodes,Map<String,Boolean> attachments) {
        public State {
            hiddenNodes=Set.copyOf(hiddenNodes);
            attachments=Map.copyOf(attachments);
        }
    }
    /** A capability held only by the installer. No public bulk removal by viewer.
     * Operations require the Paper primary thread. Close is idempotent. */
    public interface Handle extends AutoCloseable {
        boolean active();
        ViewerAppearance value();
        void update(ViewerAppearance value,int priority);
        @Override void close();
    }
}

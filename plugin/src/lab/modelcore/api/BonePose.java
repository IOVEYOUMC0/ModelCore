package lab.modelcore.api;

import java.util.List;

/**
 * Immutable logical sample. World is in blocks, model and local in author pixels.
 * Matrices are row-major 3x4. Their last column gives the pivot or locator position.
 * Local maps from this node's pivot into its parent's pivot frame.
 * The client may still be interpolating to a different target.
 */
public record BonePose(BoneNode node,int clip,double phase,List<Double> local,List<Double> model,List<Double> world) {
    public BonePose {
        local=List.copyOf(local);
        model=List.copyOf(model);
        world=List.copyOf(world);
    }
    public double x() { return world.get(3); }
    public double y() { return world.get(7); }
    public double z() { return world.get(11); }
}

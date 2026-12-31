package lab.modelcore.api;

import java.util.Objects;

/**
 * A right-click region. A nonempty node uses the Native bone or locator's local
 * axes in author pixels. The empty string explicitly chooses the display root
 * in local blocks, before display scaling. It never follows an animated bone.
 */
public sealed interface PartRegion permits PartRegion.Box, PartRegion.Sphere {
    String id();
    String node();

    static Box box(String id, String node, BoneBox bounds) { return new Box(id, node, bounds); }
    static Sphere sphere(String id, String node, double x, double y, double z, double radius) {
        return new Sphere(id, node, x, y, z, radius);
    }

    private static void validate(String id, String node) {
        if (id == null || id.isBlank() || id.length() > 128 || node == null || !node.isEmpty() && node.isBlank())
            throw new IllegalArgumentException("Expected a part ID and a node name or an empty root selector");
    }

    record Box(String id, String node, BoneBox bounds) implements PartRegion {
        public Box {
            validate(id, node);
            Objects.requireNonNull(bounds);
        }
    }

    record Sphere(String id, String node, double x, double y, double z, double radius) implements PartRegion {
        public Sphere {
            validate(id, node);
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Double.isFinite(radius) || !(radius > 0))
                throw new IllegalArgumentException("Expected a finite sphere with positive radius");
        }
    }
}

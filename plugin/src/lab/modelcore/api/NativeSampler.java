package lab.modelcore.api;

import java.util.List;

/** Immutable item definitions and logical poses for packet-driven renderers. No entities or scheduler. */
public interface NativeSampler {
    record Part(String itemModel,List<Integer> cubes) {
        public Part { cubes=List.copyOf(cubes); }
    }
    String version();
    /** Vanilla item_display context required by this snapshot's parts, lowercase as in entity NBT. */
    default String itemDisplayContext() { return "none"; }
    List<Part> parts();
    /** Read-only discovery of exported controls, their ancestors and locators in this snapshot. */
    default List<BoneNode> boneNodes() { return List.of(); }
    /** A reusable, independent cursor for exported bones/locators. No server, packets,
     * controller history, spring simulation or events. Do not share a cursor across threads.
     * Select a physical clip and normalized phase (seconds / clip duration, 0..1).
     * The explicit root maps display-local blocks to world blocks, row-major 3x4.
     * The compiler origin and author-pixel conversion are applied exactly once internally. */
    interface Bones {
        void sample(int clip,double phase,double[] root);
        BonePoint point(String name);
    }
    default Bones bones() {
        throw new UnsupportedOperationException("Recompile with runtime_bones, runtime_locators or runtime_animation");
    }
    boolean changes(int clip,int part);
    /** Writes local translation in blocks, xyzw quaternion and xyz scale to ten caller-owned floats. */
    void sample(int clip,int part,double phase,float[] destination);
}

package lab.modelcore.api;

import java.util.List;

/** Immutable item definitions and logical poses for packet-driven renderers. No entities or scheduler. */
public interface NativeSampler {
    record Part(String itemModel,List<Integer> cubes) {
        public Part { cubes=List.copyOf(cubes); }
    }
    String version();
    List<Part> parts();
    boolean changes(int clip,int part);
    /** Writes local translation in blocks, xyzw quaternion and xyz scale to ten caller-owned floats. */
    void sample(int clip,int part,double phase,float[] destination);
}

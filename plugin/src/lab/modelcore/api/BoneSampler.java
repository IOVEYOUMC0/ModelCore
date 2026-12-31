package lab.modelcore.api;

import java.util.List;

/**
 * Immutable, shareable source animation for the requested bones and locators of one physical model.
 * Prepare once per selection and share it across displays. No player, source files or images are needed
 * for sampling. Separate frames may be used concurrently.
 */
public interface BoneSampler {
    String modelId();
    /** Source fingerprint including options, dependencies, compiler and target. */
    String version();
    /** The selectors in request order. All node indexes below refer to this list. */
    List<String> nodes();
    /** Number of distinct bones evaluated, including ancestors. */
    int activeBones();
    /** Duration in author seconds, before playback period quantization. */
    double seconds(int clip);
    Frame frame();

    /** Canonical Molang inputs and their source classes. Overrides affect server samples only. */
    default java.util.Map<String,String> inputs(int clip) { return java.util.Map.of(); }
    /** Primary action only. Payloads are inert JSON, never commands. Times are in author seconds. */
    default List<AnimationTimeline.Marker> events(int clip) { return List.of(); }

    @FunctionalInterface
    interface Queries {
        java.util.OptionalDouble resolve(String name,List<Object> arguments,double seconds,double life);
    }
    /** Higher priority runs later. An empty mask covers all channels. Other masks use selected bone indexes. */
    record Layer(int clip,double phase,int priority,double weight,java.util.Set<Integer> mask) {
        public Layer {
            mask=java.util.Set.copyOf(mask);
            if(clip<0 || !(phase>=0 && phase<=1 && weight>=0 && weight<=1)) throw new IllegalArgumentException("layer");
        }
    }
    /** Additive Euler degrees and pixel displacement, multiplicative scale and optional local visibility. */
    record Adjustment(int node,double rx,double ry,double rz,double x,double y,double z,
                      double sx,double sy,double sz,Boolean visible) {
        public Adjustment {
            if(node<0 || !Double.isFinite(rx+ry+rz+x+y+z+sx+sy+sz)) throw new IllegalArgumentException("adjustment");
        }
        public static Adjustment visibility(int node,boolean value) {
            return new Adjustment(node,0,0,0,0,0,0,1,1,1,value);
        }
    }
    /** Construct once when possible. Weight and phase are explicit so plugins can implement their own fades. */
    record Mix(List<Layer> layers,List<Adjustment> adjustments,Queries queries) {
        public Mix {
            if(layers.size()>32 || adjustments.size()>128) throw new IllegalArgumentException("mix size");
            layers=layers.stream().sorted(java.util.Comparator.comparingInt(Layer::priority)).toList();
            adjustments=List.copyOf(adjustments);
        }
    }

    /** Reusable single-thread scratch space. Read only after a successful sample.
     * All node-local offsets and boxes use author pixels. */
    interface Frame {
        /** Evaluate in author pixels, inclusive of the final key at phase 1. May run off-thread. */
        void sample(int clip,double phase);
        /** Local CPU composition for attachments, hitboxes and plugin-owned renderers. Does not mutate a carrier. */
        default void sample(int clip,double phase,Mix mix) { throw new UnsupportedOperationException(); }
        /** Full local crossfade including unkeyed channels, then overlays. Rotation uses
         * the shortest quaternion arc. clip() and phase() reflect the target. CPU only. */
        default void transition(int previous,double from,int target,double to,double weight,Mix mix) {
            throw new UnsupportedOperationException();
        }
        int clip();
        double phase();
        /** True after ModelDisplay.sampleBones, false after sample. */
        boolean worldSpace();
        /** Inherited animation visibility, independent of per-viewer tracking. */
        boolean visible(int node);
        /** Copy a row-major 3x4 affine matrix into 12 consecutive doubles. */
        void matrix(int node,double[] dst,int offset);
        /** Write a transformed node-local point to three doubles. Use (0,0,0) for the pivot or locator. */
        void point(int node,double x,double y,double z,double[] dst,int offset);
        /** Ray and range in the sampled space. Returns distance in that space or positive infinity
         * for a hidden node, singular pose or miss. Does not check world occlusion or apply damage. */
        double intersect(int node,BoneBox box,double ox,double oy,double oz,
                         double dx,double dy,double dz,double maxDistance);
    }
}

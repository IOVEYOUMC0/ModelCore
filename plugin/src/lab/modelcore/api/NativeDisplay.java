package lab.modelcore.api;

import java.util.List;
import java.util.UUID;
import org.bukkit.entity.Player;

/** A non-persistent group of vanilla items. All methods require the primary thread.
 * Unchanged resources survive catalog reloads. Changed resources retire the whole group. */
public interface NativeDisplay extends ModelDisplay {
    /** Owner thread. Checks the live rig and transport without changing the display. */
    default RuntimeSupport runtimeSupport(ModelCoreService.Feature feature) {
        return RuntimeSupport.unsupported("Runtime extension discovery unavailable");
    }
    /** Strict current-action preflight. Does not switch representations or reserve
     * parts. APPROXIMATE allows callers to opt into a baked, quantized result.
     * Use AnimationSync.inspect for the exact step of a proposed binding. */
    default RuntimeSupport runtimeSupport(ModelCoreService.Feature feature,Representation representation) {
        java.util.Objects.requireNonNull(representation);
        var logical=runtimeSupport(feature);
        boolean fixed=feature==ModelCoreService.Feature.PART_INTERACTIONS &&
            logical.status()==RuntimeSupport.Status.APPROXIMATE;
        if(representation==Representation.PARTS || !logical.supported() && !fixed) return logical;
        if(!supports(representation)) return new RuntimeSupport(RuntimeSupport.Status.MISSING_RESOURCE,
            representation.name(),"No usable "+representation+" for the current clip and transport");
        if(fixed) return new RuntimeSupport(logical.status(),representation.name(),logical.detail());
        if(feature==ModelCoreService.Feature.BONE_POINTS || feature==ModelCoreService.Feature.PART_INTERACTIONS) return new RuntimeSupport(
            RuntimeSupport.Status.APPROXIMATE,representation.name(),"Logical Native pose excludes client interpolation and baking");
        if(feature==ModelCoreService.Feature.ANIMATION_SYNC && representation==Representation.FRAMES)
            return new RuntimeSupport(RuntimeSupport.Status.APPROXIMATE,"FRAMES","Discrete loop frames only");
        return new RuntimeSupport(RuntimeSupport.Status.REQUIRES_NATIVE,"Native PARTS",
            "Use the real-time PARTS representation for "+feature);
    }
    /** Main thread only. Empty if the compiled Native rig has no runtime nodes. */
    default List<BoneNode> boneNodes() { return List.of(); }
    /** Immutable snapshot keyed by canonical node key. */
    default java.util.Map<String,BoneOverride> boneOverrides() { return java.util.Map.of(); }
    /** Validate the entire batch, then update the named nodes. Other nodes retain their changes.
     * Active overrides temporarily route every viewer to PARTS, preserving their preferences. */
    default void setBoneOverrides(java.util.Map<String,BoneOverride> changes) {
        throw new UnsupportedOperationException("Native runtime bone control unavailable");
    }
    default void setBoneOverride(String node,BoneOverride change) {
        setBoneOverrides(java.util.Map.of(node,change));
    }
    /** Resume the authored local pose at the current logical phase. */
    default void clearBoneOverride(String node) {
        throw new UnsupportedOperationException("Native runtime bone control unavailable");
    }
    default void clearBoneOverrides() {
        throw new UnsupportedOperationException("Native runtime bone control unavailable");
    }
    /** Set this display's immutable local constraint recipe. Call with NONE to
     * resume current animation and manual controls. Requires exported bone points. */
    default void constraints(BoneConstraints value) {
        throw new UnsupportedOperationException("Native constraints unavailable");
    }
    /** Read a node by canonical key, stable ID or unambiguous exported name. */
    default BonePose bonePose(String node) {
        throw new UnsupportedOperationException("Native runtime bone queries unavailable");
    }
    /** Resolve once by key, unambiguous name, ID or absolute path. Missing and ambiguous
     * names throw IllegalArgumentException. Recompile with runtime_bones/runtime_locators
     * or runtime_animation if no logical skeleton was exported. */
    default BonePoint point(String node) {
        throw new UnsupportedOperationException("Native runtime nodes unavailable");
    }
    /** Install or replace the spring on a writable bone. Owned by this display. */
    default BoneSpring spring(String node,BoneSpring.Settings settings) {
        throw new UnsupportedOperationException("Bone springs unavailable");
    }
    /** Includes defaults declared by the model. Keys are canonical node keys. */
    default java.util.Map<String,BoneSpring> springs() { return java.util.Map.of(); }
    /** Paper packet transport only. Slots are local to this display. The model and
     * any borrowed descendants must belong to the exact same plugin and world.
     * Changes take effect by the next display batch. */
    default ModelAttachment attachItem(String slot,String node,org.bukkit.inventory.ItemStack item,
                                       ModelAttachment.Placement placement) {
        throw new UnsupportedOperationException("Dynamic attachments unavailable");
    }
    default ModelAttachment attachModel(String slot,String node,NativeDisplay child,
                                        ModelAttachment.Ownership ownership,ModelAttachment.Placement placement) {
        throw new UnsupportedOperationException("Dynamic attachments unavailable");
    }
    default java.util.Map<String,ModelAttachment> attachments() { return java.util.Map.of(); }
    /** Paper packet transport. Installs one owner's removable layer. Unknown models,
     * actions, inseparable geometry or unavailable explicit representations fail
     * before rerouting the viewer. The connection's ordinary preferences are retained. */
    default ViewerAppearance.Handle appearance(org.bukkit.plugin.Plugin owner,Player viewer,
                                                int priority,ViewerAppearance value) {
        throw new UnsupportedOperationException("Viewer appearances unavailable");
    }
    default ViewerAppearance.State appearance(Player viewer) {
        throw new UnsupportedOperationException("Viewer appearances unavailable");
    }
    /** Effective viewer target. The single-argument bonePose always remains logical. */
    default BonePose bonePose(Player viewer,String node) { return bonePose(node); }
    String modelId();
    /** Stable client entity UUIDs for each part. Virtual parts have no Bukkit Entity. */
    List<UUID> entityIds();
    /** True if ModelCore sends the group directly to viewers. */
    default boolean virtual() { return false; }
    /** PARTS is always the default. FRAMES and RAY require packet transport and compiled assets. */
    enum Representation { PARTS, FRAMES, RAY }
    /** Whether this representation can be requested for the current clip and transport.
     * Active controls may temporarily force PARTS. Use runtimeSupport(feature, kind)
     * or AnimationSync.inspect for a specific operation and representation(viewer)
     * for the current result. No shader-pack detection is attempted. */
    default boolean supports(Representation kind) { return kind == Representation.PARTS; }
    /** Explicit per-connection preference. The first viewer of an alternative reserves one extra
     * virtual part. An unsupported action temporarily uses PARTS until a compatible loop resumes.
     * Throws if unavailable or over quota, leaving the previous preference in place. */
    default void representation(Player viewer, Representation kind) {
        throw new UnsupportedOperationException("Per-viewer representations unavailable");
    }
    /** User preference before an action or a bone override requires PARTS. */
    default Representation preferredRepresentation(Player viewer) { return representation(viewer); }
    /** Effective representation, independent of visibility and resource-pack readiness. */
    default Representation representation(Player viewer) { return Representation.PARTS; }
    /** UUIDs for this viewer's current representation. The no-argument form always lists the rig. */
    default List<UUID> entityIds(Player viewer) { return entityIds(); }
    boolean isAlive();
    double progress();
    void play(DisplayAnimation animation);
    void pause();
    void resume();
    void scale(float scale);
    /** Same world, loaded chunk only. A partially failed teleport retires the group. */
    default boolean move(org.bukkit.Location at,int interpolationTicks) { throw new UnsupportedOperationException(); }
    /** Parent transform in display-local coordinates. Rotation is normalized and applied before translation. */
    default void transform(org.joml.Vector3fc translation,org.joml.Quaternionfc rotation,float scale,int ticks) {
        throw new UnsupportedOperationException();
    }
    /** Toggle vanilla interpolation of animation targets. */
    default void interpolate(boolean enabled) { throw new UnsupportedOperationException(); }
    enum Reason { REMOVED, RESOURCE_CHANGED, PART_LOST, OWNER_DISABLED, SHUTDOWN, FAILURE,
                  HOST_DIED, HOST_UNLOADED, HOST_REMOVED, HOST_WORLD_CHANGED }
    /** Replaces the listener. Called once after cleanup. */
    default void onRetire(java.util.function.Consumer<Reason> listener) { throw new UnsupportedOperationException(); }
    void visible(Player viewer,boolean show);
    void remove();
    @Override default void close() { remove(); }
}

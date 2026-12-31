package lab.modelcore.api;

import java.util.List;
import java.util.Optional;
import org.bukkit.plugin.Plugin;

/** Public entry point for shared logical animation clocks.
 * Mutating methods must run on the owning server scheduler. Group IDs are
 * isolated per owner. Closing or clearing a group releases only synchronization
 * state and never removes displays created by the caller. */
public interface AnimationSync {
    /** Create an owner-scoped group with an independent driver state. */
    SyncGroup create(Plugin owner, String id, AnimationDriver driver);
    /** Find a live group owned by the supplied plugin. */
    Optional<SyncGroup> find(Plugin owner, String id);
    /** Return an immutable view of the owner's live groups. */
    List<SyncGroup> groups(Plugin owner);
    /**
     * Inspect one target without creating entities or changing playback. The
     * query is main-thread only because it checks the live display handle.
     */
    default BindingSupport inspect(ModelDisplay display, Binding binding) {
        return BindingSupport.unsupported("unknown", "Animation sync implementation unavailable");
    }
    /** Strict preflight of a requested representation. A positive step is the
     * quantization in clip cycles. No preference or playback is changed. */
    default BindingSupport inspect(ModelDisplay display,Binding binding,NativeDisplay.Representation representation) {
        return representation==NativeDisplay.Representation.PARTS?inspect(display,binding):
            BindingSupport.unsupported(representation.name(),"Representation not supported");
    }
    /** Close all groups owned by the plugin and return the number closed. */
    int clear(Plugin owner);
}

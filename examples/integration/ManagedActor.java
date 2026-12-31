package example;

import java.util.Map;
import lab.modelcore.api.BindingOptions;
import lab.modelcore.api.EntityAttachment;
import lab.modelcore.api.ModelBinding;
import lab.modelcore.api.ModelCoreService;
import org.bukkit.entity.LivingEntity;
import org.bukkit.plugin.Plugin;

/**
 * Paper adapter. Load this class after ModelCoreProbe.supports(api, 2, "ENTITY_BINDING",
 * "RUNTIME_ANIMATION", "PERSISTENT_BINDING", "ENTITY_REPLACEMENT") succeeds.
 * The caller selects a live ordinary mob and owns its visibility policy.
 */
public final class ManagedActor {
    private ManagedActor() {}

    /** Keep the original mob targetable. Call once when creating this mob. */
    public static ModelBinding follow(ModelCoreService api,Plugin owner,LivingEntity mob) {
        return api.bindEntity(owner,mob,"actor",BindingOptions.follow("guide"));
    }

    /** Packet transport only. Provide the same independent policy on every restart. */
    public static ModelBinding replace(ModelCoreService api,Plugin owner,LivingEntity mob,
                                       BindingOptions.ViewerPolicy policy) {
        var options=new BindingOptions("guide",BindingOptions.Mode.REPLACE,EntityAttachment.FEET,
            1f,true,true,policy,20);
        return api.bindEntity(owner,mob,"actor",options);
    }

    /** Invoke after ModelCore publishes the catalog and the selected host is loaded. */
    public static java.util.Optional<ModelBinding> reclaim(ModelCoreService api,Plugin owner,
                                                            LivingEntity mob,BindingOptions.ViewerPolicy policy) {
        return api.restoreBinding(owner,mob,policy);
    }

    /** Call from one authoritative game event. The marker itself never applies damage. */
    public static void animate(ModelBinding binding) {
        var controller=binding.display().controller();
        controller.variables(Map.of("offset",10d,"stride",.8));
        controller.trigger("attack");
    }
}

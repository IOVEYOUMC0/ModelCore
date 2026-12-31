package lab.modelcore.api;

import java.util.*;
import static lab.modelcore.api.ModelCoreService.Feature;

/** Compatibility is a server or viewer choice. Pack acknowledgement cannot detect Iris. */
public record SceneCapabilities(String backend,String resourceVersion,Target target,PackState receipt,
        boolean compatible,Set<Ability> abilities,Components.Style requested,Components.Style actual,
        List<String> limits,Set<Components.Style> alternatives) {
    public enum Target { WORLD, MENU, TEXT }
    public enum Ability { SELECTION, OUTLINE, LOCAL_MATERIAL, PRIVATE_VIEW, PARAMETERS, CAMERA, DYNAMIC_GEOMETRY, PACK_REQUIRED }
    public SceneCapabilities {
        abilities=Set.copyOf(abilities);
        limits=List.copyOf(limits);
        alternatives=Set.copyOf(alternatives);
    }
    public String shaderStatus() { return "unknown"; }
    public void requireExact() { if(actual!=requested) throw new UnsupportedOperationException(limits.toString()); }
    public static SceneCapabilities inspect(ModelDetails d,Set<Feature> features,Target target,PackState state,
                                             boolean compatible,Components.Style requested) {
        Objects.requireNonNull(state); Objects.requireNonNull(target); Objects.requireNonNull(requested);
        var capabilities=EnumSet.of(Ability.PACK_REQUIRED);
        var effects=EnumSet.of(Components.Style.NONE);
        var reasons=new ArrayList<String>();
        boolean ready=state==PackState.LOADED || state==PackState.UNMANAGED;
        if(state==PackState.UNMANAGED) reasons.add("confirm_external_pack");
        if(!ready) reasons.add("pack_not_ready");
        else if(target==Target.WORLD) {
            if(features.contains(Feature.MODEL_DISPLAY) && d.supportsWorld() && d.backend().equals("native")) {
                if(d.capabilities().contains("native_motion")) capabilities.add(Ability.PARAMETERS);
                if(features.contains(Feature.VIEWER_APPEARANCE) && d.supportsBoneControl()) {
                    capabilities.addAll(Set.of(Ability.PRIVATE_VIEW,Ability.SELECTION));
                    effects.add(Components.Style.ISOLATE);
                    reasons.add("requires_packet_parts_and_separable_groups");
                }
            }
        } else if(compatible) reasons.add("manual_compatibility_static_only");
        else if(ModelImage.supported() && d.supportsRay() && d.supportsGui() && d.capabilities().contains("text_image") &&
                features.contains(target==Target.MENU?Feature.MENU_PREVIEW:Feature.MODEL_TOOLTIP)) {
            capabilities.addAll(Set.of(Ability.PRIVATE_VIEW,Ability.CAMERA));
            if(target==Target.MENU) {
                if(d.capabilities().contains("menu_phase")) capabilities.add(Ability.PARAMETERS);
                if(d.capabilities().contains("component_selection") && features.contains(Feature.COMPONENT_SELECTION)) {
                    capabilities.addAll(Set.of(Ability.SELECTION,Ability.OUTLINE,Ability.LOCAL_MATERIAL));
                    effects.addAll(EnumSet.allOf(Components.Style.class));
                    reasons.add(d.menuViewports().isEmpty()?"experimental_1px_palette_two_colors_quantized_camera"
                        :"compiled_viewport_styles_quantized_camera");
                }
            }
        }
        var actual=effects.contains(requested)?requested:Components.Style.NONE;
        if(actual!=requested) reasons.add("unsupported_effect:"+requested);
        return new SceneCapabilities(d.backend(),d.resourceVersion(),target,state,compatible,capabilities,requested,actual,reasons,effects);
    }
}

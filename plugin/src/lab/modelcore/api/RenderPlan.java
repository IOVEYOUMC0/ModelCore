package lab.modelcore.api;

import java.util.*;
import lab.modelcore.api.SceneCapabilities.Target;
import lab.modelcore.api.ModelCoreService.Feature;

/**
 * A per-connection preview decision. This is a snapshot, re-evaluate after a pack change.
 * Ordinary shared displays and explicit renderer choices never consult this preference.
 */
public record RenderPlan(Mode requested,Target target,String model,Backend actual,Components.Style style,
                         List<String> reasons,String recovery) {
    public enum Mode { QUALITY, PERFORMANCE, COMPATIBILITY }
    public enum Backend { RAY, NATIVE, THUMBNAIL, TEXT, UNAVAILABLE }
    public RenderPlan {
        Objects.requireNonNull(requested);
        Objects.requireNonNull(target);
        Objects.requireNonNull(model);
        Objects.requireNonNull(actual);
        Objects.requireNonNull(style);
        reasons=List.copyOf(reasons);
        Objects.requireNonNull(recovery);
    }
    public String shaderStatus() { return "unknown"; }
    public boolean available() { return actual!=Backend.UNAVAILABLE && actual!=Backend.TEXT; }

    /** Select one compiled representation without probing client mods or silently broadcasting private content. */
    public static RenderPlan resolve(ModelCoreService service,Mode mode,Target target,String id,PackState pack,
                                     Components.Style requested,boolean privatePackets) {
        Objects.requireNonNull(requested);
        Objects.requireNonNull(pack);
        var limits=new LinkedHashSet<String>();
        var features=service.features();
        var detail=service.details(id).orElse(null);
        Backend route=target==Target.TEXT?Backend.TEXT:Backend.UNAVAILABLE;
        Components.Style style=Components.Style.NONE;
        String model=id, recovery="";
        if(detail==null) {
            limits.add("missing_model");
            recovery="compile_and_publish";
        } else if(pack!=PackState.LOADED && pack!=PackState.UNMANAGED) {
            limits.add("pack_not_ready");
            recovery="load_current_pack";
        } else if(target==Target.WORLD) {
            if(pack!=PackState.LOADED) {
                limits.add("private_pack_receipt_required");
                recovery="confirm_current_pack";
            } else if(!features.contains(Feature.MODEL_DISPLAY)) {
                limits.add("world_disabled");
                recovery="enable_world";
            } else if(!privatePackets) {
                limits.add("private_packets_required");
                recovery="enable_packet_transport";
            } else {
                var nativeModel=service.worldModel(id,ModelDisplay.Renderer.NATIVE)
                    .filter(m->service.details(m.id()).filter(d->d.backend().equals("native") && d.supportsWorld()
                        && !d.requiresCoreShader()).isPresent());
                boolean ray=detail.supportsRay() && detail.supportsWorld();
                if(mode==Mode.QUALITY && ray) route=Backend.RAY;
                else if(nativeModel.isPresent()) {
                    model=nativeModel.get().id();
                    route=Backend.NATIVE;
                    if(mode==Mode.QUALITY) limits.add("ray_world_unavailable");
                } else if(mode==Mode.PERFORMANCE && ray) {
                    limits.add("native_unavailable");
                    route=Backend.RAY;
                    recovery="export_native_variant";
                } else {
                    limits.add(detail.supportsMesh()?"mesh_requires_explicit_renderer":"native_unavailable");
                    recovery="export_native_variant";
                }
            }
        } else {
            boolean compatibility=mode==Mode.COMPATIBILITY;
            var capabilities=SceneCapabilities.inspect(detail,features,target,pack,compatibility,requested);
            limits.addAll(capabilities.limits());
            if(capabilities.abilities().contains(SceneCapabilities.Ability.CAMERA)) {
                route=Backend.RAY;
                style=capabilities.actual();
                if(target==Target.MENU && mode==Mode.PERFORMANCE) limits.add("static_gallery_cards");
            } else if(target==Target.MENU && features.contains(Feature.MENU_PREVIEW)
                    && detail.capabilities().contains("menu_thumbnail")) {
                route=Backend.THUMBNAIL;
                limits.add("fixed_bind_pose");
                recovery=compatibility?"select_quality":"export_ray_gui";
            } else {
                limits.add(target==Target.MENU?"no_safe_portrait":"plain_text_only");
                recovery=target==Target.MENU?"enable_menu_and_export_thumbnail":"enable_ray_text";
            }
        }
        if(pack==PackState.UNMANAGED) limits.add("confirm_external_pack");
        if(style!=requested) limits.add("unsupported_effect:"+requested);
        return new RenderPlan(mode,target,model,route,style,List.copyOf(limits),recovery);
    }
}

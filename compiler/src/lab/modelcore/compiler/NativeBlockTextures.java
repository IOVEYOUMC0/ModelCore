package lab.modelcore.compiler;

import java.util.*;
import java.util.regex.Pattern;
import static lab.modelcore.compiler.Data.*;

/** Explicit full-cube materials resolved by the client's block atlas, never local file paths. */
public final class NativeBlockTextures {
    private static final Pattern KEY=Pattern.compile(
        "[a-z0-9_-][a-z0-9_.-]*:block/[a-z0-9_-][a-z0-9_.-]*(?:/[a-z0-9_-][a-z0-9_.-]*)*");
    private final Map<Scene.Face,String> faces=new IdentityHashMap<>();
    private final Map<String,String> slots=new LinkedHashMap<>();

    NativeBlockTextures(Map<String,Object> options) {
        require("native".equals(options.get("backend")) && !flag(options,"native_motion",false)
                && !flag(options,"menu_thumbnail",false) && !options.containsKey("native_variant")
                && !options.containsKey("texture") && !options.containsKey("material_overrides")
                && !options.containsKey("native_frames") && rows(options,"attach").isEmpty()
                && !options.containsKey("geometry_lod") && !flag(options,"cull",false),
            "native_block_textures requires static Native geometry with explicit faces, no PNG, thumbnail, attachments, automatic culling or LOD");
    }
    public static void check(String key) {
        require(key.length()<=200 && KEY.matcher(key).matches(),"Expected block texture namespace:block/path, got "+key);
    }
    void bind(Scene.Face face,String key) {
        check(key);
        String slot=slots.computeIfAbsent(key,k->slots.isEmpty()?"d":"b"+slots.size());
        require(slots.size()<=256,"At most 256 block textures per Native model");
        faces.put(face,slot);
    }
    String slot(Scene.Face face) {
        return Objects.requireNonNull(faces.get(face),"Unbound block texture");
    }
    void publish(Product product) {
        var bindings=sub(product.model(),"textures");
        slots.forEach((name,slot)->bindings.put(slot,name));
        bindings.put("particle",bindings.get("d"));
        product.report().put("native_block_textures",List.copyOf(slots.keySet()));
        sub(product.report(),"capabilities").put("client_block_textures",true);
    }
}

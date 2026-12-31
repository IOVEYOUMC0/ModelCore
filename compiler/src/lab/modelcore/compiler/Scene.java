package lab.modelcore.compiler;

import java.awt.image.BufferedImage;
import java.util.*;

/** Owned by one compilation. Coordinates are in author pixels, matrices are row-major affine 3x4. */
public final class Scene {
    public record Bone(String id,String name,int parent,double[] pivot,double[] rotation) {}
    public record Face(int image,double[] uv,int turn) {}
    public record Box(int bone,double[] centre,double[] half,double[] transform,Face[] faces,boolean glow) {}
    public record Triangle(int bone,double[][] points,Face face,boolean glow) {}
    public record Locator(String name,int bone,double[] position,double[] rotation) {}
    public final List<Triangle> triangles=new ArrayList<>();
    // Opt-in visual, material and LOD selectors retain source identity through compilation.
    final Map<Object,Map<String,Object>> elements=new IdentityHashMap<>();
    record Attachment(int shift,double scale,Animation animation) {}
    final List<Attachment> attachments=new ArrayList<>();
    public final List<Locator> locators=new ArrayList<>();
    /** V5 uses a uniform-rate strip. Native uses the source frames and their original tick schedule. */
    public record Texture(BufferedImage pixels,double uScale,double vScale,int frames,double fps,
                          BufferedImage nativePixels,Map<String,Object> animation) {
        public Texture(BufferedImage pixels,double uScale,double vScale,int frames,double fps) {
            this(pixels,uScale,vScale,frames,fps,pixels,Map.of());
        }
    }
    public static final List<String> SIDES=List.of("east","west","up","down","south","north");
    public final List<Bone> bones = new ArrayList<>();
    // Bedrock keeps addressable transform nodes even when the entire branch is never rendered.
    final BitSet neverRender = new BitSet();
    final BitSet initiallyHidden = new BitSet();
    final Map<String,Integer> aliases=new LinkedHashMap<>();
    public final List<Map<String,Object>> bindings=new ArrayList<>();
    int sourceBones, sourceClips, excludedElements, roundedAxes, reflectedAxes, thinCubes;
    final Map<String,String> clipSources=new LinkedHashMap<>();
    final List<Map<String,Object>> attachmentImports=new ArrayList<>();
    String modelId;
    AnimationPlan importPlan;

    String context(String clip) {
        String via=importPlan==null?clip:importPlan.references.getOrDefault(clip,clip);
        return clipSources.getOrDefault(clip,"animation")+" ["+modelId+"] "+via;
    }
    public Map<String,Object> importReport(Map<String,Object> options,int slots) {
        var result=importReport();
        var page=AnimationPlan.select(this,options);
        var failed=bindings.stream().filter(b->Boolean.FALSE.equals(b.get("imported")))
            .map(b->Data.str(b,"clip","")).toList();
        var skipped=clipSources.keySet().stream().filter(n->!clips.containsKey(n) && !failed.contains(n)).toList();
        result.putAll(Data.map("discovered",List.copyOf(clipSources.keySet()),"discovered_count",clipSources.size(),
            "selected",List.copyOf(page.actions.keySet()),"selected_count",page.actions.size(),
            "dependencies",page.dependencies(),"dependency_count",page.dependencies().size(),
            "skipped",skipped,"skipped_count",skipped.size(),"failed",failed,"failed_count",failed.size(),
            "parsed_count",clips.size()+failed.size(),"packed_slots",slots,
            "sources",Map.copyOf(clipSources),"references",page.references,"attachments",List.copyOf(attachmentImports)));
        return result;
    }
    public Map<String,Object> importReport() {
        int total=0,bound=0;
        for(var row:bindings) {
            total+=Data.integer(row.get("tracks"));
            bound+=Data.integer(row.get("bound"));
        }
        return Data.map("source_clips",sourceClips,"imported_clips",clips.size(),
            "tracks",total,"bound",bound,"unbound",total-bound,
            "binding_rate",total==0?null:(double)bound/total,"actions",List.copyOf(bindings),
            "initially_hidden",initiallyHidden.cardinality(),"excluded_elements",excludedElements,
            "geometry_roundoff_axes",roundedAxes,"geometry_reflected_axes",reflectedAxes,"geometry_thin_cubes",thinCubes,
            "source_bones",sourceBones,"bones",bones.size(),"renderable_bones",bones.size()-neverRender.cardinality(),
            "never_render",neverRender.cardinality(),"aliases",aliases.size());
    }
    public final List<Box> boxes = new ArrayList<>();
    // Indexed in the same order as boxes, rig cube IDs and LOD masks. Most scenes use
    // only Box.glow (0/15). Keep intermediate light levels and split faces on the exporter side.
    record NativeLight(int level, boolean split) {}
    final Map<Integer,NativeLight> nativeLights=new HashMap<>();
    NativeBlockTextures blockTextures;
    public final List<Texture> textures = new ArrayList<>();
    public final Map<String,Animation> clips = new LinkedHashMap<>();
    public final List<String> warnings = new ArrayList<>();
    public String format;
    public int bone(String name) {
        Integer alias=aliases.get(name);
        if(alias!=null) return alias;
        if(name.startsWith("/")) return path(name);
        int found=-1;
        for(int i=0;i<bones.size();i++) {
            var bone=bones.get(i);
            if(bone.id().equals(name)) return i;
            if(bone.name().equals(name)) found=found==-1 ? i : -2;
        }
        if(found==-1 && name.contains("/")) return path(name);
        Data.require(found>=0,"Unknown or ambiguous bone "+name);
        return found;
    }
    // Resolve paths on demand. Keeping every full ancestor string in a deep rig can be quadratic.
    int path(String name) {
        Data.require(name.length()<=4096,"Bone path too long");
        String[] parts=(name.startsWith("/")?name.substring(1):name).split("/",-1);
        int found=-1;
        for(int i=0;i<bones.size();i++) {
            Budget.poll();
            int at=i,n=parts.length;
            while(n>0 && at>=0 && bones.get(at).name().equals(parts[n-1])) {
                at=bones.get(at).parent();
                n--;
            }
            if(at<0 && n==0) {
                Data.require(found<0,"Ambiguous bone path "+name);
                found=i;
            }
        }
        Data.require(found>=0,"Unknown bone path "+name);
        return found;
    }
}

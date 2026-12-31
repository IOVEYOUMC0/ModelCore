package lab.modelcore.compiler;

import java.util.*;
import java.awt.image.BufferedImage;
import static lab.modelcore.compiler.Geometry.*;
import static lab.modelcore.compiler.Data.*;

/** Vanilla route. Does not construct Ray buffers, tracks, descriptors or indexes. */
public final class NativeModel {
    private NativeModel() {}
    /** Recheck the final strip against the same parser as the source, without decoding pixels. */
    public static void validateAnimation(Map<String,Object> metadata,int width,int height) {
        validateAnimation(metadata,width,height,false);
    }
    public static void validateAnimation(Map<String,Object> metadata,int width,int height,boolean sharedAtlas) {
        require(width>0 && width<=4096 && height>0 && height<=16384,"Invalid Native PNG size");
        require(metadata.containsKey("animation"),"Missing Native animation section");
        var animation=sub(metadata,"animation");
        var timing=Flipbook.read(Map.of(),animation,width,height,1,"",map("backend","native"));
        require(timing.width()==width && !timing.animation().isEmpty(),"Invalid Native animation strip");
        if(sharedAtlas) checkFrame(timing.width(),timing.height());
    }
    private static void checkFrame(int width,int height) {
        require(width%16==0 && height%16==0,
            "1.21.5-1.21.10 require animated sprite frame dimensions divisible by 16 to preserve block atlas mip levels");
    }
    static void validate(Scene scene,Map<String,Object> options) {
        require(scene.triangles.isEmpty(),"Native cannot represent triangles");
        require(scene.initiallyHidden.isEmpty(),
            "Native cannot toggle initially hidden bones; export a static variant without those branches");
        require(!flag(sub(options,"world"),"stretch",false),"Native cannot stretch");
        if(!flag(options,"native_motion",false))
            require(Animation.select(scene,options).stream().allMatch(a->a.length==0 && a.name.equals("static")),
                "Native requires a static pose or native_motion=true");
        validateMaterials(scene);
        require(Set.of("directional","emissive").contains(str(options,"lighting","directional"))
            && !options.containsKey("texture_clock"),"Native requires directional or emissive lighting and vanilla textures");
    }
    static void validateMaterials(Scene scene) {
        require(scene.textures.stream().allMatch(t->t.frames()==1 || !t.animation().isEmpty()),
            "Native animated textures require an external PNG with .png.mcmeta");
    }
    public static Product compile(String id,Scene scene,Map<String,Object> options,Budget budget) {
        return compile(id,scene,options,budget,false);
    }
    /** Before the dedicated item atlas, a single unaligned sprite lowers mip levels for all blocks. */
    public static Product compile(String id,Scene scene,Map<String,Object> options,Budget budget,boolean sharedAtlas) {
        try(var bank=new NativeBank(scene,budget)) { return bank.compile(id,options,sharedAtlas); }
    }
    static Product compile(String id,Scene scene,Map<String,Object> options,Budget budget,boolean sharedAtlas,NativeBank bank) {
        validate(scene,options);
        budget.check((1L<<20)+scene.boxes.size()*8192L);
        var report=map();
        // NativeLod validation and static Native packs need the source cube
        // count even when no animation rig is present.
        report.put("input_cubes",scene.boxes.size());
        var geometry=flag(options,"native_motion",false)
            ? NativeRig.bake(scene,options,budget,report,bank) : rest(scene);
        var bounds=empty();
        for(var g:geometry) union(bounds,g.bounds);
        var centre=mid(bounds);
        expand(geometry,centre,bounds);
        var art=new Artwork(scene,2,true);
        int width=art.width==0?0:Math.max(8,Integer.highestOneBit(art.width-1)*2);
        if(sharedAtlas && width!=0) {
            width=Math.max(16,width);
            art.height=Math.ceilDiv(art.height,16)*16;
        }
        require(width<=4096 && art.height<=4096,"Native artwork exceeds 4096");
        try(var output=budget.reserve(12L*width*art.height)) {
            var animated=new LinkedHashMap<String,Scene.Texture>();
            for(int i=art.separate.nextSetBit(0);i>=0;i=art.separate.nextSetBit(i+1)) {
                var texture=scene.textures.get(i);
                if(sharedAtlas) checkFrame(integer(texture.animation().get("width")),integer(texture.animation().get("height")));
                animated.put(art.slot(i),texture);
                if(!art.partial) art.partial=hasPartialAlpha(texture,budget);
            }
            // If every face is animated, use the first strip for the particle and primary slots.
            var image=width==0?animated.get("d").nativePixels():new BufferedImage(width,art.height,BufferedImage.TYPE_INT_ARGB);
            if(width!=0) art.draw(image,0);
            // Include packed edge pixels and intermediate alpha generated by the vanilla sprite clock.
            boolean motion=report.containsKey("native_motion");
            boolean fullBright="emissive".equals(options.get("lighting"));
            int splits=(int)scene.nativeLights.values().stream().filter(Scene.NativeLight::split).count()/2;
            if(splits>0) {
                report.put("material_splits",splits);
                report.put("source_cubes",scene.boxes.size()-splits);
            }
            report.put("capabilities",map("world",true,"vanilla_world",true,"gui",false,
                "animated",motion,"supports_animation",motion,"native_motion",motion,"translucent_texture",art.partial,
                "needs_core_shader_for_world",false,"emissive_faces",fullBright || geometry.stream().anyMatch(g->g.glow),
                "experimental",motion));
            var elements=elements(geometry,art,centre,24/extent(bounds),width,art.height,0,
                flag(options,"native_double_sided_planes",false),fullBright);
            var product=Product.create(id,options,image,bounds,elements,report);
            if(scene.blockTextures!=null) scene.blockTextures.publish(product);
            product.model().put("elements",NativeGeometry.prepare(scene,options,geometry,elements,product.model(),report,budget));
            if(report.containsKey("geometry_lod")) sub(report,"capabilities").put("geometry_lod",true);
            if(report.containsKey("runtime_animation")) sub(report,"capabilities").put("runtime_animation",true);
            if(sub(report,"native_motion").containsKey("controls")) {
                sub(report,"capabilities").put("runtime_bones",true);
                sub(report,"capabilities").put("bone_control",!rows(options,"runtime_bones").isEmpty());
            }
            if(report.containsKey("native_motion")) report.put("world_bounds",report.remove("motion_bounds"));
            if(animated.isEmpty()) return product;
            report.put("animated_textures",List.copyOf(animated.keySet()));
            sub(report,"capabilities").put("animated_textures",true);
            var textures=sub(product.model(),"textures");
            for(String slot:animated.keySet()) if(!slot.equals("d"))
                textures.put(slot,"modelcore:item/animated/"+id+"/"+slot);
            return new Product(image,product.item(),product.model(),report,Collections.unmodifiableMap(animated));
        }
    }
    private static boolean hasPartialAlpha(Scene.Texture texture,Budget budget) {
        var strip=texture.nativePixels();
        if(!strip.getColorModel().hasAlpha()) return false;
        int h=integer(texture.animation().get("height"));
        int[] groups=Flipbook.alphaGroups(texture.animation(),strip.getHeight()/h);
        int[] row=new int[strip.getWidth()],other=null;
        for(int i=0;i<groups.length;i++) if(groups[i]>=0) {
            boolean blend=groups[i]!=i;
            if(blend && other==null) other=new int[row.length];
            for(int y=0;y<h;y++) {
                budget.check();
                strip.getRGB(0,i*h+y,row.length,1,row,0,row.length);
                if(blend) strip.getRGB(0,groups[i]*h+y,row.length,1,other,0,row.length);
                for(int x=0;x<row.length;x++) {
                    int alpha=row[x]>>>24;
                    if((alpha>0 && alpha<255) || (blend && alpha!=(other[x]>>>24))) return true;
                }
            }
        }
        return false;
    }
    static void expand(List<Geometry> geometry,double[] centre,double[] b) {
        for(var g:geometry) for(int i=0;i<3;i++) {
            double h=Math.max(b[i+3]-centre[i],Math.abs(g.centre[i]-centre[i])+g.half[i]);
            b[i]=centre[i]-h; b[i+3]=centre[i]+h;
        }
    }
    static List<Object> elements(List<Geometry> geometry,Artwork art,double[] centre,double fit,int w,int h,int start,
                                 boolean doubleSidedPlanes,boolean fullBright) {
        var elements=new ArrayList<Object>();
        int planes=0;
        for(var g:geometry) {
            Budget.poll();
            double[] lo=new double[3],hi=new double[3],origin=new double[3],angles=Affine.euler(g.axes);
            double[] reconstructed=Affine.rotation(new double[3],angles);
            for(int i=0;i<3;i++) {
                for(int k=0;k<3;k++) if(!(Math.abs(g.axes[4*i+k]-reconstructed[4*i+k])<1e-6))
                    throw new IllegalArgumentException("Non-rotational transform on bone "
                        +art.scene.bones.get(g.bone).name()+", element "+elements.size()+", axis "+"xyz".charAt(k)
                        +", centre="+Arrays.toString(g.centre)+", half="+Arrays.toString(g.half)
                        +". Native elements require orthonormal rotation axes");
                origin[i]=8+(g.centre[i]-centre[i])*fit;
                lo[i]=origin[i]-g.half[i]*fit;
                hi[i]=origin[i]+g.half[i]*fit;
                require(lo[i]>=-16.00001 && hi[i]<=32.00001,"Native coordinate range");
                lo[i]=Math.max(-16,lo[i]); hi[i]=Math.min(32,hi[i]);
            }
            var faces=map();
            for(int i=0;i<6;i++) {
                var face=g.box.faces()[i];
                if(face==null) continue;
                int tw=w,th=h;
                if(art.separate.get(face.image())) {
                    var animation=art.scene.textures.get(face.image()).animation();
                    tw=integer(animation.get("width"));
                    th=integer(animation.get("height"));
                }
                var blocks=art.scene.blockTextures;
                var value=blocks!=null?map("texture","#"+blocks.slot(face),"uv",values(face.uv())):
                    map("texture","#"+art.slot(face.image()),"uv",List.of(16*art.uv(face,0)/tw,16*(start+art.uv(face,1))/th,
                    16*art.uv(face,2)/tw,16*(start+art.uv(face,3))/th));
                if(face.turn()!=0) value.put("rotation",90*face.turn());
                faces.put(Scene.SIDES.get(i),value);
            }
            // A zero-thickness sheet can retain textured edge faces in the source.
            // Those faces have zero area and do not provide a reverse side.
            int front=faces.size()==1?Scene.SIDES.indexOf(faces.keySet().iterator().next()):-1;
            for(int axis=0;axis<3;axis++) if(g.half[axis]==0) {
                int side=axis*2;
                boolean along=g.faces[side]!=null,against=g.faces[side+1]!=null;
                front=along==against?-1:along?side:side+1;
                break;
            }
            var material=art.scene.nativeLights.get(elements.size());
            // A single face produced by partitioning a solid is not a sheet.
            if(front>=0 && (material==null || !material.split())) {
                planes++;
                if(doubleSidedPlanes) addBackFace(faces,lo,hi,front);
            }
            var element=map("from",values(lo),"to",values(hi),"faces",faces);
            int light=fullBright?15:material!=null?material.level():g.glow?15:0;
            if(light!=0) element.put("light_emission",light);
            if(Arrays.stream(angles).anyMatch(a->Math.abs(a)>1e-9))
                element.put("rotation",map("origin",values(origin),"x",angles[0],"y",angles[1],"z",angles[2]));
            elements.add(element);
        }
        if(planes!=0 && !doubleSidedPlanes)
            art.scene.warnings.add("Native: "+planes+" single-face elements are visible from one side only. "
                +"Set native_double_sided_planes=true for two-sided sheets.");
        return elements;
    }
    // Keep the original pivot and element index. A reverse face on the far side of the
    // original cube would move the artwork, especially on thick single-face elements.
    private static void addBackFace(Map<String,Object> faces,double[] lo,double[] hi,int side) {
        String name=Scene.SIDES.get(side);
        int axis=side/2;
        if((side&1)==0) lo[axis]=hi[axis];
        else hi[axis]=lo[axis];
        var reverse=new LinkedHashMap<>(sub(faces,name));
        var uv=new ArrayList<>(rows(reverse,"uv"));
        // Opposing vertical faces reverse U, up/down reverse V. A quarter turn exchanges axes.
        int turn=integer(reverse.getOrDefault("rotation",0))/90;
        int flip=(axis==1?1:0)^(turn&1);
        Collections.swap(uv,flip,flip+2);
        reverse.put("uv",uv);
        faces.put(Scene.SIDES.get(side^1),reverse);
    }
}

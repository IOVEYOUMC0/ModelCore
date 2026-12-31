package lab.modelcore.compiler;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Path;
import java.util.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.compiler.Scene.*;

public final class ModelReader {
    /** Optional project cache. The source and texture are always checked first. */
    public interface GeometryCache {
        byte[] geometry(String key);
        void saveGeometry(String key,byte[] data) throws IOException;
    }
    private GeometryCache geometryCache;
    private boolean geometryHit;
    public boolean geometryHit() { return geometryHit; }
    public Scene load(GeometryCache cache) throws IOException {
        geometryCache=cache;
        return load();
    }
    private final Scene scene=new Scene();
    private final Inputs inputs;
    private final Path file;
    private final Map<String,Object> options;
    private final boolean compatibleGeometry;
    private final boolean keepSources;
    private final Map<String,Map<String,Object>> parts=new LinkedHashMap<>(), groups=new HashMap<>();
    private final Set<String> visited=new HashSet<>();
    private final Set<String> excludedGroups=new HashSet<>(), declaredGroups=new HashSet<>();
    private final Map<String,Integer> slots=new HashMap<>();
    private final Set<Integer> emissive=new HashSet<>();
    private String kind="";
    private final List<Runnable> meshes=new ArrayList<>();
    private final Map<String,Map<Integer,Map<String,Object>>> weights=new HashMap<>();

    private int root=-1;
    private boolean mirrored,diagnosing;
    private Map<String,Object> diagnostic;
    private String sourceName;

    public ModelReader(Inputs inputs,Path file,Map<String,Object> options) {
        this.inputs=inputs; this.file=file; this.options=options;
        keepSources=options.containsKey("visual_components") || options.containsKey("material_overrides")
            || NativeGeometry.needsSources(options);
        sourceName=inputs.root.relativize(file).toString().replace('\\','/');
        scene.modelId=str(options,"id",sourceName);
        Object mode=options.getOrDefault("geometry_mode","strict");
        compatibleGeometry="compatible".equals(mode);
        require(compatibleGeometry || "strict".equals(mode),"geometry_mode must be strict or compatible");
        String importMode=str(options,"animation_import","strict");
        require(Set.of("strict","selected").contains(importMode),"animation_import must be strict or selected");
    }
    public Scene load() throws IOException {
        var result=load(0,new LinkedHashSet<>());
        var required=rows(options,"required_bones");
        require(required.size()<=256,"Too many required bones");
        for(Object path:required) {
            require(path instanceof String key && !key.isBlank(),"Expected a required bone path");
            try { scene.bone((String)path); }
            catch(IllegalArgumentException failure) {
                throw new IllegalArgumentException(scene.modelId+" incompatible skeleton at "+path+": "+failure.getMessage(), failure);
            }
        }
        inputs.requireConsistent();
        return result;
    }
    /** Scan each original action in isolation. No pack output, cache entries or partial scenes. */
    public Map<String,Object> diagnoseAnimations() throws IOException {
        diagnosing=true;
        load();
        return diagnostic;
    }
    private Scene load(int depth,Set<Path> ancestors) throws IOException {
        require(ancestors.add(file),"Attachment cycle "+scene.modelId+" -> "+file.getFileName());
        require(depth<=4 && ++inputs.models<=64,"Attachment nesting or count limit");
        require(sub(options,"molang").size()<=256,"Too many Molang parameters");
        var doc=inputs.document(file);
        // cull is evaluated after bind-pose geometry is available by the backend
        // compiler. Unsupported dynamic or translucent cases are retained there.
        if(options.containsKey("seed"))
            scene.warnings.add("Molang random functions are unsupported, seed has no effect");
        String name=file.getFileName().toString();
        if(flag(options,"native_block_textures",false)) {
            require(depth==0 && name.endsWith(".geo.json"),"native_block_textures requires a root .geo.json blueprint");
            scene.blockTextures=new NativeBlockTextures(options);
        }
        if(name.endsWith(".geo.json")) bedrock(doc,name.substring(0,name.length()-9));
        else if(name.equals("courier.json") && doc.containsKey("boxes")) courier(doc);
        else blockbench(doc);
        if(options.containsKey("material_overrides"))
            new MaterialOverrides(scene,inputs).apply(rows(options,"material_overrides"));
        require(!scene.boxes.isEmpty() || !scene.triangles.isEmpty(),"No visible textured geometry");
        require(scene.bones.size()<=5000,"Too many bones");

        scene.sourceBones=name.endsWith(".bbmodel")?declaredGroups.size():scene.bones.size();
        if(!diagnosing) Animation.visibility(scene,scene.importPlan==null?options:map("visibility",scene.importPlan.visibility));
        require(rows(options,"attach").size()<=16,"Too many attachments");
        for(var raw:rows(options,"attach")) {
            var cfg=obj(raw);
            require(Set.of("file","to","position","rotation","scale","name","animation","animation_file","layers","visibility",
                "blend","molang","texture","geometry","attach","import_clips","animation_import","geometry_mode","animation_files","clip_conflict",
                "bone_aliases","initially_hidden","retain_hidden","missing_bones","invalid_tracks","invalid_clips").containsAll(cfg.keySet()),"Unsupported attachment option");
            if(cfg.containsKey("import_clips"))
                require(!cfg.containsKey("animation") && rows(cfg,"import_clips").size()==1,
                    "An attachment accepts exactly one import_clips entry in place of animation");
            var source=inputs.local(file.getParent(),str(cfg,"file",""));
            require(source.toString().endsWith(".bbmodel") || source.toString().endsWith(".geo.json"),"Attachment type");
            var childOptions=new LinkedHashMap<>(cfg);
            if(RuntimeAnimation.enabled(options))
                childOptions.put("runtime_animation",map("enabled",true,"variables",sub(sub(options,"runtime_animation"),"variables")));
            for(String key:List.of("backend","native_variant","lighting","bake_texture_interpolation","texture_clock","geometry_mode","animation_import"))
                if(options.containsKey(key)) childOptions.putIfAbsent(key,options.get(key));
            String via=scene.modelId+" -> attach["+scene.attachmentImports.size()+"] "+cfg.get("file");
            try {
                var reader=new ModelReader(inputs,source,childOptions);
                reader.diagnosing=diagnosing;
                var child=reader.load(depth+1,ancestors);
                if(!diagnosing) mount(child,childOptions);
                scene.attachmentImports.add(map("file",cfg.get("file"),"to",cfg.get("to"),
                    "import",diagnosing?reader.diagnostic:child.importReport(childOptions,0)));
            } catch(IllegalArgumentException failure) {
                throw new IllegalArgumentException(via+": "+failure.getMessage(),failure);
            } catch(IOException failure) {
                throw new IOException(via+": "+failure.getMessage(),failure);
            }
        }
        ancestors.remove(file);
        if(diagnosing) diagnostic.put("attachments",List.copyOf(scene.attachmentImports));
        return scene;
    }
    private static double[] move(double[] v,double[] at,double scale) {
        return new double[]{v[0]*scale+at[0],v[1]*scale+at[1],v[2]*scale+at[2]};
    }
    private void mount(Scene child,Map<String,Object> cfg) {
        require(scene.bones.size()+child.bones.size()<5000 && scene.textures.size()+child.textures.size()<=64 &&
            scene.boxes.size()+child.boxes.size()<=5000 && scene.triangles.size()+child.triangles.size()<=32000,
            "Composite model limit exceeded");
        String to=str(cfg,"to","");
        var spots=scene.locators.stream().filter(l->l.name().equals(to)).toList();
        require(!to.isBlank() && spots.size()<=1,"Missing or ambiguous attachment locator "+to);
        int parent=spots.isEmpty()?scene.bone(to):spots.getFirst().bone();
        require(!scene.neverRender.get(parent),"Attachment targets neverRender hierarchy "+to);
        double[] spot=spots.isEmpty()?scene.bones.get(parent).pivot():spots.getFirst().position();
        double[] basis=Affine.rotation(new double[3],spots.isEmpty()?new double[3]:spots.getFirst().rotation());
        double[] pos=xyz(cfg,"position"),at=new double[3],turn=new double[12];
        for(int j=0;j<3;j++) at[j]=spot[j]+Affine.dot(basis,4*j,pos);
        Affine.compose(basis,0,Affine.rotation(new double[3],xyz(cfg,"rotation")),0,turn,0);
        Object size=cfg.getOrDefault("scale",1);
        double[] factor=size instanceof List?vec(size,3):new double[]{num(size),num(size),num(size)};
        double scale=factor[0];
        require(scale>0 && scale<=64 && factor[1]==scale && factor[2]==scale,"Attachment requires positive uniform scale");
        int root=scene.bones.size(),shift=root+1,skin=scene.textures.size();
        String prefix=str(cfg,"name","attachment"+root);
        scene.bones.add(new Bone(prefix,prefix,parent,at,Affine.euler(turn)));
        for(var b:child.bones) scene.bones.add(new Bone(prefix+"/"+b.id(),prefix+"/"+b.name(),
            b.parent()<0?root:b.parent()+shift,move(b.pivot(),at,scale),b.rotation()));
        scene.sourceBones+=child.sourceBones;
        scene.excludedElements+=child.excludedElements;
        scene.roundedAxes+=child.roundedAxes;
        scene.reflectedAxes+=child.reflectedAxes;
        child.initiallyHidden.stream().forEach(i->scene.initiallyHidden.set(i+shift));
        child.neverRender.stream().forEach(i->scene.neverRender.set(i+shift));
        int cubeOffset=scene.boxes.size();
        child.nativeLights.forEach((cube,light)->scene.nativeLights.put(cubeOffset+cube,light));
        for(var box:child.boxes) {
            Face[] faces=box.faces().clone();
            for(int i=0;i<6;i++) if(faces[i]!=null) faces[i]=new Face(faces[i].image()+skin,faces[i].uv(),faces[i].turn());
            double[] m=box.transform().clone();
            for(int j=0;j<3;j++) {
                int r=4*j;
                m[r+3]=at[j]+scale*m[r+3]-m[r]*at[0]-m[r+1]*at[1]-m[r+2]*at[2];
            }
            double[] half=box.half().clone();
            for(int j=0;j<3;j++) half[j]*=scale;
            if(Geometry.thin(half)) scene.thinCubes++;
            scene.boxes.add(new Box(box.bone()+shift,move(box.centre(),at,scale),half,m,faces,box.glow()));
        }
        for(var tri:child.triangles) {
            double[][] points=new double[3][];
            for(int i=0;i<3;i++) points[i]=move(tri.points()[i],at,scale);
            scene.triangles.add(new Triangle(tri.bone()+shift,points,new Face(tri.face().image()+skin,tri.face().uv(),0),tri.glow()));
        }
        for(var l:child.locators) scene.locators.add(new Locator(prefix+"/"+l.name(),shift+l.bone(),move(l.position(),at,scale),l.rotation()));
        scene.textures.addAll(child.textures);
        scene.attachments.add(new Attachment(shift,scale,Animation.select(child,cfg).getFirst()));
        scene.warnings.addAll(child.warnings);
    }
    private record LocalTexture(String name,byte[] bytes) {}
    private LocalTexture externalPng(Map<String,Object> texture,boolean geo) throws IOException {
        // Keep the historical path priority for existing projects. New blueprints match bb.decode.
        var fields=geo?List.of("path"):file.startsWith(inputs.root.resolve("blueprints"))
            ?List.of("relative_path","name","path","source"):List.of("relative_path","path","name","source");
        var attempted=new LinkedHashSet<String>();
        boolean fallback=false;
        for(String field:fields) {
            if(!(texture.get(field) instanceof String value) || value.isBlank()) continue;
            String name=value.replace('\\','/');
            // Older Blockbench versions stored paths relative to the model file itself.
            // Rebase just that prefix. Never open a parent directory.
            if(!geo && name.startsWith("../") && scene.format.matches("4\\.[0-9](\\..*)?")) {
                name=name.substring(3);
                fallback=true;
            }
            if(!name.toLowerCase(Locale.ROOT).endsWith(".png") || name.startsWith("/") || name.contains(":")) {
                fallback=true;
                continue;
            }
            if(!attempted.add(name)) continue;
            var bytes=inputs.bytes(inputs.local(file.getParent(),name));
            if(bytes!=null) {
                if(fallback) scene.warnings.add("Resolved external texture via "+field+": "+name);
                return new LocalTexture(name,bytes);
            }
            fallback=true;
        }
        throw new IllegalArgumentException("Missing local PNG texture in "+file.getFileName()+", checked "+attempted);
    }
    private void texture(Map<String,Object> t,double w,double h,boolean geo) throws IOException {
        require(scene.textures.size()<64,"Too many textures");
        String source=str(t,"source","");
        Map<String,Object> meta=null;
        String name=null;
        byte[] bytes;
        if(source.startsWith("data:image/png;base64,")) {
            inputs.budget.check(3L*source.length());
            bytes=Base64.getDecoder().decode(source.substring(source.indexOf(',')+1));
        }
        else {
            var local=externalPng(t,geo);
            name=local.name();
            bytes=local.bytes();
            Path side=inputs.local(file.getParent(),name+".mcmeta");
            var doc=inputs.optionalDocument(side);
            if(doc!=null) {
                if(doc.containsKey("animation")) meta=sub(doc,"animation");
                if(doc.size()>(meta==null?0:1))
                    scene.warnings.add("Only the animation section of "+name+".mcmeta is supported");
            }
        }
        require(bytes!=null && bytes.length>24 && bytes[0]==(byte)137 && bytes[1]==80,"Missing PNG texture");
        var reader=ImageIO.getImageReadersByFormatName("png").next();
        try(var stream=new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(stream,true,true);
            int width=reader.getWidth(0),height=reader.getHeight(0);
            require(width>0 && height>0 && width<=4096 && height<=16384,"PNG dimensions");

            inputs.reservePixels((long)width*height);
            boolean project=Set.of("java_block","bedrock","bedrock_block","bedrock_old","modded_entity","skin","geckolib_model").contains(kind);
            double u=project?w:get(t,"uv_width",w),v=project?h:get(t,"uv_height",h);
            boolean pixelUV=u==0 && v==0;
            if(u==0) u=width;
            if(v==0) v=height;
            require(u>0 && v>0,"UV resolution");
            int frames=geo || Set.of("modded_entity","optifine_entity","optifine_part","skin").contains(kind) ? 1 : Math.max(1,(int)Math.ceil(u*height/(v*width)-.05));
            Flipbook timing;
            try {
                timing=Flipbook.read(t,meta,width,height,frames,kind,options);
            } catch(IllegalArgumentException invalid) {
                if(meta==null) throw invalid;
                throw new IllegalArgumentException(name+".mcmeta: "+invalid.getMessage(),invalid);
            }
            int index=scene.textures.size();
            slots.put(str(t,"uuid",""+index),index);
            if("emissive".equals(t.get("render_mode"))) emissive.add(index);
            String mode=str(t,"render_mode","default");
            require(Set.of("default","emissive","normal").contains(mode),"Unsupported texture render mode "+mode);
            inputs.budget.check();
            reader.addIIOReadProgressListener(new javax.imageio.event.IIOReadProgressListener() {
                public void imageProgress(javax.imageio.ImageReader r,float percent) { inputs.budget.check(); }
                public void imageStarted(javax.imageio.ImageReader r,int i) { inputs.budget.check(); }
                public void imageComplete(javax.imageio.ImageReader r) { inputs.budget.check(); }
                public void readAborted(javax.imageio.ImageReader r) {}
                public void sequenceStarted(javax.imageio.ImageReader r,int i) {}
                public void sequenceComplete(javax.imageio.ImageReader r) {}
                public void thumbnailStarted(javax.imageio.ImageReader r,int i,int j) {}
                public void thumbnailProgress(javax.imageio.ImageReader r,float percent) {}
                public void thumbnailComplete(javax.imageio.ImageReader r) {}
            });
            var image=reader.read(0);
            inputs.budget.check();
            // Some projects specify the whole sheet resolution but draw only the first frame.
            // A square grid has the same aspect as one frame, so prefer the declared frame UVs there.
            boolean whole=meta!=null && (pixelUV || width/timing.width()!=height/timing.height())
                && Math.abs(u*height/(v*width)-1)<.02;
            scene.textures.add(timing.texture(inputs,image,(whole?width:timing.width())/u,(whole?height:timing.height())/v));
        } finally { reader.dispose(); }
    }
    /** Only accept literal assignments. Do not run editor scripts or infer unbound runtime queries. */
    static Map<String,Object> withPlaceholders(Map<String,Object> doc,Map<String,Object> options) {
        Map<String,Object> defaults=new LinkedHashMap<>();
        var explicit=sub(options,"molang");
        for(String field:List.of("variable_placeholders","animation_variable_placeholders")) {
            if(!(doc.get(field) instanceof String source) || source.isBlank()) continue;
            require(source.length()<=65536,"Blockbench placeholder size limit");
            for(String line:source.split("[;\\r\\n]")) {
                Budget.poll();
                int equals=line.indexOf('=');
                if(equals<=0) continue;
                String key=line.substring(0,equals).strip().toLowerCase(Locale.ROOT);
                if(!key.matches("[a-z_][a-z0-9_]{0,63}") || explicit.containsKey(key)) continue;
                String value=line.substring(equals+1).strip();
                if(!value.matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")) continue;
                Double literal=num(value);
                var old=defaults.putIfAbsent(key,literal);
                require(old==null || old.equals(literal),"Conflicting Blockbench placeholder "+key+", bind it in molang");
                require(defaults.size()<=256,"Blockbench placeholder count limit");
            }
        }
        if(defaults.isEmpty()) return options;
        defaults.putAll(explicit);
        require(defaults.size()<=256,"Too many Molang parameters");
        var resolved=new LinkedHashMap<>(options);
        resolved.put("molang",defaults);
        return resolved;
    }

    private void blockbench(Map<String,Object> doc) throws IOException {
        scene.format=str(sub(doc,"meta"),"format_version","");
        require(scene.format.matches("[45]\\..*"),"Blockbench 4.x or 5.x required");
        mirrored=scene.format.startsWith("4.") && !flag(options,"raw_keyframes",false);
        kind=str(sub(doc,"meta"),"model_format","");
        var size=sub(doc,"resolution");
        for(var t:rows(doc,"textures")) texture(obj(t),get(size,"width",0),get(size,"height",0),false);
        for(var e:rows(doc,"elements")) {
            var part=obj(e);
            String id=str(part,"uuid","part"+parts.size());
            require(parts.put(id,part)==null && parts.size()<=5000,"Duplicate or excessive elements");
        }
        for(var g:rows(doc,"groups")) require(groups.put(str(obj(g),"uuid",""),obj(g))==null,
            "Duplicate group UUID");
        declaredGroups.addAll(groups.keySet());
        var outline=rows(doc,"outliner");
        for(Object n:outline.isEmpty()?parts.keySet():outline) visit(n,-1,0,new double[3],null);
        if(!visited.containsAll(parts.keySet())) scene.warnings.add("Elements outside the visible outliner were excluded");
        scene.excludedElements=(int)parts.keySet().stream().filter(k->!visited.contains(k) || excludedGroups.contains(k)).count();
        meshes.forEach(Runnable::run);
        String name=file.getFileName().toString();
        if(!sidecar(name.substring(0,name.length()-8))) {
            for(String id:groups.keySet()) if(!visited.contains(id)) excludedGroups.add(id);
            readAnimations(indexed(rows(doc,"animations")),withPlaceholders(doc,options),false);
        }
    }

    private static Map<String,Object> indexed(List<Object> clips) {
        var result=new LinkedHashMap<String,Object>();
        var identifiers=new HashSet<String>();
        require(clips.size()<=4096,"Animation library limit");
        for(Object clip:clips) {
            Budget.poll();
            Object key=obj(clip).get("name");
            require(key instanceof String s && !s.isBlank() && result.put(s,clip)==null,"Missing or duplicate clip "+key);
            if(obj(clip).containsKey("uuid")) {
                Object id=obj(clip).get("uuid");
                require(id instanceof String s && !s.isBlank() && identifiers.add(s),"Invalid or duplicate animation UUID "+id);
            }
        }
        return result;
    }

    /** Inventory a shared library before resolving bones or evaluating any expressions. */
    public List<String> sourceClips() throws IOException {
        String name=file.getFileName().toString();
        if(name.equals("courier.json")) return List.of("hover");
        boolean geo=name.endsWith(".geo.json");
        var doc=animationDocument(name.substring(0,name.length()-(geo?9:8)));
        if(doc!=null) {
            var clips=sub(doc,"animations");
            require(!clips.isEmpty(),"Animation sidecar is missing animations");
            return List.copyOf(clips.keySet());
        }
        return geo?List.of():List.copyOf(indexed(rows(inputs.document(file),"animations")).keySet());
    }

    private void readAnimations(Map<String,Object> library,Map<String,Object> settings,boolean gecko) {
        require(library.size()<=4096,"Animation library limit");
        scene.sourceClips=library.size();
        for(var e:library.entrySet()) {
            Budget.poll();
            String name=e.getKey();
            require(!name.isBlank() && name.chars().noneMatch(c->c==',' || Character.isISOControl(c)) &&
                e.getValue() instanceof Map,"Invalid animation entry "+name);
            scene.clipSources.putIfAbsent(name,sourceName);
        }
        if(RuntimeAnimation.enabled(settings)) {
            // Validate conflicts against this source's resolved editor placeholders, including mounted children.
            new Molang.Context(RuntimeAnimation.variables(sub(settings,"runtime_animation")),sub(settings,"molang"));
            for(String key:List.of("missing_bones","invalid_tracks","invalid_clips"))
                require("error".equals(settings.getOrDefault(key,"error")),"runtime_animation requires "+key+"=error");
        }
        if(diagnosing) {
            diagnostic=AnimationDiagnostics.scan(scene,library,settings,gecko,mirrored,excludedGroups,parts.keySet());
            return;
        }
        Map<String,Object> clips=library;
        if(AnimationPlan.selective(options)) {
            try {
                if("selected".equals(options.get("animation_import")))
                    for(String key:List.of("missing_bones","invalid_tracks","invalid_clips"))
                        require("error".equals(options.getOrDefault(key,"error")),
                            "animation_import=selected requires "+key+"=error");
                scene.importPlan=new AnimationPlan(library.keySet(),options,true);
            } catch(IllegalArgumentException failure) {
                throw new IllegalArgumentException(sourceName+" ["+scene.modelId+"]: "+failure.getMessage(),failure);
            }
            clips=new LinkedHashMap<>();
            for(String name:scene.importPlan.references.keySet()) clips.put(name,library.get(name));
            require(clips.size()<=256,"Animation clip limit including dependencies");
            int omitted=library.size()-clips.size();
            if(omitted>0) scene.warnings.addFirst((options.containsKey("import_clips")?"import_clips":"animation_import")
                +" selected "+clips.size()+" of "+library.size()+", excluded "+omitted+" clips, including "
                +library.keySet().stream().filter(n->!scene.importPlan.references.containsKey(n)).limit(4).toList());
        }
        if(clips.isEmpty()) return;
        if(gecko) Animation.gecko(scene,map("animations",clips),settings);
        else if(!AnimationPlan.staticOnly(options))
            Animation.blockbench(scene,List.copyOf(clips.values()),settings,mirrored,excludedGroups,parts.keySet());
    }

    private Map<String,Object> animationDocument(String stem) throws IOException {
        if(options.containsKey("animation_files")) {
            var files=rows(options,"animation_files");
            require(!options.containsKey("animation_file") && !files.isEmpty() && files.size()<=32,
                "Use 1..32 animation_files instead of animation_file");
            String conflict=str(options,"clip_conflict","error");
            require(Set.of("error","first","last").contains(conflict),"Unknown clip_conflict "+conflict);
            var merged=new LinkedHashMap<String,Object>();
            for(Object source:files) {
                require(source instanceof String,"Expected animation file name");
                var clips=sub(inputs.document(inputs.local(file.getParent(),source.toString())),"animations");
                require(!clips.isEmpty(),"Missing animations in "+source);
                for(var entry:clips.entrySet()) {
                    Budget.poll();
                    if(merged.containsKey(entry.getKey())) {
                        String issue="Duplicate clip "+entry.getKey()+" in "+source;
                        require(!conflict.equals("error"),issue);
                        scene.warnings.add(issue+" (using "+conflict+")");
                        if(conflict.equals("first")) continue;
                    }
                    scene.clipSources.put(entry.getKey(),source.toString());
                    merged.put(entry.getKey(),entry.getValue());
                    require(merged.size()<=4096,"Animation library limit");
                }
            }
            return map("animations",merged);
        }
        require(!options.containsKey("clip_conflict"),"clip_conflict requires animation_files");
        if(options.containsKey("animation_file")) {
            sourceName=str(options,"animation_file","");
            return inputs.document(inputs.local(file.getParent(),sourceName));
        }
        var doc=inputs.optionalDocument(inputs.local(file.getParent(),stem+".animation.json"));
        if(doc!=null) sourceName=stem+".animation.json";
        // Attachments have no independent catalog row. Journal both names even when neither exists.
        if(file.startsWith(inputs.root.resolve("blueprints"))) {
            var plural=inputs.optionalDocument(inputs.local(file.getParent(),stem+".animations.json"));
            require(doc==null || plural==null,"Ambiguous animation sidecars for "+stem+", specify animation_file");
            if(plural!=null) {
                sourceName=stem+".animations.json";
                return plural;
            }
        }
        return doc;
    }

    private boolean sidecar(String stem) throws IOException {
        var names=sub(options,"bone_aliases");
        require(names.size()<=5000,"Too many bone aliases");
        var aliases=new LinkedHashMap<String,Integer>();
        names.forEach((alias,target)->{
            Budget.poll();
            require(!alias.isBlank() && target instanceof String && !target.toString().isBlank(),"Invalid alias "+alias);
            int bone=scene.bone(target.toString());
            require(!scene.neverRender.get(bone),"Alias targets neverRender hierarchy "+target);
            aliases.put(alias,bone);
        });
        scene.aliases.putAll(aliases);
        for(Object name:rows(options,"initially_hidden")) {
            require(name instanceof String,"Invalid initially_hidden selector");
            int bone=scene.bone(name.toString());
            require(!scene.neverRender.get(bone),"Cannot toggle neverRender hierarchy "+name);
            scene.initiallyHidden.set(bone);
        }
        var doc=animationDocument(stem);
        if(doc==null) return false;
        require(scene.blockTextures==null,"native_block_textures is static and cannot use an animation sidecar");
        var library=sub(doc,"animations");
        require(!library.isEmpty(),"Animation sidecar is missing animations");
        readAnimations(library,options,true);
        return true;
    }
    // A hidden branch may contain inline groups absent from the top-level group table.
    // Remember their UUIDs so a stale name cannot redirect a track to a visible sibling.
    private void exclude(Map<String,Object> group,int depth) {
        inputs.budget.check();
        require(depth<=128,"Hierarchy too deep");
        String id=str(group,"uuid","");
        if(!id.isEmpty() && !excludedGroups.add(id)) return;
        if(group.containsKey("children") || Set.of("group","armature","armature_bone").contains(str(group,"type","")))
            declaredGroups.add(id);
        for(Object child:rows(group,"children")) {
            if(child instanceof String key) {
                if(groups.containsKey(key)) exclude(groups.get(key),depth+1);
            } else exclude(obj(child),depth+1);
        }
    }
    private void visit(Object node,int parent,int depth,double[] shift,String armature) {
        inputs.budget.check();
        require(depth<=128,"Hierarchy too deep");
        var raw=node instanceof String s ? parts.getOrDefault(s,groups.get(s)) : obj(node);
        require(raw!=null,"Unknown outliner entry "+node);
        String id=str(raw,"uuid","group"+scene.bones.size());
        require(visited.add(id),"Duplicate outliner entry "+id);
        var e=new LinkedHashMap<>(groups.getOrDefault(id,Map.of()));
        e.putAll(parts.getOrDefault(id,Map.of()));
        e.putAll(raw);
        boolean hidden=!flag(e,"visibility",true);
        boolean keepGroup=flag(options,"retain_hidden",false) && (e.containsKey("children")
            || Set.of("group","armature","armature_bone").contains(str(e,"type","")));
        if(hidden && !keepGroup || !flag(e,"export",true)) {
            exclude(e,depth);
            scene.warnings.add("Hidden or non-exported element "+id);
            return;
        }
        String type=str(e,"type",e.containsKey("children")?"group":"cube");
        var pivot=xyz(e,type.equals("locator") || type.equals("null_object")?"position":"origin");
        for(int j=0;j<3;j++) pivot[j]+=shift[j];
        var angles=xyz(e,"rotation");
        if(Set.of("group","armature","armature_bone").contains(type)) {
            declaredGroups.add(id);
            int index=scene.bones.size();
            require(index<5000,"Too many bones");
            if(type.equals("armature")) {
                armature=id;
                weights.put(id,new LinkedHashMap<>());
                pivot=new double[3]; angles=new double[3];
            }
            if(type.equals("armature_bone")) {
                require(armature!=null,"Armature bone outside armature");
                weights.get(armature).put(index,sub(e,"vertex_weights"));
            }
            if(hidden && !options.containsKey("initially_hidden")) scene.initiallyHidden.set(index);
            scene.bones.add(new Bone(id,str(e,"name",id),parent,pivot,angles));
            for(Object child:rows(e,"children"))
                visit(child,index,depth+1,type.equals("armature_bone")?pivot:new double[3],armature);
            return;
        }
        if(parent<0 && root<0) {
            root=scene.bones.size();
            scene.bones.add(new Bone("$root","root",-1,new double[3],new double[3]));
        }
        int bone=parent<0?root:parent;
        switch(type) {
            case "cube" -> {
                require(Arrays.equals(shift,new double[3]),"Cube under relative armature bone");
                cube(e,bone,null);
            }
            case "mesh" -> {
                var origin=pivot; var rotation=angles; var table=weights.get(armature);
                meshes.add(()->mesh(e,bone,origin,rotation,table));
            }
            case "locator","null_object" -> {
                require(!e.containsKey("ik_target") || str(e,"ik_target","").isEmpty(),"Bake IK before export: "+str(e,"name",id)+" targets "+str(e,"ik_target",""));
                scene.locators.add(new Locator(str(e,"name",id),bone,pivot,angles));
            }
            case "camera","bounding_box","reference_image" -> scene.warnings.add("Excluded helper "+id);
            default -> throw new IllegalArgumentException("Unsupported element "+type);
        }
    }
    private int textureIndex(Object ref) {
        String key=ref.toString().replaceFirst("^#","");
        if(slots.containsKey(key)) return slots.get(key);
        int index=integer(key);
        require(index>=0 && index<scene.textures.size(),"Unknown texture "+ref);
        return index;
    }
    private double coordinate(int index,double value,int axis) {
        var t=scene.textures.get(index);
        double pixel=value*(axis==0?t.uScale():t.vScale());
        double edge=axis==0?t.pixels().getWidth():t.pixels().getHeight()/t.frames();
        if((pixel<0 || pixel>edge) && !scene.warnings.contains("UV clamped to image"))
            scene.warnings.add("UV clamped to image");
        return Math.clamp(pixel,0,edge);
    }
    private static boolean apart(double[] n,double[] o,double[] r,double[] s) {
        double dot=0,len=0,test=0;
        for(int i=0;i<3;i++) { double d=o[i]-n[i]; dot+=d*(r[i]-n[i]); len+=d*d; }
        for(int i=0;i<3;i++) {
            double x=n[i]+(o[i]-n[i])*(len==0?0:dot/len);
            test+=(x-r[i])*(s[i]-x);
        }
        return test>0;
    }
    private void mesh(Map<String,Object> e,int bone,double[] origin,double[] angles,
                      Map<Integer,Map<String,Object>> table) {
        var vertices=sub(e,"vertices");
        require(vertices.size()<=65535,"Excessive mesh vertices");
        var turn=Affine.rotation(new double[3],angles);
        String id=str(e,"uuid","");
        String prefix=id.substring(0,Math.min(6,id.length()))+":";
        var owners=new HashMap<String,Integer>();
        if(table!=null) for(var entry:table.entrySet()) {
            inputs.budget.check();
            entry.getValue().forEach((k,v)->{
                var key=k.startsWith(prefix)?k.substring(prefix.length()):k;
                if(vertices.containsKey(key) && num(v)>0)
                    require(owners.put(key,entry.getKey())==null,"Blended vertex weights on "+id);
            });
        }
        Animation.Pose bind=null;
        if(!owners.isEmpty()) {
            bind=new Animation.Pose(scene);
            Animation.bind().pose(scene,0,bind);
        }
        for(var value:sub(e,"faces").values()) {
            inputs.budget.check();
            var face=obj(value);
            require(!face.containsKey("material_instance"),"Unsupported material_instance");
            var names=rows(face,"vertices");
            int n=names.size();
            require(n>=3 && n<=4,"Triangulate non-triangle/quad face in "+id);
            if(!flag(face,"enabled",true)) continue;
            require(face.get("texture")!=null,"Untextured mesh face in "+id);
            int image=textureIndex(face.get("texture"));
            int owner=owners.getOrDefault(names.getFirst(),bone);
            double[][] points=new double[n][3],uv=new double[n][2];
            for(int j=0;j<n;j++) {
                String key=names.get(j).toString();
                require(owners.getOrDefault(key,bone)==owner,"Mesh face spans multiple bones");
                var v=vec(vertices.get(key),3);
                var st=vec(sub(face,"uv").get(key),2);
                for(int i=0;i<2;i++) uv[j][i]=coordinate(image,st[i],i);
                for(int i=0;i<3;i++) points[j][i]=Affine.dot(turn,4*i,v)+origin[i];
                if(owner!=bone) {
                    var delta=new double[3];
                    for(int i=0;i<3;i++) delta[i]=Affine.dot(bind.matrix,bone*12+4*i,points[j])-bind.matrix[owner*12+4*i+3];
                    for(int i=0;i<3;i++) {
                        points[j][i]=0;
                        for(int k=0;k<3;k++) points[j][i]+=bind.matrix[owner*12+4*k+i]*delta[k];
                    }
                }
            }
            int[] order={0,1,2,3};
            if(n==4 && apart(points[1],points[2],points[0],points[3])) order=new int[]{2,0,1,3};
            else if(n==4 && apart(points[0],points[1],points[2],points[3])) order=new int[]{0,2,1,3};
            for(int j=2;j<n;j++) {
                int a=order[0],b=order[j-1],d=order[j];
                require(scene.triangles.size()<32000,"Triangle limit");
                var material=new Face(image,new double[]{uv[a][0],uv[a][1],uv[b][0],uv[b][1],uv[d][0],uv[d][1]},0);
                scene.triangles.add(new Triangle(owner,new double[][]{points[a],points[b],points[d]},material,
                    emissive.contains(image) || get(e,"light_emission",0)>0));
                if(options.containsKey("visual_components")) scene.elements.put(scene.triangles.getLast(),e);
            }
        }
    }
    private static double[] mirror(double[] a,boolean rotation) {
        a[0]*=-1; if(rotation) a[1]*=-1; return a;
    }
    private List<Object> parentFirst(List<Object> bones) {
        require(bones.size()<=5000,"Too many bones");
        var names=new HashSet<String>();
        boolean ordered=true;
        for(Object raw:bones) {
            inputs.budget.check();
            var bone=obj(raw);
            String id=str(bone,"name",""),parent=str(bone,"parent","");
            if(!parent.isEmpty() && !names.contains(parent)) ordered=false;
            require(!id.isBlank() && names.add(id),"Invalid bone "+id);
        }
        if(ordered) return bones;
        // Match the previous source-order passes without repeatedly scanning blocked descendants.
        // Children before their parent wait one pass. Later siblings are eligible immediately.
        var waiting=new HashMap<String,List<Integer>>();
        var ready=new PriorityQueue<Integer>();
        var next=new PriorityQueue<Integer>();
        for(int i=0;i<bones.size();i++) {
            String parent=str(obj(bones.get(i)),"parent","");
            if(parent.isEmpty()) ready.add(i);
            else {
                if(!names.contains(parent)) throw new IllegalArgumentException("Missing parent "+parent);
                waiting.computeIfAbsent(parent,k->new ArrayList<>(1)).add(i);
            }
        }
        var result=new ArrayList<Object>(bones.size());
        while(!ready.isEmpty()) {
            inputs.budget.check();
            int i=ready.remove();
            var bone=obj(bones.get(i));
            result.add(bone);
            for(int child:waiting.getOrDefault(str(bone,"name",""),List.of()))
                (child>i?ready:next).add(child);
            if(ready.isEmpty()) { var swap=ready; ready=next; next=swap; }
        }
        require(result.size()==bones.size(),"Cyclic hierarchy or missing parent");
        return result;
    }
    private void bedrock(Map<String,Object> doc,String stem) throws IOException {
        scene.format="Bedrock "+str(doc,"format_version","");
        var matches=rows(doc,"minecraft:geometry").stream().map(Data::obj).filter(g->!options.containsKey("geometry")
            || options.get("geometry").equals(sub(g,"description").get("identifier"))).toList();
        require(matches.size()==1,"Select a unique geometry");
        var geom=matches.getFirst();
        var d=sub(geom,"description");
        if(scene.blockTextures==null)
            texture(map("path",str(options,"texture",stem+".png")),get(d,"texture_width",16),get(d,"texture_height",16),true);
        else {
            require(get(d,"texture_width",16)==16 && get(d,"texture_height",16)==16,
                "Block texture UVs use a 16 by 16 logical canvas");
            // A coordinate plane for the common UV reader. No pixels are exported.
            scene.textures.add(new Texture(new BufferedImage(16,16,BufferedImage.TYPE_INT_ARGB),1,1,1,0));
        }
        // The legacy intermediate cache stores baked cubes without their source UUIDs.
        // Final product caching still applies to these opted-in imports.
        if(geometryCache==null || keepSources || scene.blockTextures!=null)
            bedrockBones(geom);
        else {
            String key=BedrockGeometry.key(sourceName,inputs.dependencies.get(sourceName),options,scene.textures.getFirst());
            geometryHit=BedrockGeometry.restore(geometryCache.geometry(key),scene,inputs.budget);
            if(!geometryHit) {
                int firstWarning=scene.warnings.size();
                bedrockBones(geom);
                BedrockGeometry.save(geometryCache,key,scene,firstWarning,inputs.budget);
            }
        }
        if(!sidecar(stem)) {
            require(!options.containsKey("import_clips"),"import_clips requires an animation file");
            readAnimations(Map.of(),options,true);
        }
    }
    private void bedrockBones(Map<String,Object> geom) {
        var indices=new HashMap<String,Integer>();
        for(var raw:parentFirst(rows(geom,"bones"))) {
            inputs.budget.check();
            var b=obj(raw); String parent=str(b,"parent",""),name=str(b,"name","");
            int index=scene.bones.size();
            require(!b.containsKey("poly_mesh") && !b.containsKey("texture_meshes"),"Unsupported Bedrock mesh");
            scene.bones.add(new Bone(name,name,indices.getOrDefault(parent,-1),
                mirror(xyz(b,"pivot"),false),mirror(xyz(b,"rotation"),true)));
            indices.put(name,index);
            require(!b.containsKey("bind_pose_rotation") && !flag(b,"reset",false),
                "Unsupported Bedrock bind_pose_rotation/reset on "+name);
            int parentIndex=scene.bones.get(index).parent();
            if(flag(b,"neverRender",false) || parentIndex>=0 && scene.neverRender.get(parentIndex)) {
                scene.neverRender.set(index);
                scene.warnings.add("Skipped neverRender hierarchy "+name);
            } else {
                for(var c:rows(b,"cubes")) cube(obj(c),index,b);
                sub(b,"locators").forEach((label,value)->{
                    var spot=value instanceof Map?obj(value):map("offset",value);
                    scene.locators.add(new Locator(label,index,mirror(xyz(spot,"offset"),false),
                        mirror(xyz(spot,"rotation"),true)));
                });
            }
        }
    }
    private String extentContext(Map<String,Object> e,int parent,boolean geo,int axis,double inflate,double stretch) {
        var b=scene.bones.get(parent);
        return "model="+file.getFileName()+" bone="+b.name()+" ("+b.id()+") element="+str(e,"name","cube")
            +" ("+str(e,"uuid","#"+scene.boxes.size())+") axis="+"xyz".charAt(axis)
            +(geo?" origin="+e.get("origin")+" size="+e.get("size"):" from="+e.get("from")+" to="+e.get("to"))
            +" inflate="+inflate+" stretch="+stretch;
    }
    // Local reflections change the outward normal and the two texture basis
    // directions independently. Keep the canonical winding for all backends.
    // X/Z faces use ±Z or ±X and -Y. Y faces use X and ±Z.
    private static int reflect(int side,int mask,int turn,double[] uv) {
        int axis=side/2;
        boolean x=(mask&1)!=0,y=(mask&2)!=0,z=(mask&4)!=0;
        boolean u=axis==1?x:x^z,v=axis==1?y^z:y;
        if((turn&1)==0?u:v) { double t=uv[0]; uv[0]=uv[2]; uv[2]=t; }
        if((turn&1)==0?v:u) { double t=uv[1]; uv[1]=uv[3]; uv[3]=t; }
        return side^((mask>>axis)&1);
    }
    private void cube(Map<String,Object> e,int parent,Map<String,Object> bone) {
        int firstCube=scene.boxes.size();
        boolean geo=bone!=null;
        double[] pivot=geo?mirror(vec(e.getOrDefault("pivot",bone.getOrDefault("pivot",List.of(0,0,0))),3),false):xyz(e,"origin");
        double[] angles=xyz(e,"rotation"), a=vec(e.get(geo?"origin":"from"),3), size=vec(e.get(geo?"size":"to"),3);
        double[] s=e.containsKey("stretch")?xyz(e,"stretch"):new double[]{1,1,1},half=new double[3];
        double inflate=get(e,"inflate",geo?get(bone,"inflate",0):0);
        int reflected=0;
        for(int i=0;i<3;i++) {
            if(!geo) size[i]-=a[i];
            a[i]+=size[i]*.5;
            // Both stages are signed. An inverted endpoint and a negative
            // stretch can cancel. The Bedrock coordinate conversion is separate.
            double h=size[i]*.5+inflate;
            half[i]=h*s[i];
            if(half[i]<0) {
                String where=extentContext(e,parent,geo,i,inflate,s[i])+" half="+half[i];
                if(s[i]>0 && h>=-1e-6 && half[i]>=-1e-6) {
                    half[i]=0;
                    scene.roundedAxes++;
                    scene.warnings.add("Rounded near-zero extent to plane: "+where);
                } else {
                    require(compatibleGeometry,"Inverted extent: "+where
                        +". Fix the signed size, inflate or stretch, or use geometry_mode=compatible for a reflected solid");
                    reflected|=1<<i;
                    half[i]=-half[i];
                    scene.reflectedAxes++;
                    scene.warnings.add("Reflected extent with outward winding and remapped face UV: "+where);
                }
            }
        }
        if(geo) { mirror(angles,true); mirror(a,false); }
        if(flag(e,"rescale",false)) for(int axis=0;axis<3;axis++) {
            double t=Math.toRadians(angles[axis]), k=1/Math.max(Math.abs(Math.cos(t)),Math.abs(Math.sin(t)));
            for(int i=0;i<3;i++) if(i!=axis) { half[i]*=k; a[i]=pivot[i]+(a[i]-pivot[i])*k; }
        }
        Object raw=geo?e.getOrDefault("uv",List.of(0,0)):e.getOrDefault("faces",Map.of());
        inputs.budget.check();
        if(!geo && obj(raw).isEmpty() && flag(e,"box_uv",false)) raw=e.getOrDefault("uv_offset",List.of(0,0));
        boolean box=raw instanceof List;
        var faces=box?unfold(vec(raw,2),size,geo?flag(e,"mirror",flag(bone,"mirror",false)):flag(e,"mirror_uv",false)):obj(raw);
        Face[] result=new Face[6];
        boolean glow=true,any=false,lit=false;
        StringJoiner missing=null;
        for(int i=0;i<6;i++) {
            Object value=faces.get(SIDES.get(geo && !box && i<2?i^1:i));
            if(value==null) continue;
            var face=obj(value);
            if(scene.blockTextures==null)
                require(!face.containsKey("material_instance"),"Unsupported material_instance");
            Object ref=geo||box?0:face.get("texture");
            if(!flag(face,"enabled",true)) continue;
            if(ref==null) {
                // Explicit null turns the face off. A missing field needs a
                // diagnostic. Keep every direction together on its own cube.
                if(!face.containsKey("texture")) {
                    if(missing==null) missing=new StringJoiner(", ");
                    missing.add(SIDES.get(i));
                }
                continue;
            }
            if(Boolean.FALSE.equals(ref) && Set.of("bedrock","bedrock_block","bedrock_old","modded_entity","skin","geckolib_model").contains(kind)) ref=0;
            if(Boolean.FALSE.equals(ref) || "-1".equals(ref.toString())) { scene.warnings.add("Untextured cube face"); continue; }
            int index=textureIndex(ref);
            require(index>=0 && index<scene.textures.size(),"Unknown texture "+ref);

            double[] uv;
            if(geo && !box) {
                double[] from=vec(face.get("uv"),2),span=face.containsKey("uv_size")?vec(face.get("uv_size"),2)
                    :new double[]{Math.abs(size[i<2?2:0]),Math.abs(size[i/2==1?2:1])};
                double u=from[0],v=from[1],x=u+span[0],y=v+span[1];
                uv=i/2==1?new double[]{x,y,u,v}:new double[]{u,v,x,y};
            } else uv=vec(face.get("uv"),4);
            for(int k=0;k<4;k++) uv[k]=coordinate(index,uv[k],k%2);
            int angle=integer(face.getOrDefault(geo?"uv_rotation":"rotation",0));
            require(angle%90==0,"UV rotation must be a multiple of 90");
            int turn=Math.floorMod(angle/90,4);
            int side=reflected==0?i:reflect(i,reflected,turn,uv);
            result[side]=new Face(index,uv,turn);
            if(scene.blockTextures!=null) {
                require(geo && !box,"Block textures require explicit per-face UVs");
                scene.blockTextures.bind(result[side],str(face,"material_instance",""));
            }
            any=true; lit|=emissive.contains(index); glow&=emissive.contains(index);
        }
        if(missing!=null) scene.warnings.add("Missing cube face texture on "+str(e,"name","cube")+" ("+missing+")");
        boolean nativeOnly="native".equals(options.get("backend"));
        boolean paired=options.containsKey("native_variant");
        Object rawLight=e.getOrDefault("light_emission",0);
        if(nativeOnly || paired) require(rawLight instanceof Number n && n.doubleValue()>=0 &&
            n.doubleValue()<=15 && n.doubleValue()==Math.rint(n.doubleValue()),
            "Expected integer light_emission in 0..15 on "+str(e,"name","cube"));
        double emission=num(rawLight);
        boolean full="emissive".equals(options.get("lighting"));
        // The paired encoders share a single scene. A Ray box cannot carry
        // face-level emission. Never silently demote bright faces to level 1..14.
        require(nativeOnly || !lit || glow || full || (paired?emission==15:emission>0),
            "Mixed emissive and ordinary faces on cube require backend=native or a fully lit cube");
        if(!any) scene.warnings.add("No textured faces on "+str(e,"name","cube"));
        if(any) {
            for(int i=0;i<3;i++) if(half[i]==0 && (half[(i+1)%3]==0 || half[(i+2)%3]==0
                || result[2*i]==null && result[2*i+1]==null))
                throw new IllegalArgumentException("No textured surface of nonzero area: "
                    +extentContext(e,parent,geo,i,inflate,s[i]));
            if(Geometry.thin(half)) scene.thinCubes++;
            if(nativeOnly && lit && !glow) for(int axis=0;axis<3;axis++) if(half[axis]==0) {
                // Only the two sides perpendicular to the zero axis have area. Edge
                // artwork must not manufacture an empty partition or mask the back face.
                lit=false;
                glow=true;
                for(int i=0;i<6;i++) if(result[i]!=null) {
                    if(i/2!=axis) result[i]=null;
                    else {
                        boolean bright=emissive.contains(result[i].image());
                        lit|=bright;
                        glow&=bright;
                    }
                }
                break;
            }
            var transform=Affine.rotation(pivot,angles);
            if(nativeOnly && lit && !glow && emission<15 && !full) {
                // Vanilla has one light floor per element. Partition faces before planning
                // so both elements keep one transform, bone, controller and LOD decision.
                Face[] bright=new Face[6];
                for(int i=0;i<6;i++) if(result[i]!=null && emissive.contains(result[i].image())) {
                    bright[i]=result[i];
                    result[i]=null;
                }
                scene.nativeLights.put(scene.boxes.size(),new NativeLight((int)emission,true));
                scene.boxes.add(new Box(parent,a,half,transform,result,emission>0));
                scene.nativeLights.put(scene.boxes.size(),new NativeLight(15,true));
                scene.boxes.add(new Box(parent,a,half,transform,bright,true));
            } else {
                if(!glow && emission>0 && emission<15 && emission==Math.rint(emission))
                    scene.nativeLights.put(scene.boxes.size(),new NativeLight((int)emission,false));
                scene.boxes.add(new Box(parent,a,half,transform,result,glow||emission>0));
            }
        }
        if(keepSources)
            for(int i=firstCube;i<scene.boxes.size();i++) scene.elements.put(scene.boxes.get(i),e);
        require(scene.boxes.size()<=5000,"Too many cubes");
    }
    private static Map<String,Object> unfold(double[] uv,double[] size,boolean mirror) {
        double u=uv[0],v=uv[1],w=Math.floor(size[0]+1e-7),h=Math.floor(size[1]+1e-7),d=Math.floor(size[2]+1e-7);
        double x=u+d,y=v+d;
        double[][] rect={{u,y,x,y+h},{x+w,y,x+w+d,y+h},{x+w,y,x,v},{x+2*w,v,x+w,y},
                         {x+d+w,y,x+d+2*w,y+h},{x,y,x+w,y+h}};
        var out=map();
        for(int i=0;i<6;i++) {
            var r=rect[i];
            if(mirror) { double t=r[0]; r[0]=r[2]; r[2]=t; }
            out.put(SIDES.get(mirror && i<2?i^1:i),map("uv",values(r)));
        }
        return out;
    }
    private void courier(Map<String,Object> doc) {
        scene.format="legacy";
        var data=rows(doc,"boxes");
        require(!data.isEmpty() && data.size()<=5000,"Invalid palette");
        var image=new BufferedImage(data.size(),1,BufferedImage.TYPE_INT_ARGB);
        for(int i=0;i<3;i++) {
            String id=List.of("body","left_wing","right_wing").get(i);
            scene.bones.add(new Bone(id,id,i==0?-1:0,new double[]{i==0?0:i==1?-3:3,-.5,0},new double[3]));
        }
        for(int i=0;i<data.size();i++) {
            var b=list(data.get(i)); int g=integer(b.get(3));
            String color=b.get(2).toString();
            int slot=slots.computeIfAbsent(color,key->slots.size());
            image.setRGB(slot,0,0xff000000|Integer.parseInt(color,16));
            var faces=new Face[6]; Arrays.fill(faces,new Face(0,new double[]{slot,0,slot+1,1},0));
            scene.boxes.add(new Box(g==1||g==2?g:0,vec(b.get(0),3),vec(b.get(1),3),Affine.rotation(new double[3],new double[3]),faces,g==3));
        }
        scene.textures.add(new Texture(image,1,1,1,0));
        scene.sourceClips=1;
        scene.clipSources.put("hover",sourceName);
        Animation.courier(scene);
        if(diagnosing) diagnostic=AnimationDiagnostics.scan(scene,map("hover",map()),options,false,false,Set.of(),Set.of());
    }
}

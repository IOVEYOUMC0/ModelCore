package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** Decisions are indexed by original cube, including folded descendants. No change to the shared scene. */
public final class NativeGeometry {
    private NativeGeometry() {}
    public static final int MAX_LEVELS=4;
    static boolean needsSources(Map<String,Object> options) {
        if(!options.containsKey("geometry_lod")) return false;
        var cfg=sub(options,"geometry_lod");
        return flag(cfg,"enabled",false) && rows(cfg,"levels").stream().anyMatch(r->obj(r).containsKey("exclude_elements"));
    }
    public static void validate(Map<String,Object> options) {
        flag(options,"cull",false);
        if(!options.containsKey("geometry_lod")) return;
        var cfg=sub(options,"geometry_lod");
        require(Set.of("enabled","level","hysteresis","protect","levels").containsAll(cfg.keySet()),"Unknown geometry_lod option");
        require(integer(cfg.getOrDefault("level",0))==0,"geometry_lod.level must be 0 when building a pack");
        if(!flag(cfg,"enabled",false)) return;
        require("native".equals(options.get("backend")) || options.containsKey("native_variant"),
            "geometry_lod requires Native or a Native variant");
        validateLevels(cfg);
    }
    private static void validateLevels(Map<String,Object> cfg) {
        double margin=get(cfg,"hysteresis",0);
        var levels=rows(cfg,"levels");
        require(margin>=0 && !levels.isEmpty() && levels.size()<=MAX_LEVELS,"geometry_lod requires 1..4 levels and nonnegative hysteresis");
        double previous=0;
        for(var raw:levels) {
            var row=obj(raw);
            require(Set.of("distance","exclude","exclude_elements","auto","max_size").containsAll(row.keySet()),"Unknown geometry_lod level option");
            if(row.containsKey("exclude_elements")) {
                var entries=rows(row,"exclude_elements");
                require(!entries.isEmpty() && entries.size()<=1024,"Expected 1..1024 geometry_lod exclude_elements");
            }
            double d=get(row,"distance",0);
            require(d<=256 && d>previous+(previous==0?margin:2*margin),"geometry_lod distances must increase without overlapping hysteresis");
            previous=d;
            boolean auto=!rows(row,"auto").isEmpty();
            require(auto==row.containsKey("max_size") && (!auto || get(row,"max_size",0)>0),
                "geometry_lod automatic reduction requires auto roots and positive max_size in pixels");
        }
    }
    private static BitSet bones(Scene scene,List<Object> names) {
        var result=new BitSet();
        require(names.size()<=256,"Too many geometry_lod selectors");
        for(var raw:names) {
            require(raw instanceof String s && !s.isBlank(),"Expected geometry_lod bone name");
            int b=scene.bone((String)raw);
            require(!result.get(b),"Duplicate geometry_lod bone "+raw);
            result.set(b);
        }
        return result;
    }
    private static BitSet subtree(Scene scene,BitSet roots) {
        for(int i=0;i<scene.bones.size();i++) {
            int parent=scene.bones.get(i).parent();
            if(parent>=0 && roots.get(parent)) roots.set(i);
        }
        return roots;
    }
    static List<Object> prepare(Scene scene,Map<String,Object> options,List<Geometry> geometry,List<Object> full,
                                Map<String,Object> model,Map<String,Object> report,Budget budget) {
        boolean cull=flag(options,"cull",false);
        var cfg=sub(options,"geometry_lod");
        boolean lod=flag(cfg,"enabled",false);
        if(!cull && !lod) return full;
        if(lod) validateLevels(cfg);
        var levels=lod?rows(cfg,"levels"):List.of();
        var explicitlyProtected=lod?bones(scene,rows(cfg,"protect")):new BitSet();
        var protect=(BitSet)explicitlyProtected.clone();
        var selectors=needsSources(options)?new CubeSelectors(scene):null;
        if(lod && (options.containsKey("runtime_bones") || options.containsKey("runtime_locators")))
            protect.or(NativeControls.protectedBones(scene,options));
        var candidates=cull?candidates(scene,geometry,full,budget):List.<Candidate>of();
        var stats=new ArrayList<Object>();
        var omitted=new BitSet();
        List<Object> base=full;
        int selected=integer(cfg.getOrDefault("level",0));
        require(selected>=0 && selected<=levels.size(),"Invalid geometry_lod level");
        for(int level=0;level<=levels.size();level++) {
            budget.check();
            var row=level==0?map():obj(levels.get(level-1));
            var exclude=bones(scene,rows(row,"exclude"));
            var auto=subtree(scene,bones(scene,rows(row,"auto")));
            double size=get(row,"max_size",0);
            var conflicts=(BitSet)exclude.clone();
            conflicts.and(protect);
            if(selectors!=null && row.containsKey("exclude_elements")) {
                var at="geometry_lod.levels["+(level-1)+"].exclude_elements";
                // An author may simplify the surface on a writable bone. Keep at
                // least one cube on every protected bone, plus every locator.
                var remaining=new int[scene.bones.size()];
                for(int i=0;i<geometry.size();i++) if(!omitted.get(i)) remaining[scene.boxes.get(i).bone()]++;
                for(var target:rows(row,"exclude_elements")) {
                    budget.check();
                    for(int i:selectors.resolve(target,at)) {
                        int b=scene.boxes.get(i).bone();
                        require(!omitted.get(i),at+" repeated cube "+target);
                        require(!explicitlyProtected.get(b) && (!protect.get(b) || --remaining[b]>0),
                            at+" would remove protected geometry "+target);
                        omitted.set(i);
                    }
                }
            }
            for(int i=0;i<geometry.size();i++) {
                int b=scene.boxes.get(i).bone();
                var g=geometry.get(i);
                if(exclude.get(b) || auto.get(b) && 2*Geometry.extent(g.bounds)<=size) {
                    if(protect.get(b)) conflicts.set(b);
                    else omitted.set(i);
                }
            }
            if(!conflicts.isEmpty()) scene.warnings.add("geometry_lod "+level+" protects excluded bones "+
                conflicts.stream().mapToObj(i->scene.bones.get(i).name()).toList());
            int kept=full.size()-omitted.cardinality();
            require(kept>0,"geometry_lod removed all geometry at "+level);
            byte[] masks=new byte[full.size()];
            int original=0;
            for(int i=0;i<full.size();i++) {
                if(omitted.get(i)) masks[i]=-1;
                else original+=sub(obj(full.get(i)),"faces").size();
            }
            if(cull) hide(scene,candidates,masks,budget);
            var output=filter(full,masks);
            int count=0,exported=0;
            for(Object e:output) {
                int faces=sub(obj(e),"faces").size();
                count+=faces;
                if(faces>0) exported++;
            }
            require(count>0,"Native level has no faces: "+level);
            if(level==selected) {
                base=output;
                if(cull) report.put("cull",map("enabled",true,"removed_faces",original-count,
                    "original_faces",original,"retained_faces",count,
                    "eligible_cubes",candidates.size(),"reason",scene.reflectedAxes>0?"reflected_geometry":
                        count==original?"no_safe_candidates":"opaque_same_rigid_box"));
            }
            stats.add(map("distance",get(row,"distance",0),"cubes",kept,"exported_cubes",exported,"faces",count,
                "culled_faces",original-count,"automatic",!auto.isEmpty(),"mask",Base64.getEncoder().encodeToString(masks)));
        }
        if(lod) {
            require(selected==0 || !report.containsKey("native_motion"),"Cannot truncate Native part indices");
            if(cull || selected!=0) model.put("_unculled",full);
            report.put("geometry_lod",map("version",1,"level",selected,"hysteresis",get(cfg,"hysteresis",0),
                "levels",stats,"remaining_cubes",base.size(),"removed_cubes",full.size()-base.size()));
        }
        return base;
    }
    /** Drop empty shells only after indexing the rig, at the point of writing an item. */
    public static List<Object> visible(List<Object> elements) {
        return elements.stream().filter(e->!obj(obj(e).get("faces")).isEmpty()).toList();
    }
    /** The mask uses -1 for a removed cube and one bit per hidden face otherwise. */
    public static List<Object> filter(List<Object> full,byte[] masks) {
        require(full.size()==masks.length,"Invalid geometry_lod mask length");
        var out=new ArrayList<Object>();
        for(int i=0;i<full.size();i++) {
            int mask=masks[i];
            if(mask==-1) continue;
            require(mask>=0 && mask<64,"Invalid Native face mask");
            if(mask==0) { out.add(full.get(i)); continue; }
            var element=new LinkedHashMap<>(obj(full.get(i)));
            var faces=new LinkedHashMap<>(sub(element,"faces"));
            for(int side=0;side<6;side++) if((mask&(1<<side))!=0)
                require(faces.remove(Scene.SIDES.get(side))!=null,"Missing culled face");
            element.put("faces",faces);
            out.add(element);
        }
        return out;
    }
    private static boolean solid(Scene scene,Geometry g,Map<Integer,Boolean> opaque,Budget budget) {
        if(g.glow || Geometry.thin(g.half)) return false;
        for(int i=0;i<3;i++) for(int j=0;j<3;j++) if(g.axes[4*i+j]!=(i==j?1:0)) return false;
        for(var face:g.faces) {
            if(face==null) return false;
            if(!opaque.computeIfAbsent(face.image(),id->{
                var t=scene.textures.get(id);
                if(t.frames()!=1 || !t.animation().isEmpty()) return false;
                var image=t.pixels();
                if(!image.getColorModel().hasAlpha()) return true;
                var pixels=new int[image.getWidth()];
                for(int y=0;y<image.getHeight();y++) {
                    budget.check();
                    image.getRGB(0,y,pixels.length,1,pixels,0,pixels.length);
                    for(int p:pixels) if((p>>>24)!=255) return false;
                }
                return true;
            })) return false;
        }
        return true;
    }
    private record Candidate(int index,int bone,double[] box) {}
    // Source bone, not a folded rig group, defines the conservative rigid boundary.
    // Test the actual exported coordinates rounded to client floats.
    private static List<Candidate> candidates(Scene scene,List<Geometry> geometry,List<Object> full,Budget budget) {
        // The reader records reflected axes per scene, without per-cube provenance.
        if(scene.reflectedAxes>0) return List.of();
        var opaque=new HashMap<Integer,Boolean>();
        var boxes=new ArrayList<Candidate>();
        for(int i=0;i<full.size();i++) {
            budget.check();
            if(!solid(scene,geometry.get(i),opaque,budget)) continue;
            var element=obj(full.get(i));
            double[] lo=xyz(element,"from"),hi=xyz(element,"to");
            var box=new double[6];
            boolean volume=true;
            for(int j=0;j<3;j++) {
                box[j]=(float)lo[j]; box[j+3]=(float)hi[j];
                volume&=box[j]<box[j+3];
            }
            if(volume) boxes.add(new Candidate(i,scene.boxes.get(i).bone(),box));
        }
        boxes.sort(Comparator.comparingInt(Candidate::bone).thenComparingDouble(c->c.box[0]));
        return boxes;
    }
    // Sweep overlapping X intervals within a bone. Re-evaluate both directions at
    // every level because an omitted neighbour must never occlude a surviving face.
    private static void hide(Scene scene,List<Candidate> boxes,byte[] masks,Budget budget) {
        long remaining=4_000_000;
        for(int i=0;i<boxes.size();i++) {
            budget.check();
            var a=boxes.get(i);
            if(masks[a.index]==-1) continue;
            for(int j=i+1;j<boxes.size();j++) {
                var b=boxes.get(j);
                if(b.bone!=a.bone || b.box[0]>a.box[3]) break;
                if(--remaining<0) {
                    scene.warnings.add("Native cull comparison budget reached, remaining faces retained");
                    return;
                }
                if(masks[b.index]==-1) continue;
                masks[a.index]|=covered(a.box,b.box);
                masks[b.index]|=covered(b.box,a.box);
            }
        }
    }
    private static int covered(double[] a,double[] b) {
        boolean inside=true;
        for(int k=0;k<3;k++) inside&=a[k]>b[k] && a[k+3]<b[k+3];
        if(inside) return 63;
        int mask=0;
        for(int k=0;k<3;k++) {
            int u=(k+1)%3,v=(k+2)%3;
            if(a[u]<b[u] || a[u+3]>b[u+3] || a[v]<b[v] || a[v+3]>b[v+3]) continue;
            if(a[k+3]==b[k]) mask|=1<<(2*k);
            if(a[k]==b[k+3]) mask|=2<<(2*k);
        }
        return mask;
    }
}

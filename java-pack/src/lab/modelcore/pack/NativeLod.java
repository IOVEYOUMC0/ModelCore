package lab.modelcore.pack;

import java.io.IOException;
import java.util.*;
import java.util.zip.ZipFile;
import lab.modelcore.compiler.*;
import static lab.modelcore.compiler.Data.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.pack.PackBuilder.PREFIX;

/** Versioned item substitutions. Part slots, textures, world transform and motion stay shared. */
public record NativeLod(double hysteresis,List<Level> levels) {
    public record Level(double distance,int faces,List<String> items) {
        public Level { items=List.copyOf(items); }
    }
    public NativeLod { levels=List.copyOf(levels); }
    public int choose(double distance,int previous) {
        if(previous<0) {
            int n=0;
            while(n+1<levels.size() && distance>=levels.get(n+1).distance()) n++;
            return n;
        }
        while(previous>0 && distance<levels.get(previous).distance()-hysteresis) previous--;
        while(previous+1<levels.size() && distance>=levels.get(previous+1).distance()+hysteresis) previous++;
        return previous;
    }
    private static String path(String id,int level,int slot) { return "native_lod/"+id+"/"+level+"/"+slot; }
    private static String base(String id,NativeRig rig,int slot) { return rig==null?id:NativeRig.path(id,slot); }
    static void write(String id,Product product,PackTarget target,Map<String,byte[]> files) {
        var cfg=sub(product.report(),"geometry_lod");
        if(cfg.isEmpty()) return;
        var rig=product.report().containsKey("native_motion")?NativeRig.read(product.report()):null;
        var full=rows(product.model(),product.model().containsKey("_unculled")?"_unculled":"elements");
        var groups=rig==null?1:rig.groups();
        var all=java.util.stream.IntStream.range(0,full.size()).boxed().toList();
        var previous=new ArrayList<String>();
        byte[] before=null;
        int n=0;
        for(var raw:rows(cfg,"levels")) {
            var level=obj(raw);
            var mask=Base64.getDecoder().decode((String)level.remove("mask"));
            var refs=new ArrayList<String>();
            var digests=map();
            long bytes=0;
            int active=0;
            for(int i=0;i<groups;i++) {
                Budget.poll();
                var indices=rig==null?all:rig.cubes(i);
                boolean changed=false,visible=false;
                for(int index:indices) {
                    changed|=before!=null && before[index]!=mask[index];
                    visible|=mask[index]!=-1 && mask[index]!=63;
                }
                if(visible) active++;
                if(!changed) {
                    refs.add(n==0?base(id,rig,i):previous.get(i));
                    continue;
                }
                String name=path(id,n,i);
                refs.add(name);
                var subset=new ArrayList<Object>();
                var flags=new byte[indices.size()];
                for(int k=0;k<indices.size();k++) {
                    subset.add(full.get(indices.get(k)));
                    flags[k]=mask[indices.get(k)];
                }
                var elements=NativeGeometry.visible(NativeGeometry.filter(subset,flags));
                var extra=new TreeMap<String,byte[]>();
                String item=PREFIX+"items/"+name+".json";
                if(elements.isEmpty()) {
                    extra.put(item,json(map("model",map("type","minecraft:empty"))).getBytes(UTF_8));
                } else if(target.singleAxis()) {
                    LegacyNative.writeItem(name,product,elements,extra,target);
                } else {
                    var adapted=target.fixed()?LegacyNative.adapt(product):product;
                    var model=new LinkedHashMap<>(adapted.model());
                    model.remove("_unculled");
                    model.put("elements",elements);
                    var spec=new LinkedHashMap<>(sub(adapted.item(),"model"));
                    spec.put("model","modelcore:item/"+name);
                    extra.put(item,json(map("model",spec)).getBytes(UTF_8));
                    extra.put(PREFIX+"models/item/"+name+".json",compactJson(model).getBytes(UTF_8));
                }
                for(var f:extra.entrySet()) {
                    bytes+=f.getValue().length;
                    require(bytes<=32L<<20 && files.size()<100000 && files.putIfAbsent(f.getKey(),f.getValue())==null,
                        "Native LOD path or byte budget exceeded for "+id);
                    digests.put(f.getKey(),Inputs.hash(f.getValue()));
                }
            }
            level.put("items",refs);
            level.put("parts",groups);
            level.put("visible_parts",active);
            level.put("extra_bytes",bytes);
            level.put("sha256",digests);
            previous=refs;
            before=mask;
            n++;
        }
    }
    public static NativeLod read(String id,Map<String,Object> row,NativeRig rig) {
        var cfg=sub(row,"geometry_lod");
        var levels=new ArrayList<Level>();
        double margin=get(cfg,"hysteresis",-1);
        require(integer(cfg.get("version"))==1 && margin>=0 && integer(cfg.get("level"))==0
            && "native".equals(row.get("backend")),"Unexpected Native LOD format "+id);
        int groups=rig==null?1:rig.groups();
        int cubes=integer(row.get("input_cubes"));
        double previous=0;
        for(var raw:rows(cfg,"levels")) {
            var value=obj(raw);
            int n=levels.size();
            double d=get(value,"distance",-1);
            int count=integer(value.get("cubes")),faces=integer(value.get("faces"));
            int exported=integer(value.getOrDefault("exported_cubes",count));
            require(exported>0 && exported<=count && n<=NativeGeometry.MAX_LEVELS && d<=256 && (n==0?d==0 && count==cubes:d>previous+(n==1?margin:2*margin))
                && count>0 && count<=cubes && faces>0 && faces<=6*exported && integer(value.get("parts"))==groups,
                "Invalid Native LOD level "+id);
            var items=rows(value,"items");
            require(items.size()==groups,"Invalid Native LOD part count "+id);
            var names=new ArrayList<String>();
            for(int i=0;i<groups;i++) {
                String ref=(String)items.get(i);
                require(n==0?base(id,rig,i).equals(ref):path(id,n,i).equals(ref) ||
                    levels.getLast().items().get(i).equals(ref),"Invalid Native LOD item "+ref);
                names.add(ref);
            }
            levels.add(new Level(d,faces,names));
            previous=d;
            cubes=count;
        }
        require(levels.size()>=2,"Missing Native LOD levels");
        return new NativeLod(margin,levels);
    }
    static void verify(Map<String,Object> row,ZipFile zip,Map<String,String> pack,Map<String,String> module,
                       Set<String> expected,PackTarget target) throws IOException {
        boolean present=row.containsKey("geometry_lod");
        require(present==flag(sub(row,"capabilities"),"geometry_lod",false),"Invalid Native LOD capability");
        if(!present) return;
        String id=str(row,"id","");
        var plan=read(id,row,row.containsKey("native_motion")?NativeRig.read(row):null);
        var counts=new HashMap<String,int[]>();
        int n=0;
        for(var level:plan.levels()) {
            var stats=obj(rows(sub(row,"geometry_lod"),"levels").get(n));
            var hashes=new HashMap<>(sub(stats,"sha256"));
            int cubes=0,faces=0,active=0;
            long bytes=0;
            for(String ref:level.items()) {
                int[] totals=counts.get(ref);
                if(totals==null) {
                    totals=new int[2];
                    var paths=new ArrayList<String>();
                    String item=PREFIX+"items/"+ref+".json";
                    paths.add(item);
                    var child=sub(PackBuilder.zipJson(zip,item),"model");
                    if(!"minecraft:empty".equals(child.get("type"))) {
                        var layers=target.singleAxis() && "minecraft:composite".equals(child.get("type"))
                            ? rows(child,"models"):List.of(child);
                        require(!layers.isEmpty() && layers.size()<=256,"Invalid Native LOD item "+ref);
                        int k=0;
                        for(Object raw:layers) {
                            String name=ref+(k==0?"":"/layer"+k);
                            k++;
                            var spec=obj(raw);
                            require("minecraft:model".equals(spec.get("type")) && ("modelcore:item/"+name).equals(spec.get("model")),
                                "Invalid Native LOD model reference "+name);
                            String file=PREFIX+"models/item/"+name+".json";
                            paths.add(file);
                            var data=PackBuilder.zipJson(zip,file);
                            for(Object e:rows(data,"elements")) {
                                totals[0]++;
                                totals[1]+=sub(obj(e),"faces").size();
                            }
                        }
                    }
                    if(n>0) for(String file:paths) {
                        Object hash=hashes.remove(file);
                        require(hash!=null && expected.add(file) && hash.equals(pack.get(file)) && hash.equals(module.get(file)),
                            "Missing or damaged Native LOD asset "+file);
                        bytes+=zip.getEntry(file).getSize();
                    }
                    counts.put(ref,totals);
                }
                cubes+=totals[0];
                faces+=totals[1];
                if(totals[1]>0) active++;
            }
            int exported=integer(stats.getOrDefault("exported_cubes",stats.get("cubes")));
            require(hashes.isEmpty() && bytes==((Number)stats.get("extra_bytes")).longValue() && cubes==exported
                && active==integer(stats.get("visible_parts")) && faces==level.faces(),"Native LOD resource mismatch "+id+"/"+n+
                    " cubes="+cubes+"/"+exported+", faces="+faces+"/"+level.faces()+
                    ", visible="+active+"/"+stats.get("visible_parts")+", bytes="+bytes+"/"+stats.get("extra_bytes")+
                    ", unused hashes="+hashes.size());
            n++;
        }
    }
    static boolean asset(String path) {
        return path.startsWith(PREFIX+"items/native_lod/") || path.startsWith(PREFIX+"models/item/native_lod/");
    }
}

package lab.modelcore.pack;

import java.io.IOException;
import java.util.*;
import java.util.zip.ZipFile;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.Inputs;
import lab.modelcore.compiler.NativeRig;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.pack.PackBuilder.*;

/** Logical animation names span physical items. Every individual item keeps the V5 16-slot layout. */
final class ClipBank {
    private static final int VERSION=1;
    private ClipBank() {}

    static Map<String,Object> descriptor(Map<String,Object> options,boolean preview) {
        return map("version",VERSION,"size",integer(options.get("clip_page_size")),
            "count",rows(options,"import_clips").size(),"preview",preview);
    }

    /** A bank is one logical model even when it is split into several independently cached rigs. */
    static final class Cost {
        private long trackBytes,bones,cubes,runtimeBytes;
        private int events;
        void count(String id,Map<String,Object> row) {
            if(!row.containsKey("native_motion")) return;
            if(row.containsKey("runtime_animation")) {
                var program=sub(row,"runtime_animation");
                runtimeBytes+=compactJson(program).getBytes(UTF_8).length;
                for(var action:rows(program,"actions")) events+=rows(obj(action),"events").size();
                require(runtimeBytes<=4L<<20 && events<=4096,"Native runtime bank exceeds 4 MiB or 4096 source events "+id);
            }
            var rig=sub(row,"native_motion");
            for(var source:List.of(rig,sub(rig,"controls"))) for(var value:rows(source,"tracks")) {
                require(value instanceof String,"Expected Native track "+id);
                String text=(String)value;
                long bytes=3L*text.length()/4-(text.endsWith("==")?2:text.endsWith("=")?1:0);
                require(bytes>0,"Invalid Native track length "+id);
                trackBytes+=bytes;
            }
            require(row.get("native_samples") instanceof Number n && n.doubleValue()==n.longValue() &&
                n.longValue()<=NativeRig.MAX_BONE_SAMPLES,"Invalid Native sample count "+id);
            long samples=((Number)row.get("native_samples")).longValue();
            int active=integer(row.get("native_sampled_bones")),boxes=integer(row.get("input_cubes"));
            require(samples>0 && active>0 && active<=5000 && boxes>0 && boxes<=5000,"Invalid Native sampling count "+id);
            bones+=samples*active;
            cubes+=samples*boxes;
            require(trackBytes<=NativeRig.MAX_TRACK_BYTES && bones<=NativeRig.MAX_BONE_SAMPLES &&
                cubes<=NativeRig.MAX_CUBE_SAMPLES,"Native clip library "+id+" exceeds cumulative budget: "+
                trackBytes+"/"+NativeRig.MAX_TRACK_BYTES+" track bytes, "+bones+"/"+NativeRig.MAX_BONE_SAMPLES+
                " bone samples, "+cubes+"/"+NativeRig.MAX_CUBE_SAMPLES+" cube samples. Select fewer or shorter clips.");
        }
    }

    private static final class Library {
        final Map<String,Object> descriptor;
        final String backend;
        final Set<String> names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        final Cost cost=new Cost();
        String layout;
        Set<String> durations;
        List<Object> failed;
        int page;
        Library(Map<String,Object> descriptor,String backend) {
            this.descriptor=descriptor;
            this.backend=backend;
        }
        void add(String id,Map<String,Object> row,ZipFile zip) throws IOException {
            var value=sub(row,"clip_bank");
            int index=integer(row.get("clip_page"));
            boolean preview=flag(value,"preview",false);
            var clips=rows(row,"animations");
            require(descriptor.equals(value) && backend.equals(row.get("backend")) &&
                index>=1 && index<=256 && (preview?page==0:index==page+1) &&
                flag(sub(row,"capabilities"),"clip_page_primary",false)==(index==1),
                "Inconsistent clip page "+id);
            page=index;
            if(row.containsKey("clip_bank")) {
                int size=integer(value.get("size")),count=integer(value.get("count"));
                require(integer(value.get("version"))==VERSION && size>=1 && size<=16 && count>=1 && count<=256 &&
                    (index-1)*size+clips.size()<=count && clips.size()<=size,"Unsupported or invalid clip bank "+id);
                var source=sub(row,"import");
                var failures=rows(source,"failed");
                require((failed==null || failed.equals(failures)) && failures.size()<count,
                    "Inconsistent skipped actions "+id);
                failed=failures;
                var selected=rows(source,"selected");
                require(selected.equals(clips.stream().map(c->obj(c).get("name")).toList()),
                    "Clip page selection differs from exported actions "+id);
            }
            require(!clips.isEmpty() && clips.size()<=16 && names.size()+clips.size()<=256,"Invalid clip slot count "+id);
            for(var raw:clips) {
                var name=str(obj(raw),"name","");
                require(!name.isBlank() && name.equals(name.strip()) && !name.equalsIgnoreCase("static")
                    && names.add(name),"Invalid or ambiguous animation name "+name+" in "+id);
            }
            if("native".equals(backend)) {
                cost.count(id,row);
                if(row.containsKey("runtime_animation")) durations=sub(sub(row,"runtime_animation"),"durations").keySet();
                // The actual model defines the bind geometry and display transform. Hash the
                // common data only. Page-specific tracks and physical item names may differ.
                String fingerprint=layout(id,row,zip);
                require(layout==null || layout.equals(fingerprint),"Incompatible Native clip page bind or groups "+id);
                layout=fingerprint;
            }
        }
        void finish(String base) {
            if(descriptor.isEmpty() || flag(descriptor,"preview",false)) return;
            if(durations!=null) require(durations.size()==names.size() && durations.containsAll(names),
                "Incomplete runtime duration table "+base);
            int count=integer(descriptor.get("count"));
            require(page==Math.ceilDiv(count,integer(descriptor.get("size"))) && names.size()+failed.size()==count &&
                failed.stream().noneMatch(name->names.contains(String.valueOf(name))),
                "Incomplete clip bank "+base);
        }
    }

    private static String layout(String id,Map<String,Object> row,ZipFile zip) throws IOException {
        var motion=new LinkedHashMap<>(sub(row,"native_motion"));
        motion.remove("tracks");
        var controls=new LinkedHashMap<>(sub(motion,"controls"));
        controls.remove("tracks");
        motion.put("controls",controls);
        var lod=sub(row,"geometry_lod");
        var stats=rows(lod,"levels").stream().map(raw->{
            var level=new LinkedHashMap<>(obj(raw));
            for(String key:List.of("items","sha256","extra_bytes")) level.remove(key);
            return level;
        }).toList();
        var item=sub(zipJson(zip,PREFIX+"items/"+id+".json"),"model");
        var model=zipJson(zip,PREFIX+"models/item/"+id+".json");
        var runtime=sub(row,"runtime_animation");
        return Inputs.hash(compactJson(List.of(motion,stats,get(lod,"hysteresis",0),
            sub(runtime,"config"),sub(runtime,"durations"),
            sub(item,"transformation"),model)).getBytes(UTF_8));
    }

    static void verify(List<Object> rows,List<String> catalog,ZipFile zip) throws IOException {
        var libraries=new LinkedHashMap<String,Library>();
        var entries=new HashMap<String,Map<String,Object>>();
        var variants=new HashSet<String>();
        var pairedPages=new HashSet<String>();
        int logical=0;
        for(int i=0;i<rows.size();i++) {
            Budget.poll();
            var row=obj(rows.get(i));
            if("outfit".equals(row.get("kind"))) continue;
            String id=str(row,"id","");
            require(entries.putIfAbsent(id,row)==null && entries.size()<=PHYSICAL_ENTRY_LIMIT,
                "Duplicate or excessive physical model "+id);
            var caps=sub(row,"capabilities");
            boolean page=flag(caps,"clip_page",false);
            require(page==row.containsKey("clip_page") && page==row.containsKey("clip_library")
                && (page || !row.containsKey("clip_bank") && !flag(caps,"clip_page_primary",false)),
                "Invalid clip page capability "+id);
            if(row.containsKey("native_variant")) {
                require(flag(caps,"native_variant",false) && "ray".equals(row.get("backend"))
                    && (id+".native").equals(row.get("native_variant")),"Invalid Native variant "+id);
                variants.add(id+".native");
            } else require(!flag(caps,"native_variant",false),"Missing Native variant "+id);
            if(!page || integer(row.get("clip_page"))==1) logical++;
            if(!page) continue;
            String base=str(row,"clip_library","");
            int number=integer(row.get("clip_page"));
            String key=base+(number==1?"":".p"+number);
            String backend=str(row,"backend","");
            boolean variant="native".equals(backend) && id.equals(key+".native");
            require(!base.isEmpty() && (key.equals(id) || variant),"Invalid physical clip page ID "+id);
            if(variant) pairedPages.add(id);
            String[] line=catalog.get(i).split("\\t",-1);
            require(line.length==7 && id.equals(line[0]) && Arrays.asList(line[3].split(",",-1))
                .equals(rows(row,"animations").stream().map(c->obj(c).get("name")).toList()),
                "Clip page catalog mismatch "+id);
            libraries.computeIfAbsent(variant?base+".native":base,
                ignored->new Library(sub(row,"clip_bank"),backend)).add(id,row,zip);
        }
        require(variants.containsAll(pairedPages),"Orphaned Native clip page");
        for(String variant:variants) {
            var nativeRow=entries.get(variant);
            var ray=entries.get(variant.substring(0,variant.length()-".native".length()));
            require(nativeRow!=null && "native".equals(nativeRow.get("backend"))
                && Objects.equals(nativeRow.get("clip_page"),ray.get("clip_page"))
                && Objects.equals(nativeRow.get("clip_library"),ray.get("clip_library"))
                && Objects.equals(nativeRow.get("clip_bank"),ray.get("clip_bank"))
                && clips(nativeRow).equals(clips(ray)),"Inconsistent Native variant "+variant);
            if(!ray.containsKey("clip_page") || integer(ray.get("clip_page"))==1) logical--;
        }
        require(logical<=LOGICAL_MODEL_LIMIT,"More than "+LOGICAL_MODEL_LIMIT+" logical models");
        libraries.forEach((base,library)->library.finish(base));
    }

    private static List<?> clips(Map<String,Object> row) {
        return rows(row,"animations").stream().map(raw->{
            var clip=obj(raw);
            return List.of(str(clip,"name",""),str(clip,"mode",""),str(clip,"rate",""));
        }).toList();
    }
}

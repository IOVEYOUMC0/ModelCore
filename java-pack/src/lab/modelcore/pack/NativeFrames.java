package lab.modelcore.pack;

import java.util.*;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.Inputs;
import lab.modelcore.compiler.NativeRig;
import lab.modelcore.compiler.Product;
import lab.modelcore.composer.Json;

import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;

/** Optional, discrete vanilla item poses. The ordinary rig remains the source of truth. */
public final class NativeFrames {
    private static final int MAX_FRAMES=1024, MAX_LAYERS=4096;
    static final int MAX_BYTES=4<<20;
    private final int fps;
    private final int[] counts;
    private final int layers;

    private NativeFrames(int fps,int[] counts,int layers) {
        this.fps=fps;
        this.counts=counts;
        this.layers=layers;
    }
    public int fps() { return fps; }
    public int clips() { return counts.length; }
    /** Zero means this clip is only available on the regular multi-part rig. */
    public int frameCount(int clip) { return counts[clip]; }
    public static String path(String id,int clip) { return "native_frames/"+id+"/"+clip; }
    static String asset(String id,int clip) { return PackBuilder.PREFIX+"items/"+path(id,clip)+".json"; }

    /** Supply the current loop phase, not the next interpolation target. */
    public int frame(int clip,double phase) {
        int count=counts[clip];
        require(count>0 && phase>=0 && phase<=1,"Invalid Native frame clip or phase");
        if(phase==1) return 0;
        // Tick arithmetic can place an exact boundary just below the integer.
        double scaled=phase*count;
        return Math.min(count-1,(int)(scaled+2*Math.ulp(scaled)));
    }
    /** Exact constant-speed loop clock even after many hours of continuous playback. */
    public int frameAtTick(int clip,long elapsedTicks) {
        int count=counts[clip];
        require(count>0 && elapsedTicks>=0,"Invalid Native frame clip or tick");
        return (int)((elapsedTicks/(20/fps))%count);
    }
    static int rate(Object value) {
        require(value instanceof Number n && (n.doubleValue()==10 || n.doubleValue()==20),
            "native_frames must be 10 or 20");
        return ((Number)value).intValue();
    }

    private static NativeFrames plan(int fps,Map<String,Object> report,NativeRig rig,List<Object> warnings) {
        var clips=rows(report,"animations");
        int[] counts=new int[clips.size()];
        int total=0;
        for(int clip=0;clip<counts.length;clip++) {
            var row=obj(clips.get(clip));
            double frames=get(row,"playback_seconds",0)*fps;
            String reason=null;
            if(!"loop".equals(row.get("mode")) || !rig.closed(clip)) reason="requires a closed loop";
            else if(rig.speed(clip,1)==0) reason="static clip";
            else if(frames<2 || Math.abs(Math.rint(frames)-frames)>1e-8)
                reason="needs at least two whole frames at "+fps+" Hz";
            if(reason!=null) {
                warnings.add("native_frames: "+str(row,"name",String.valueOf(clip))+" uses multi-part only: "+reason);
                continue;
            }
            counts[clip]=(int)Math.rint(frames);
            total+=counts[clip];
            require(total<=MAX_FRAMES && total*rig.groups()<=MAX_LAYERS,
                "native_frames exceeds 1024 frames or 4096 item layers per model");
        }
        require(total>0,"native_frames: no eligible motion ("+String.join(", ",warnings.stream().map(Object::toString).toList())+")");
        return new NativeFrames(fps,counts,total*rig.groups());
    }

    /** Recompute eligibility from the validated motion tracks before publishing the index. */
    public static NativeFrames read(Map<String,Object> report,NativeRig rig) {
        var meta=sub(report,"native_frames");
        require("midpoint".equals(meta.get("sampling")) && flag(sub(report,"capabilities"),"native_frames",false),
            "Invalid native_frames sampling or capabilities");
        var frames=plan(rate(meta.get("fps")),report,rig,new ArrayList<>());
        var counts=rows(meta,"counts");
        var hashes=rows(meta,"sha256");
        require(counts.size()==frames.clips() && hashes.size()==frames.clips(),"Invalid Native frame index");
        for(int i=0;i<frames.clips();i++) {
            int n=frames.counts[i];
            require(counts.get(i) instanceof Number && integer(counts.get(i))==n &&
                hashes.get(i) instanceof String hash && (n==0?hash.isEmpty():hash.matches("[0-9a-f]{64}")),
                "Invalid Native frame count or digest for clip "+i);
        }
        return frames;
    }

    static Map<String,Object> child(Product product,String id,int group) {
        var model=new LinkedHashMap<>(sub(product.item(),"model"));
        model.put("model","modelcore:item/"+NativeRig.path(id,group));
        return model;
    }
    static Map<String,byte[]> bake(String id,Product product,Object requested,Budget budget,
                                   List<Budget.Reservation> held) {
        var report=product.report();
        var rig=NativeRig.read(report);
        var warnings=new ArrayList<>();
        var plan=plan(rate(requested),report,rig,warnings);
        // Bound output before allocating it. Each layer embeds a small item definition,
        // never its geometry or texture. Leave room for the per-clip JSON builder.
        var children=new String[rig.groups()];
        for(int i=0;i<children.length;i++) {
            // These compiler-generated fields contain only fixed keys, numbers and resource IDs.
            children[i]=compactJson(child(product,id,i));
            require(children[i].length()<=640,"Oversized Native child item");
        }
        long estimate=plan.layers*1280L+plan.clips()*256L;
        held.add(budget.reserve(estimate));
        try(var scratch=budget.reserve(2*estimate+65536)) {
            var files=new TreeMap<String,byte[]>();
            var hashes=new ArrayList<String>();
            long bytes=0;
            for(int clip=0;clip<plan.clips();clip++) {
                if(plan.counts[clip]==0) { hashes.add(""); continue; }
                byte[] data=plan.item(clip,rig,children);
                bytes+=data.length;
                require(bytes<=MAX_BYTES && bytes<=estimate,"native_frames exceeds 4 MiB per model");
                files.put(asset(id,clip),data);
                hashes.add(Inputs.hash(data));
            }
            report.put("id",id);
            report.put("native_frames",map("fps",plan.fps,"sampling","midpoint",
                "counts",Arrays.stream(plan.counts).boxed().toList(),"sha256",hashes));
            sub(report,"capabilities").put("native_frames",true);
            if(!warnings.isEmpty()) {
                var combined=new ArrayList<>(rows(report,"warnings"));
                combined.addAll(warnings);
                report.put("warnings",combined);
            }
            return files;
        }
    }

    private byte[] item(int clip,NativeRig rig,String[] children) {
        int count=counts[clip];
        var out=new StringBuilder(count*rig.groups()*768);
        out.append("{\"model\":{\"type\":\"minecraft:range_dispatch\",\"property\":\"minecraft:custom_model_data\",\"index\":0,\"entries\":[");
        float[] value=new float[10];
        float[][] first=new float[rig.groups()][10];
        var changed=new BitSet(children.length);
        for(int i=0;i<count;i++) {
            Budget.poll();
            if(i!=0) out.append(',');
            out.append("{\"threshold\":").append(i).append(",\"model\":{\"type\":\"minecraft:composite\",\"models\":[");
            for(int g=0;g<children.length;g++) {
                rig.pose(clip,g,(i+.5)/count,value);
                if(i==0) System.arraycopy(value,0,first[g],0,10);
                else if(!changed.get(g) && !NativeRig.samePose(value,0,first[g],0,10)) changed.set(g);
                if(g!=0) out.append(',');
                out.append("{\"type\":\"minecraft:composite\",\"transformation\":")
                    .append(Json.compact(transform(value))).append(",\"models\":[").append(children[g]).append("]}");
            }
            out.append("]}}");
        }
        for(int g=0;g<children.length;g++)
            require(!rig.changes(clip,g) || changed.get(g),
                "native_frames aliases motion to one pose for clip "+clip+", group "+g);
        return out.append("]}}").toString().getBytes(UTF_8);
    }

    // Item coordinates are turned 180 degrees around Y, with their origin at (.5,.5,.5).
    // Conjugate the rig rotation, then compensate for rotation and scale about that origin.
    static Map<String,Object> transform(float[] pose) {
        double x=-pose[3],y=pose[4],z=-pose[5],w=pose[6];
        double hx=.5*pose[7],hy=.5*pose[8],hz=.5*pose[9];
        double a=2*(y*hz-z*hy),b=2*(z*hx-x*hz),c=2*(x*hy-y*hx);
        return map("translation",List.of(.5-pose[0]-(hx+w*a+y*c-z*b),
            .5+pose[1]-(hy+w*b+z*a-x*c),.5-pose[2]-(hz+w*c+x*b-y*a)),
            "left_rotation",List.of(-pose[3],pose[4],-pose[5],pose[6]),"scale",List.of(pose[7],pose[8],pose[9]),
            "right_rotation",List.of(0,0,0,1));
    }
}

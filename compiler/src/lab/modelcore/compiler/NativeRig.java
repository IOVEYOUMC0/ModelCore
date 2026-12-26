package lab.modelcore.compiler;

import java.nio.*;
import java.util.*;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.compiler.Geometry.*;

/** Opt-in server-side rigid motion. The client receives ordinary vanilla items only. */
public final class NativeRig {
    /** Server report format. Independent of the Ray V5 texture protocol. */
    public static final int VERSION=2;
    private static final int LIMIT=1<<20;
    private final List<List<Integer>> parts;
    private final List<Clip> clips;
    private final boolean[] moving;
    private record Clip(double[] times,float[] poses) {}
    private NativeRig(List<List<Integer>> parts,List<Clip> clips,boolean[] moving) {
        this.parts=List.copyOf(parts);
        this.clips=List.copyOf(clips);
        this.moving=moving;
    }
    public int groups() { return parts.size(); }
    public List<Integer> cubes(int group) { return parts.get(group); }
    public boolean moving(int group) { return moving[group]; }
    public static String path(String id,int group) { return "native_motion/"+id+"/"+group; }

    /** Read a bounded, validated report on the build worker. No JSON parsing on game ticks. */
    public static NativeRig read(Map<String,Object> report) {
        var rig=sub(report,"native_motion");
        var parts=new ArrayList<List<Integer>>();
        int cubes=integer(report.get("input_cubes"));
        require(cubes>0 && cubes<=5000 && integer(rig.get("version"))==VERSION,"Invalid Native motion version or size");
        var used=new BitSet(cubes);
        for(Object part:rows(rig,"parts")) {
            var indices=new ArrayList<Integer>();
            for(Object raw:list(part)) {
                int k=integer(raw);
                require(k>=0 && k<cubes && !used.get(k),"Duplicate or invalid Native cube index");
                used.set(k);
                indices.add(k);
            }
            require(!indices.isEmpty() && parts.size()<64,"Invalid Native group count");
            parts.add(List.copyOf(indices));
        }
        require(used.cardinality()==cubes,"Incomplete Native motion geometry");
        var clips=new ArrayList<Clip>();
        int stride=7*parts.size(),remaining=LIMIT;
        boolean[] moving=new boolean[parts.size()];
        for(Object row:rows(rig,"tracks")) {
            Budget.poll();
            require(row instanceof String text && text.length()<=4*((remaining+2)/3),"Native motion size limit");
            var bytes=ByteBuffer.wrap(Base64.getDecoder().decode((String)row));
            remaining-=bytes.remaining();
            int count=bytes.remaining()/(8+4*stride);
            require(remaining>=0 && count>=2 && bytes.remaining()==count*(8+4*stride),"Invalid Native track length");
            double[] times=new double[count];
            float[] values=new float[count*stride];
            for(int i=0;i<count;i++) {
                if((i&127)==0) Budget.poll();
                times[i]=bytes.getDouble();
                require(i==0?times[i]==0:times[i]>times[i-1] && times[i]<=1,"Invalid Native key order");
                for(int j=0;j<parts.size();j++) {
                    int offset=i*stride+j*7;
                    double norm=0;
                    for(int k=0;k<7;k++) {
                        float v=values[offset+k]=bytes.getFloat();
                        require(Float.isFinite(v) && Math.abs(v)<=65536,"Invalid Native transform");
                        if(k>=3) norm+=v*v;
                        if(Math.abs(v-(k==6?1:0))>1e-7) moving[j]=true;
                    }
                    require(Math.abs(norm-1)<1e-5,"Invalid Native rotation");
                }
            }
            require(times[count-1]==1,"Incomplete Native track");
            clips.add(new Clip(times,values));
        }
        require(!clips.isEmpty() && clips.size()<=16 && clips.size()==rows(report,"animations").size(),
            "Invalid Native animation count");
        return new NativeRig(parts,clips,moving);
    }
    /** Translation in display-local blocks followed by an xyzw quaternion. */
    public void pose(int clip,int group,double phase,float[] out) {
        require(clip>=0 && clip<clips.size() && phase>=0 && phase<=1 && group>=0 && group<groups() && out.length>=7,"Invalid Native pose");
        if(phase==0) phase=0; // binarySearch distinguishes negative zero from the first key.
        var c=clips.get(clip);
        int i=Arrays.binarySearch(c.times,phase),stride=groups()*7;
        if(i>=0) {
            System.arraycopy(c.poses,i*stride+group*7,out,0,7);
            return;
        }
        i=-i-2;
        double f=(phase-c.times[i])/(c.times[i+1]-c.times[i]);
        int a=i*stride+group*7,b=a+stride;
        for(int k=0;k<3;k++) out[k]=(float)(c.poses[a+k]*(1-f)+c.poses[b+k]*f);
        double dot=0,n=0;
        for(int k=3;k<7;k++) dot+=c.poses[a+k]*c.poses[b+k];
        for(int k=3;k<7;k++) {
            double x=c.poses[a+k]*(1-f)+c.poses[b+k]*(dot<0?-f:f);
            n+=x*x;
            out[k]=(float)x;
        }
        double inv=1/Math.sqrt(n);
        for(int k=3;k<7;k++) out[k]*=inv;
    }

    static List<Geometry> bake(Scene scene,Map<String,Object> options,Budget budget,Map<String,Object> report) {
        var plan=NativeMotion.plan(scene,options,NativeMotion.Policy.defaults(),budget,true);
        require(plan.withinLimit() && !plan.groups().isEmpty(),"Native motion exceeds 64 displays");
        var clips=Animation.select(scene,options);
        require(clips.stream().anyMatch(c->c.length>0),"Native motion requires a timed clip");
        try(var reserve=budget.reserve((8L<<20)+1024L*scene.bones.size())) {
            var pose=new Animation.Pose(scene);
            clips.getFirst().pose(scene,0,pose);
            var geometry=new ArrayList<Geometry>();
            for(var box:scene.boxes) geometry.add(new Geometry(box,pose.matrix,12*box.bone()));
            var encoder=new Encoder(scene,options,plan,pose,budget);
            var animations=new ArrayList<Object>();
            var tracks=new ArrayList<String>();
            double[] all=empty();
            for(var clip:clips) {
                var bounds=empty();
                tracks.add(encoder.encode(clip,pose,bounds));
                union(all,bounds);
                int rate=clip.rate();
                animations.add(map("name",clip.name,"mode",clip.mode,"seconds",clip.length,"rate",rate,
                    "playback_seconds",rate==0?0:307200.0/rate,"windows",1,"world_bounds",Product.worldBounds(bounds,options)));
            }
            report.put("native_motion",map("version",VERSION,"parts",plan.groups().stream().map(NativeMotion.Group::cubes).toList(),
                "tracks",tracks));
            report.put("motion_bounds",Product.worldBounds(all,options));
            report.put("animations",animations);
            report.put("input_cubes",scene.boxes.size());
            report.put("instances",plan.groups().size());
            report.put("native_samples",encoder.samples);
            return geometry;
        }
    }

    private static final class Encoder {
        final Scene scene;
        final List<NativeMotion.Group> groups;
        final double[] origin,inverse,relative=new double[12],q=new double[4];
        final double scale;
        final Budget budget;
        int remaining=LIMIT,samples;
        Encoder(Scene scene,Map<String,Object> options,NativeMotion.Plan plan,Animation.Pose bind,Budget budget) {
            this.scene=scene; this.groups=plan.groups(); this.budget=budget;
            var world=sub(options,"world");
            origin=xyz(world,"origin");
            scale=get(world,"scale",1)/16;
            inverse=new double[bind.matrix.length];
            for(var g:groups) for(int bone:g.bones()) {
                int p=12*bone;
                for(int i=0;i<3;i++) for(int j=0;j<3;j++) {
                    double r=inverse[p+4*i+j]=bind.matrix[p+4*j+i];
                    inverse[p+4*i+3]-=r*bind.matrix[p+4*j+3];
                }
            }
        }
        String encode(Animation clip,Animation.Pose pose,double[] bounds) {
            int intervals=Math.max(1,(int)Math.ceil(40*clip.length));
            int size=8+28*groups.size();
            require((intervals+1L)*size<=remaining,"Native motion exceeds 1 MiB per model");
            var times=new TreeSet<Double>();
            for(int i=0;i<=intervals;i++) times.add((double)i/intervals);
            for(double t:clip.knots()) if(t>0 && t<clip.length) {
                budget.check();
                times.add(t/clip.length);
                require(times.size()<=remaining/size,"Native motion exceeds 1 MiB per model");
            }
            remaining-=times.size()*size;
            require(remaining>=0,"Native motion exceeds 1 MiB per model");
            var data=ByteBuffer.allocate(times.size()*size);
            double[] expected=new double[12],matrix=new double[12];
            for(double phase:times) {
                budget.check();
                require((long)++samples*scene.bones.size()<=1_000_000 && (long)samples*scene.boxes.size()<=4_000_000,
                    "Native motion sampling budget exceeded");
                clip.pose(scene,phase*clip.length,pose);
                data.putDouble(phase);
                for(var g:groups) {
                    for(int bone:g.bones()) {
                        int p=12*bone;
                        require(pose.shown[bone],"Native motion cannot hide bones");
                        Affine.compose(pose.matrix,p,inverse,p,relative,0);
                        if(bone==g.bones().getFirst()) System.arraycopy(relative,0,expected,0,12);
                        for(int k=0;k<12;k++) require(Math.abs(expected[k]-relative[k])<=1e-7,
                            "Native group diverged at an animation key");
                    }
                    require(TrackEncoder.det(relative,0)>0,"Invalid Native rotation");
                    for(int i=0;i<3;i++) for(int j=0;j<3;j++) {
                        double dot=0;
                        for(int k=0;k<3;k++) dot+=relative[i+4*k]*relative[j+4*k];
                        require(Math.abs(dot-(i==j?1:0))<1e-7,"Native motion requires rigid transforms");
                    }
                    // DisplayRenderer.ItemDisplayRenderer rotates the item by pi about Y after
                    // applying the entity transformation. Product.create applies the matching
                    // model-space turn. The static item geometry is relative to the configured
                    // world origin, so conjugate the relative bone transform by that origin.
                    for(int i=0;i<3;i++) {
                        double v=(Affine.dot(relative,4*i,origin)-origin[i])*scale;
                        require(Math.abs(v)<=65536,"Native translation outside supported range");
                        data.putFloat((float)v);
                    }
                    Tape.rotation(relative,q);
                    for(int i=0;i<4;i++) data.putFloat((float)q[i]);
                }
                for(var box:scene.boxes) {
                    Affine.compose(pose.matrix,12*box.bone(),box.transform(),0,matrix,0);
                    for(int i=0;i<3;i++) {
                        int r=i*4;
                        double x=Affine.dot(matrix,r,box.centre()),h=0;
                        for(int j=0;j<3;j++) h+=Math.abs(matrix[r+j])*box.half()[j];
                        bounds[i]=Math.min(bounds[i],x-h);
                        bounds[i+3]=Math.max(bounds[i+3],x+h);
                    }
                }
            }
            return Base64.getEncoder().encodeToString(data.array());
        }
    }
}

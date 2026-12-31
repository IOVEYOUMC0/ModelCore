package lab.modelcore.compiler;

import java.nio.*;
import java.util.*;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.compiler.Geometry.*;

/** Opt-in server-side rigid motion. The client receives ordinary vanilla items only. */
public final class NativeRig {
    /** Rigid-only report version. Independent of the Ray V5 texture protocol. */
    public static final int VERSION=2;
    /** Scaled report format, also part of the compiler's Native cache identity. */
    public static final int SCALED_VERSION=3;
    public static final int MAX_GROUPS=64;
    private final int components;
    public static final int MAX_TRACK_BYTES=1<<20, MAX_BONE_SAMPLES=1_000_000, MAX_CUBE_SAMPLES=4_000_000;
    private static final int LIMIT=MAX_TRACK_BYTES;
    private final List<List<Integer>> parts;
    private final List<Clip> clips;
    private final boolean[] moving;
    private final NativeControls controls;
    private final RuntimeAnimation runtimeAnimation;
    /** Versioned, server-only animation program for this physical page, or null on ordinary rigs. */
    public RuntimeAnimation runtimeAnimation() { return runtimeAnimation; }
    /** Null for legacy reports and models that did not opt into runtime bones or locators. */
    public NativeControls controls() { return controls; }
    /** Compare the selected rigid motion and logical tracks during catalog replacement.
     * A controller may read other clips or pages, so it needs full generation equality. */
    public boolean sameTrack(int clip,NativeRig other,int slot) {
        return other!=null && runtimeAnimation==null && other.runtimeAnimation==null && samePoseTrack(clip,other,slot);
    }
    /** Equivalence for reading a live base pose, never for migrating an animation controller. */
    public boolean samePoseTrack(int clip,NativeRig other,int slot) {
        if(other==null || components!=other.components || !parts.equals(other.parts) ||
                (controls==null)!=(other.controls==null)) return false;
        var a=clips.get(clip);
        var b=other.clips.get(slot);
        return Arrays.equals(a.times,b.times) && Arrays.equals(a.poses,b.poses) &&
            (controls==null || controls.sameTrack(clip,other.controls,slot));
    }
    private record Clip(double[] times,float[] poses,boolean[] changes,double speed,double spin,boolean closed,
                        double[] turns,double[] span) {}

    /** Tick distance to the next direction reversal or boundary of a hold, rounded to the
     * closest representable tick. A long interval must never consume an entire cycle. */
    public int sampleTicks(int clip,double phase,double period,int requested) {
        int ticks=Math.max(1,Math.min(requested,(int)Math.floor(period*.5+1e-9)));
        if(ticks==1) return 1;
        double[] turns=clips.get(clip).turns;
        if(turns.length==0) return ticks;
        double after=phase+(.5-1e-9)/period;
        int i=Arrays.binarySearch(turns,after);
        if(i<0) i=-i-1;
        double[] spans=clips.get(clip).span;
        for(int j=i;j<i+turns.length;j++) {
            int k=j<turns.length?j:j-turns.length;
            double next=j<turns.length?turns[k]:1+turns[k];
            double offset=(next-phase)*period;
            if(offset<.5-1e-9) continue;
            if(offset>=ticks-.5) break;
            if(spans[k]*period<=requested+1e-9) return Math.max(1,(int)Math.floor(offset+.5+1e-9));
        }
        return ticks;
    }
    private static boolean turns(float[] keys,int a,int b,int c,int from,int to) {
        double left=0,right=0;
        if(from==3) for(int k=from;k<to;k++) {
            left+=(double)keys[a+k]*keys[b+k];
            right+=(double)keys[c+k]*keys[b+k];
        }
        // A smooth arc crosses many single-axis extrema. Only a reversal of the
        // entire translation, quaternion chord or scale can hide a whole excursion.
        double dot=0;
        boolean entering=false,leaving=false;
        for(int k=from;k<to;k++) {
            double x=keys[b+k]-(left<0?-keys[a+k]:keys[a+k]);
            double y=(right<0?-keys[c+k]:keys[c+k])-keys[b+k];
            entering|=x!=0;
            leaving|=y!=0;
            dot+=x*y;
        }
        return dot<0 || entering!=leaving;
    }
    /** Exact decoded equivalence. Signed zeros and the two quaternion hemispheres
     * must not turn a closed animation into an open one. */
    public static boolean samePose(float[] a,int ia,float[] b,int ib,int components) {
        require(components==7 || components==10,"Invalid Native pose size");
        boolean direct=true,opposite=true;
        for(int i=0;i<components;i++) {
            float x=a[ia+i],y=b[ib+i];
            if(i<3 || i>6) { if(x!=y) return false; }
            else { direct&=x==y; opposite&=x==-y; }
        }
        return direct || opposite;
    }
    public boolean closed(int clip) { return clips.get(clip).closed; }
    /** Movement within this clip, independent of its first pose relative to bind. */
    public boolean changes(int clip,int group) { return clips.get(clip).changes[group]; }
    /** Conservative speed in blocks/phase for a point at most radius blocks from the display origin. */
    public double speed(int clip,double radius) {
        var c=clips.get(clip);
        return c.speed+radius*c.spin;
    }
    private NativeRig(List<List<Integer>> parts,List<Clip> clips,boolean[] moving,int components,NativeControls controls,RuntimeAnimation runtimeAnimation) {
        this.runtimeAnimation=runtimeAnimation;
        this.controls=controls;
        this.components=components;
        this.parts=List.copyOf(parts);
        this.clips=List.copyOf(clips);
        this.moving=moving;
    }
    public int groups() { return parts.size(); }
    public List<Integer> cubes(int group) { return parts.get(group); }
    /** At least one clip animates this group. A constant offset on clip change costs no steady updates. */
    public boolean moving(int group) { return moving[group]; }
    public static String path(String id,int group) { return "native_motion/"+id+"/"+group; }

    /** Read a bounded, validated report on the build worker. No JSON parsing on game ticks. */
    public static NativeRig read(Map<String,Object> report) {
        var rig=sub(report,"native_motion");
        var parts=new ArrayList<List<Integer>>();
        int cubes=integer(report.get("input_cubes"));
        int version=integer(rig.get("version")),components=version==SCALED_VERSION?10:7;
        require(cubes>0 && cubes<=5000 && (version==VERSION || version==SCALED_VERSION),"Invalid Native motion version or size");
        var used=new BitSet(cubes);
        for(Object part:rows(rig,"parts")) {
            var indices=new ArrayList<Integer>();
            for(Object raw:list(part)) {
                int k=integer(raw);
                require(k>=0 && k<cubes && !used.get(k),"Duplicate or invalid Native cube index");
                used.set(k);
                indices.add(k);
            }
            require(!indices.isEmpty() && parts.size()<MAX_GROUPS,"Invalid Native group count");
            parts.add(List.copyOf(indices));
        }
        require(used.cardinality()==cubes,"Incomplete Native motion geometry");
        var clips=new ArrayList<Clip>();
        var shared=new HashMap<String,Clip>();
        int stride=components*parts.size(),remaining=LIMIT;
        boolean[] moving=new boolean[parts.size()];
        for(Object row:rows(rig,"tracks")) {
            Budget.poll();
            require(row instanceof String text && text.length()<=4*((remaining+2)/3),"Native motion size limit");
            require(clips.size()<16,"Too many Native tracks");
            var duplicate=shared.get((String)row);
            if(duplicate!=null) {
                remaining-=duplicate.times.length*(8+4*stride);
                require(remaining>=0,"Native motion size limit");
                clips.add(duplicate);
                continue;
            }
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
                    int offset=i*stride+j*components;
                    double norm=0;
                    for(int k=0;k<components;k++) {
                        float v=values[offset+k]=bytes.getFloat();
                        require(Float.isFinite(v) && Math.abs(v)<=65536,"Invalid Native transform");
                        if(k>=3 && k<7) norm+=v*v;
                        if(k>=7) require(v>0,"Non-positive Native scale");
                    }
                    require(Math.abs(norm-1)<1e-5,"Invalid Native rotation");
                }
            }
            require(times[count-1]==1,"Incomplete Native track");
            boolean[] changes=new boolean[parts.size()];
            double speed=0,spin=0;
            for(int i=1;i<count;i++) {
                if((i&127)==0) Budget.poll();
                double dt=times[i]-times[i-1];
                for(int j=0;j<parts.size();j++) {
                    int a=(i-1)*stride+j*components,b=a+stride;
                    double move=0,rotation=0,opposite=0,stretch=0,scale=1;
                    for(int k=0;k<components;k++) {
                        double diff=(double)values[a+k]-values[b+k];
                        if(k<3) move+=diff*diff;
                        else if(k>=7) {
                            stretch=Math.max(stretch,Math.abs(diff));
                            scale=Math.max(scale,Math.max(values[a+k],values[b+k]));
                        } else {
                            rotation+=diff*diff;
                            double sum=(double)values[a+k]+values[b+k];
                            opposite+=sum*sum;
                        }
                    }
                    double turn=Math.min(rotation,opposite);
                    changes[j]|=move>0 || turn>0 || stretch>0;
                    moving[j]|=changes[j];
                    speed=Math.max(speed,Math.sqrt(move)/dt);
                    // Shortest-arc normalized lerp has norm >= sqrt(.5) before normalization.
                    spin=Math.max(spin,(stretch+scale*3*Math.sqrt(turn))/dt);
                }
            }
            boolean closed=true;
            for(int p=0;p<stride;p+=components)
                closed&=samePose(values,p,values,values.length-stride+p,components);
            // Store the shortest adjacent run for each turning point. Broad movements
            // already receive intermediate targets. Protect short runs from being skipped.
            var span=new double[count];
            Arrays.fill(span,Double.POSITIVE_INFINITY);
            for(int p=0;p<stride;p+=components) if(changes[p/components]) {
                for(int from=0,to;from<components;from=to) {
                    to=from==0?3:from==3?7:10;
                    int previous=0;
                    for(int i=1;i<count;i++) {
                        if((i&255)==0) Budget.poll();
                        if(i==count-1 || turns(values,(i-1)*stride+p,i*stride+p,(i+1)*stride+p,from,to)) {
                            double run=times[i]-times[previous];
                            span[i]=Math.min(span[i],run);
                            span[previous]=Math.min(span[previous],run);
                            previous=i;
                        }
                    }
                }
            }
            var extrema=new double[count];
            int n=0;
            if(closed) span[0]=Math.min(span[0],span[count-1]);
            for(int i=closed?0:1;i<count-1;i++) if(Double.isFinite(span[i])) {
                extrema[n]=times[i];
                span[n++]=span[i];
            }
            var clip=new Clip(times,values,changes,speed,spin,closed,Arrays.copyOf(extrema,n),Arrays.copyOf(span,n));
            shared.put((String)row,clip);
            clips.add(clip);
        }
        require(!clips.isEmpty() && clips.size()<=16 && clips.size()==rows(report,"animations").size(),
            "Invalid Native animation count");
        var controls=rig.containsKey("controls")
            ?NativeControls.read(sub(rig,"controls"),parts,clips.size(),remaining):null;
        boolean runtime=report.containsKey("runtime_animation");
        require(runtime==sub(rig,"controls").containsKey("independent"),"Invalid runtime animation skeleton");
        var animation=runtime?RuntimeAnimation.read(report,controls):null;
        return new NativeRig(parts,clips,moving,components,controls,animation);
    }
    /** Translation in display-local blocks followed by an xyzw quaternion and optional positive xyz scale. */
    public void pose(int clip,int group,double phase,float[] out) {
        require(clip>=0 && clip<clips.size() && phase>=0 && phase<=1 && group>=0 && group<groups() && out.length>=components,"Invalid Native pose");
        if(components==7 && out.length>=10) out[7]=out[8]=out[9]=1;
        if(phase==0) phase=0; // binarySearch distinguishes negative zero from the first key.
        var c=clips.get(clip);
        int i=Arrays.binarySearch(c.times,phase),stride=groups()*components;
        if(i>=0) {
            System.arraycopy(c.poses,i*stride+group*components,out,0,components);
            return;
        }
        i=-i-2;
        double f=(phase-c.times[i])/(c.times[i+1]-c.times[i]);
        int a=i*stride+group*components,b=a+stride;
        for(int k=0;k<3;k++) out[k]=(float)(c.poses[a+k]*(1-f)+c.poses[b+k]*f);
        for(int k=7;k<components;k++) out[k]=(float)(c.poses[a+k]*(1-f)+c.poses[b+k]*f);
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

    static List<Geometry> bake(Scene source,Map<String,Object> options,Budget budget,Map<String,Object> report) {
        try(var bank=new NativeBank(source,budget)) { return bake(source,options,budget,report,bank); }
    }
    static List<Geometry> bake(Scene source,Map<String,Object> options,Budget budget,Map<String,Object> report,
                               NativeBank bank) {
        var clips=Animation.select(source,options);
        try(var reserve=budget.reserve((8L<<20)+1024L*source.bones.size())) {
            var page=bank.prepare(options,clips);
            var controls=page.controls();
            var layout=page.layout();
            var scene=layout.scene();
            var plan=layout.motion();
            require(plan.withinLimit() && !plan.groups().isEmpty(),"Native motion exceeds 64 displays ("+
                plan.groups().size()+" groups, runtime_bones="+rows(options,"runtime_bones")+")");
            var pose=new Animation.Pose(scene,layout.active());
            report.put("native_sampled_bones",pose.size());
            layout.bind().pose(scene,0,pose);
            var geometry=new ArrayList<Geometry>();
            for(var box:scene.boxes) geometry.add(new Geometry(box,pose.matrix,12*box.bone()));
            var encoder=new Encoder(scene,options,plan,pose,budget,controls);
            var animations=new ArrayList<Object>();
            var tracks=new ArrayList<String>();
            double[] all=empty();
            for(var clip:clips) {
                var bounds=empty();
                String encoded=encoder.encode(clip,pose,bounds);
                tracks.add(encoded);
                // Include rounded key error and continuous sweep between decoded keys.
                double padding=.05+encoder.sweep;
                for(int i=0;i<3;i++) { bounds[i]-=padding; bounds[i+3]+=padding; }
                union(all,bounds);
                int rate=clip.rate();
                animations.add(map("name",clip.name,"mode",clip.mode,"seconds",clip.length,"rate",rate,
                    "playback_seconds",rate==0?0:307200.0/rate,"windows",1,"world_bounds",Product.worldBounds(bounds,options)));
            }
            report.put("native_motion",map("version",plan.scaled()?SCALED_VERSION:VERSION,"parts",plan.groups().stream().map(NativeMotion.Group::cubes).toList(),
                "tracks",tracks));
            if(controls!=null) sub(report,"native_motion").put("controls",controls.report(source,options,plan));
            if(RuntimeAnimation.enabled(options))
                report.put("runtime_animation",RuntimeAnimation.report(options,clips,layout.library()));
            report.put("motion_bounds",Product.worldBounds(all,options));
            report.put("animations",animations);
            report.put("input_cubes",scene.boxes.size());
            report.put("instances",plan.groups().size());
            report.put("native_samples",encoder.samples);
            report.put("native_group_error",encoder.tolerance);
            report.put("native_track_error",encoder.maxError);
            if(encoder.tolerance>0) source.warnings.add("Approximate Native grouping enabled, bound "+encoder.tolerance+" author pixels at probes");
            return geometry;
        }
    }

    private static final class Encoder {
        final Scene scene;
        final List<NativeMotion.Group> groups;
        final double[] origin,inverse,relative=new double[12],q=new double[4];
        final double scale,tolerance;
        final double[][] boxes;
        final boolean scaled,runtime;
        final double[] radii;
        double maxError,sweep;
        final Budget budget;
        int remaining=LIMIT,samples;
        final NativeControls.Plan controls;
        Encoder(Scene scene,Map<String,Object> options,NativeMotion.Plan plan,Animation.Pose bind,Budget budget,
                NativeControls.Plan controls) {
            this.controls=controls;
            this.scene=scene; this.groups=plan.groups(); this.budget=budget;
            tolerance=get(options,"native_group_error",0);
            scaled=plan.scaled();
            runtime=RuntimeAnimation.enabled(options);
            boxes=new double[scene.bones.size()][];
            for(var box:scene.boxes) {
                int bone=box.bone();
                if(boxes[bone]==null) boxes[bone]=empty();
                union(boxes[bone],new Geometry(box,bind.matrix,12*bone).bounds);
            }
            var world=sub(options,"world");
            origin=xyz(world,"origin");
            scale=get(world,"scale",1)/16;
            radii=new double[groups.size()];
            for(int i=0;i<groups.size();i++) for(int bone:groups.get(i).bones()) {
                double r2=0;
                for(int k=0;k<3;k++) {
                    double d=Math.max(Math.abs(boxes[bone][k]-origin[k]),Math.abs(boxes[bone][k+3]-origin[k]));
                    r2+=d*d;
                }
                radii[i]=Math.max(radii[i],Math.sqrt(r2));
            }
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
            int size=8+(scaled?40:28)*groups.size();
            int cost=size+(controls==null?0:controls.keyBytes());
            require((intervals+1L)*cost<=remaining,"Native motion and runtime bone tracks exceed 1 MiB per model");
            require((intervals+1L)*size<=remaining,"Native motion exceeds 1 MiB per model");
            var times=new TreeSet<Double>();
            for(int i=0;i<=intervals;i++) {
                if((i&255)==0) budget.check();
                times.add((double)i/intervals);
            }
            for(double t:clip.knots()) if(t>0 && t<clip.length) {
                budget.check();
                times.add(t/clip.length);
                require(times.size()<=remaining/size,"Native motion exceeds 1 MiB per model");
            }
            // Runtime evaluation keeps the exact authored discontinuity. Give the vanilla baseline
            // both one-sided limits instead of smoothing a step across an entire interpolation tick.
            if(runtime) for(double t:clip.jumps()) if(t>0 && t<=clip.length) {
                budget.check();
                double phase=t/clip.length;
                times.add(Math.max(0,phase-4e-13));
                times.add(phase);
                times.add(Math.min(1,phase+4e-13));
                require(times.size()<=remaining/cost,"Native runtime discontinuities exceed 1 MiB per model");
            }
            for(int pass=0;pass<=8;pass++) {
                if(controls!=null) controls.begin(times.size(),remaining,size);
                require(times.size()<=remaining/size,"Native motion exceeds 1 MiB per model");
                var data=write(clip,pose,bounds,times,size);
                boolean dense=clip.needsDenseProbes();
                int count=times.size();
                double worst=0;
                for(int a=0;a<data.capacity()-size;a+=size) {
                    double left=data.getDouble(a),right=data.getDouble(a+size);
                    if(right-left<1e-12) continue;
                    double error=0;
                    for(double f:dense?DENSE:REGULAR) {
                        double phase=left+(right-left)*f;
                        evaluate(clip,phase,pose);
                        error=Math.max(error,probe(data,a,size,f,pose));
                    }
                    if(error>.05) {
                        require(times.add((left+right)*.5),"Native track resolution exhausted");
                        require(times.size()<=remaining/size,"Native motion exceeds 1 MiB per model");
                    }
                    worst=Math.max(worst,error);
                }
                if(times.size()!=count) continue;
                sweep=sweep(data,size);
                maxError=Math.max(maxError,worst);
                // Only remove interior constant records. Preserve both boundaries of every hold.
                byte[] bytes=data.array();
                int end=size;
                for(int a=size;a<bytes.length;a+=size) {
                    if((a/size&127)==0) budget.check();
                    if(a+size<bytes.length && Arrays.equals(bytes,a+8,a+size,bytes,a-size+8,a)
                        && Arrays.equals(bytes,a+8,a+size,bytes,a+size+8,a+size*2)) continue;
                    if(end!=a) System.arraycopy(bytes,a,bytes,end,size);
                    end+=size;
                }
                remaining-=end;
                if(controls!=null) remaining-=controls.finish();
                return Base64.getEncoder().encodeToString(end==bytes.length?bytes:Arrays.copyOf(bytes,end));
            }
            throw new IllegalArgumentException("Native interpolation exceeds 0.05 author pixels: "+clip.name);
        }
        // For p(t) = translation + R(t)*S(t)*v, the error from the endpoint chord is
        // bounded by max |p''| / 8. Normalized quaternion lerp has angular speed at most
        // 4*tan(angle/4), and |angular acceleration| <= speed * 4*(1-dot)/(1+dot).
        // The same bound covers constant-speed slerp between these keys.
        private double sweep(ByteBuffer data,int size) {
            double pad=0;
            for(int a=8;a+size<data.capacity();a+=size) {
                budget.check();
                for(int i=0,u=a;i<groups.size();i++,u+=scaled?40:28) {
                    double dot=0,left=0,right=0,stretch=0,maxScale=1;
                    for(int k=12;k<28;k+=4) {
                        double x=data.getFloat(u+k),y=data.getFloat(u+k+size);
                        dot+=x*y; left+=x*x; right+=y*y;
                    }
                    double cos=Math.min(1,Math.abs(dot)/Math.sqrt(left*right));
                    if(cos==1) continue;
                    if(scaled) for(int k=28;k<40;k+=4) {
                        double x=data.getFloat(u+k),y=data.getFloat(u+k+size);
                        stretch=Math.max(stretch,Math.abs(x-y));
                        maxScale=Math.max(maxScale,Math.max(x,y));
                    }
                    double ratio=(1-cos)/(1+cos),omega=4*Math.sqrt(ratio);
                    pad=Math.max(pad,radii[i]*omega*(maxScale*(omega+4*ratio)+2*stretch)/8);
                }
            }
            return pad;
        }
        private static final double[] REGULAR={.25,.5,.75},DENSE={.125,.25,.38196601125,.5,.75,.875};
        private void evaluate(Animation clip,double phase,Animation.Pose pose) {
            budget.check();
            require((long)++samples*pose.size()<=MAX_BONE_SAMPLES && (long)samples*scene.boxes.size()<=MAX_CUBE_SAMPLES,
                "Native motion sampling budget exceeded");
            clip.pose(scene,phase*clip.length,pose);
            if(controls!=null) controls.validate(pose);
        }
        private final double[] decoded=new double[12],representative=new double[12];
        /** Replay the float server keys, including the world-origin conjugation, against bind geometry. */
        private double probe(ByteBuffer data,int a,int size,double f,Animation.Pose pose) {
            double worst=0;
            int base=a+8;
            for(var group:groups) {
                double dot=0,norm=0;
                for(int i=12;i<28;i+=4) dot+=(double)data.getFloat(base+i)*data.getFloat(base+size+i);
                for(int i=0;i<4;i++) {
                    int u=base+12+4*i;
                    double v=q[i]=data.getFloat(u)*(1-f)+data.getFloat(u+size)*(dot<0?-f:f);
                    norm+=v*v;
                }
                double x=q[0],y=q[1],z=q[2],w=q[3],s=2/norm;
                decoded[0]=1-s*(y*y+z*z); decoded[1]=s*(x*y-z*w); decoded[2]=s*(x*z+y*w);
                decoded[4]=s*(x*y+z*w); decoded[5]=1-s*(x*x+z*z); decoded[6]=s*(y*z-x*w);
                decoded[8]=s*(x*z-y*w); decoded[9]=s*(y*z+x*w); decoded[10]=1-s*(x*x+y*y);
                if(scaled) for(int k=0;k<3;k++) {
                    int u=base+28+4*k;
                    double v=data.getFloat(u)*(1-f)+data.getFloat(u+size)*f;
                    for(int r=0;r<12;r+=4) decoded[r+k]*=v;
                }
                for(int r=0;r<12;r+=4) {
                    decoded[r+3]=0;
                    decoded[r+3]=(data.getFloat(base+r)*(1-f)+data.getFloat(base+size+r)*f)/scale+
                        origin[r/4]-Affine.dot(decoded,r,origin);
                }
                for(int bone:group.bones()) {
                    require(pose.shown[bone],"Native motion cannot hide bones");
                    Affine.compose(pose.matrix,12*bone,inverse,12*bone,relative,0);
                    require(TrackEncoder.det(relative,0)>1e-9,"Native reflection or degenerate scale");
                    if(bone==group.bones().getFirst()) System.arraycopy(relative,0,representative,0,12);
                    else require(NativeMotion.matches(representative,0,relative,0,boxes[bone],tolerance),
                        "Native group diverged between animation keys");
                    NativeMotion.checkAxes(relative,0);
                    for(int r=0;r<12;r+=4) {
                        double lo=relative[r+3]-decoded[r+3],hi=lo;
                        for(int k=0;k<3;k++) {
                            double d=relative[r+k]-decoded[r+k];
                            double l=boxes[bone][k]*d,h=boxes[bone][k+3]*d;
                            lo+=Math.min(l,h);
                            hi+=Math.max(l,h);
                        }
                        worst=Math.max(worst,Math.max(-lo,hi));
                    }
                }
                base+=scaled?40:28;
            }
            return worst;
        }
        private ByteBuffer write(Animation clip,Animation.Pose pose,double[] bounds,TreeSet<Double> times,int size) {
            var data=ByteBuffer.allocate(Math.multiplyExact(times.size(),size));
            double[] expected=new double[12],matrix=new double[12];
            for(double phase:times) {
                evaluate(clip,phase,pose);
                if(controls!=null) controls.write(phase,pose,clip);
                int start=data.position();
                data.putDouble(phase);
                for(var g:groups) {
                    for(int bone:g.bones()) {
                        int p=12*bone;
                        require(pose.shown[bone],"Native motion cannot hide bones");
                        Affine.compose(pose.matrix,p,inverse,p,relative,0);
                        if(bone==g.bones().getFirst()) System.arraycopy(relative,0,expected,0,12);
                        require(NativeMotion.matches(expected,0,relative,0,boxes[bone],tolerance),
                            "Native group diverged at an animation key");
                    }
                    // Emit the very same representative that bounded each member.
                    System.arraycopy(expected,0,relative,0,12);
                    require(TrackEncoder.det(relative,0)>0,"Invalid Native rotation");
                    for(int i=0;i<3;i++) {
                        double v=(Affine.dot(relative,4*i,origin)-origin[i])*scale;
                        require(Math.abs(v)<=65536,"Native translation outside supported range");
                        data.putFloat((float)v);
                    }
                    if(scaled) for(int i=0;i<3;i++) {
                        double v=Math.hypot(Math.hypot(relative[i],relative[i+4]),relative[i+8]);
                        require(v>0 && v<=65536,"Invalid Native scale");
                        expected[i]=v;
                        for(int r=0;r<12;r+=4) relative[r+i]/=v;
                    }
                    for(int i=0;i<3;i++) for(int j=0;j<3;j++) {
                        double dot=0;
                        for(int k=0;k<3;k++) dot+=relative[i+4*k]*relative[j+4*k];
                        require(Math.abs(dot-(i==j?1:0))<1e-7,"Native motion requires rigid transforms");
                    }
                    // DisplayRenderer.ItemDisplayRenderer rotates the item by pi about Y after
                    // applying the entity transformation. Product.create applies the matching
                    // model-space turn. The static item geometry is relative to the configured
                    // world origin, so conjugate the relative bone transform by that origin.
                    Tape.rotation(relative,q);
                    for(int i=0;i<4;i++) data.putFloat((float)q[i]);
                    if(scaled) for(int i=0;i<3;i++) data.putFloat((float)expected[i]);
                }
                // Replay rounded keys too. Subdivision cannot repair an inaccurate endpoint.
                double error=probe(data,start,0,0,pose);
                require(error<=.05,"Native key exceeds 0.05 author pixels");
                maxError=Math.max(maxError,error);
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
            return data;
        }
    }
}

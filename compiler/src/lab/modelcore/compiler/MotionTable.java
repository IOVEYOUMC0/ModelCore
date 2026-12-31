package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.compiler.Geometry.*;

/** Group descendants of one driven ancestor. Geometry is baked in the rest frame.
 * Every window uses a uniform grid selected against a denser oracle and authored keys.
 * A single conservative top-level tree is shared by all windows of a clip. */
final class MotionTable {
    static final class Group {
        final int bone;
        final List<Geometry> parts=new ArrayList<>();
        final double[] restBounds=empty(),local=empty(),inverse=new double[12];
        double[] origin;
        Group(int bone) { this.bone=bone; }
        // Use Python's directional support points only to choose the quantization origin.
        // All source corners still participate in reach, framing and BVH bounds.
        private double[] quantizationOrigin() {
            int count=parts.stream().mapToInt(Geometry::corners).sum();
            if(count<=96) return mid(restBounds);
            double[] points=new double[3*count],bounds=empty();
            int p=0;
            for(var part:parts) for(int k=0;k<part.corners();k++) for(int j=0;j<3;j++)
                points[p++]=part.corner(j,k);
            for(int k=0;k<400;k++) {
                Budget.poll();
                double z=1-2*(k+.5)/400,turn=(k+.5)*Math.PI*(3-Math.sqrt(5)),r=Math.sqrt(1-z*z);
                double x=r*Math.cos(turn),y=r*Math.sin(turn),best=Double.NEGATIVE_INFINITY;
                int at=0;
                for(int i=0;i<points.length;i+=3) {
                    double dot=points[i]*x+points[i+1]*y+points[i+2]*z;
                    if(dot>best) { best=dot; at=i; }
                }
                for(int i=0;i<3;i++) {
                    bounds[i]=Math.min(bounds[i],points[at+i]);
                    bounds[i+3]=Math.max(bounds[i+3],points[at+i]);
                }
            }
            return mid(bounds);
        }
        void prepare(double[] bind,boolean quantize) {
            origin=quantize && bone>=0?quantizationOrigin():mid(restBounds);
            if(bone<0) return;
            int a=12*bone;
            for(int i=0;i<3;i++) for(int j=0;j<3;j++) {
                double r=inverse[4*i+j]=bind[a+4*j+i];
                inverse[4*i+3]+=r*(origin[j]-bind[a+4*j+3]);
            }
        }
    }
    final Scene scene;
    List<Group> groups;
    final List<Animation> clips;
    final double[] bounds=empty(),centre;
    final double unit,tolerance,span;
    final Budget budget;
    final Animation.Pose pose;
    double[] scratch;
    int samples,depth;
    double worst;
    MotionTable(Scene scene,List<Geometry> geometry,Map<String,Object> options,Budget budget) {
        this.scene=scene; this.budget=budget;
        int maxSamples=integer(options.getOrDefault("sample_budget",300000));
        require(maxSamples>=3 && maxSamples<=300000,"sample_budget outside 3..300000");
        clips=Animation.select(scene,options);
        tolerance=get(options,"tolerance",.05);
        span=get(options,"window",clips.stream().anyMatch(c->c.length>4)?.5:.25);
        require(span>=.1 && span<=10 && tolerance>=.002 && tolerance<=1,"Invalid window or tolerance");
        int[] group=new int[scene.bones.size()];
        for(int i=0;i<group.length;i++) {
            int p=scene.bones.get(i).parent();
            group[i]=scene.initiallyHidden.get(i)?i:p<0?-1:group[p];
            for(var c:clips) if(c.moves(i)) group[i]=i;
        }
        var byBone=new LinkedHashMap<Integer,Group>();
        for(var g:geometry) {
            var set=byBone.computeIfAbsent(group[g.bone],Group::new);
            set.parts.add(g); union(set.restBounds,g.bounds);
        }
        groups=List.copyOf(byBone.values());
        var rest=new Animation.Pose(scene);
        Animation.bind().pose(scene,0,rest);
        double[] bind=rest.matrix;
        // Only drivers and their ancestors contribute a time-dependent matrix. Other
        // descendants are already represented exactly by the rest-space primitives.
        var active=new BitSet(group.length);
        for(var g:groups) for(int i=g.bone;i>=0 && !active.get(i);i=scene.bones.get(i).parent()) active.set(i);
        pose=new Animation.Pose(scene,active.stream().toArray());
        for(var g:groups) g.prepare(bind,false);
        var sharing=new Sharing(groups.size());
        scratch=new double[groups.size()*13];
        for(var clip:clips) {
            var plan=plan(clip);
            plans.put(clip,plan);
            long total=(long)plan.windows*(plan.grid*(plan.dense?2:1)+1)+2L*plan.keys.length;
            for(int grid:plan.extra.values()) total+=(long)(grid-plan.grid)*(plan.dense?2:1);
            require(total<=maxSamples && total*pose.size()<=8_000_000,
                "Animation sample budget exceeded for "+clip.name+": "+total+" probes, "+pose.size()+" active bones");
            measuredParts=0;
            for(int w=0;w<plan.windows;w++) {
                var probe=plan.forWindow(w);
                for(double t:times(clip,probe,w)) {
                    measure(clip,time(clip,plan,w,t));
                    sharing.refine();
                }
            }
            if(primary==null && Double.isFinite(bounds[0])) {
                primary=clip;
                union(frameBounds,bounds);
            }
        }
        sharing.merge(bind);
        require(Double.isFinite(bounds[0]),"No visible geometry");
        centre=mid(bounds);
        double reach=Math.max(.001,extent(bounds));
        for(Group g:groups) {
            if(g.bone<0) {
                g.origin=centre;
                for(int j=0;j<6;j++) reach=Math.max(reach,Math.abs(g.restBounds[j]-centre[j%3]));
            }
            for(int j=0;j<6;j++) reach=Math.max(reach,60./63.5*Math.abs(g.restBounds[j]-g.origin[j%3]));
            reach=Math.max(reach,extent(g.restBounds));
            for(var part:g.parts) for(double h:part.half) reach=Math.max(reach,h);
        }
        unit=60/reach;
    }
    // Refine equivalence classes for every sampled bind-relative transform. Compare all
    // components and visibility after hash lookup, including the identity (static) class.
    private final class Sharing {
        final int n;
        final int[] owner,next,table,chain;
        final double[] data;
        boolean unique;
        Sharing(int count) {
            n=count+1;
            owner=new int[n]; next=new int[n]; chain=new int[n];
            table=new int[Integer.highestOneBit(n)*4];
            data=new double[13*n];
            data[0]=data[5]=data[10]=data[12]=1;
        }
        void refine() {
            if(unique) return;
            Arrays.fill(table,-1);
            int classes=0;
            for(int i=0;i<n;i++) {
                int at=13*i;
                if(i>0) {
                    System.arraycopy(scratch,at-13,data,at,13);
                    double[] origin=groups.get(i-1).origin;
                    for(int r=0;r<3;r++) for(int j=0;j<3;j++)
                        data[at+4*r+3]-=data[at+4*r+j]*origin[j];
                }
                int hash=owner[i];
                for(int j=at;j<at+13;j++) hash=31*hash+Double.hashCode(data[j]+0.);
                int slot=(hash^(hash>>>16))&(table.length-1);
                int match=table[slot];
                while(match>=0) {
                    if(owner[i]==owner[match] && Arrays.equals(data,at,at+13,data,13*match,13*match+13)) break;
                    match=chain[match];
                }
                if(match<0) {
                    next[i]=i;
                    chain[i]=table[slot];
                    table[slot]=i;
                    classes++;
                } else next[i]=match;
            }
            System.arraycopy(next,0,owner,0,n);
            unique=classes==n;
        }
        void merge(double[] bind) {
            var shared=new LinkedHashMap<Integer,Group>();
            for(int i=1;i<n;i++) {
                var old=groups.get(i-1);
                int bone=owner[i]==0?-1:groups.get(owner[i]-1).bone;
                Group g=shared.computeIfAbsent(bone,Group::new);
                g.parts.addAll(old.parts); union(g.restBounds,old.restBounds);
            }
            groups=List.copyOf(shared.values());
            for(var g:groups) g.prepare(bind,true);
            scratch=new double[13*groups.size()];
        }
    }
    private void evaluate(Animation clip,double t,double[] dst,int k) {
        budget.check();
        clip.pose(scene,t,pose);
        require(++samples<=1800000 && (long)samples*pose.size()<=48_000_000,"Total pose budget exceeded");
        for(Group g:groups) {
            if(g.bone<0) {
                dst[k]=dst[k+5]=dst[k+10]=1;
                for(int i=0;i<3;i++) dst[k+4*i+3]=g.origin[i];
            } else Affine.compose(pose.matrix,12*g.bone,g.inverse,0,dst,k);
            dst[k+12]=g.bone<0 || pose.shown[g.bone]?1:0;
            k+=13;
        }
    }
    /** Evaluate exact source nodes for a candidate spacing which does not divide the dense grid. */
    private int optionalSamples;
    boolean canRefine(int n) {
        int cost=(n+1)*6;
        // Optional node searches get at most 1/20 of the global evaluation budget.
        if(optionalSamples+cost>Math.min(90000,2400000/Math.max(1,pose.size()))) return false;
        optionalSamples+=cost;
        return true;
    }
    void evaluateNode(Animation clip,int window,int node,int nodes,double[] dst) {
        double x=(double)node/nodes;
        evaluate(clip,time(clip,plans.get(clip),window,x),dst,0);
    }
    private long measuredParts;
    private void measure(Animation clip,double t) {
        evaluate(clip,t,scratch,0);
        for(int k=0;k<scratch.length;k+=13) {
            if(scratch[k+12]==0) continue;
            for(int i=0;i<12;i++) if(i%4!=3) {
                while(Math.abs(scratch[k+i])>7.99*(1<<shift)) {
                    require(++shift<=6,"Animation scale overflow");
                }
            }
            Group g=groups.get(k/13);
            // An affine image of the group's rest AABB encloses every transformed
            // primitive. Skip only when that entire enclosure is already inside the
            // measured hull, keeping the exact bounds and the work limit.
            boolean inside=true;
            for(int i=0;i<3 && inside;i++) {
                int r=k+4*i;
                double lo=scratch[r+3],hi=lo;
                for(int j=0;j<3;j++) {
                    double x=scratch[r+j]*(g.restBounds[j]-g.origin[j]);
                    double y=scratch[r+j]*(g.restBounds[j+3]-g.origin[j]);
                    lo+=Math.min(x,y); hi+=Math.max(x,y);
                }
                inside=lo>=bounds[i] && hi<=bounds[i+3];
            }
            if(inside) continue;
            if((measuredParts+=g.parts.size())>40_000_000)
                throw new IllegalArgumentException("Geometry sample budget exceeded for "+clip.name);
            for(var part:g.parts) for(int i=0;i<3;i++) {
                int r=k+4*i;
                if(part.triangle()) {
                    for(double[] p:part.vertices) {
                        double x=scratch[r+3];
                        for(int j=0;j<3;j++) x+=scratch[r+j]*(p[j]-g.origin[j]);
                        bounds[i]=Math.min(bounds[i],x); bounds[i+3]=Math.max(bounds[i+3],x);
                    }
                    continue;
                }
                double centre=scratch[r+3],half=0;
                for(int j=0;j<3;j++) {
                    centre+=scratch[r+j]*(part.centre[j]-g.origin[j]);
                    double axis=0;
                    for(int a=0;a<3;a++) axis+=scratch[r+a]*part.axes[4*a+j];
                    half+=Math.abs(axis)*part.half[j];
                }
                bounds[i]=Math.min(bounds[i],centre-half);
                bounds[i+3]=Math.max(bounds[i+3],centre+half);
            }
        }
    }
    private static void align(double[] range) {
        for(int i=0;i<3;i++) {
            range[i]=Math.floor(range[i]*512)/512;
            range[i+3]=Math.ceil(range[i+3]*512)/512;
        }
    }
    private record Plan(int windows,int grid,double[] keys,boolean dense,Map<Integer,Integer> extra) {
        Plan(int windows,int grid,double[] keys,boolean dense) { this(windows,grid,keys,dense,Map.of()); }
        Plan forWindow(int w) { return extra.containsKey(w)?new Plan(windows,extra.get(w),keys,dense,extra):this; }
    }
    // V5 has 12-bit interval counts *inside* each window. When a decimal step
    // cannot lie on the window boundary, fit a common exact lattice only for
    // the affected windows. No timestamp rounding or relaxation of pose error.
    private static int denominator(double t,double duration) {
        var a=java.math.BigDecimal.valueOf(t);
        var b=java.math.BigDecimal.valueOf(duration);
        int places=Math.max(a.scale(),b.scale());
        var x=a.setScale(places).unscaledValue();
        var y=b.setScale(places).unscaledValue();
        var q=y.divide(y.gcd(x));
        return q.bitLength()>23?Integer.MAX_VALUE:q.intValue();
    }
    private static int gcd(int a,int b) {
        while(b!=0) { int rem=a%b; a=b; b=rem; }
        return a;
    }
    private static Map<Integer,Integer> lattice(double[] jumps,int[] denominators,double length,int windows) {
        var intervals=new HashMap<Integer,Integer>();
        for(int i=0;i<jumps.length;i++) {
            if((i&255)==0) Budget.poll();
            int n=denominators[i]/gcd(denominators[i],windows);
            if(n==1) continue;
            if(n>4095) return null;
            int w=(int)(jumps[i]*windows/length);
            int old=intervals.getOrDefault(w,1);
            int common=old/gcd(old,n)*n;
            if(common>4095) return null;
            intervals.put(w,common);
        }
        return intervals;
    }
    private final Map<Animation,Plan> plans=new IdentityHashMap<>();
    private Plan plan(Animation clip) {
        if(clip.length==0) return new Plan(1,2,new double[0],false);
        double[] keys=clip.knots(),jumps=clip.jumps();
        int want=Math.max(1,round(clip.length/span));
        require(keys.length<=20000 && want<=1024,"Animation window or key budget exceeded");
        // Align discontinuities to window boundaries, so both sides have independent poses.
        int windows=want;
        Map<Integer,Integer> extra=Map.of();
        if(jumps.length>0) {
            double best=Double.POSITIVE_INFINITY;
            for(int w=1;w<=1024;w++) {
                budget.check();
                boolean fits=true;
                for(double t:jumps) {
                    double x=t*w/clip.length;
                    if(Math.abs(x-Math.rint(x))>1e-8) { fits=false; break; }
                }
                if(fits && Math.abs(w-want)<best) { windows=w; best=Math.abs(w-want); }
            }
            if(!Double.isFinite(best)) {
                int[] denominators=Arrays.stream(jumps).mapToInt(t->denominator(t,clip.length)).toArray();
                for(int w=1;w<=1024;w++) {
                    if(Math.abs(w-want)>=best) continue;
                    var candidate=lattice(jumps,denominators,clip.length,w);
                    if(candidate!=null) { extra=candidate; windows=w; best=Math.abs(w-want); }
                }
                require(Double.isFinite(best),"Step time cannot be aligned to 1024 windows and 4095 V5 intervals: "+clip.name);
            }
        } else if(keys.length>2) {
            for(int w=Math.max(1,(int)Math.ceil(want/1.8));w<want;w++) {
                if((keys.length-1)%w!=0) continue;
                int density=(int)Math.ceil(clip.length/w*96);
                int n=density<=24?24:density<=48?48:120;
                boolean aligned=true;
                for(double t:keys) {
                    double x=t*w*n/clip.length;
                    if(Math.abs(x-Math.rint(x))>.002) { aligned=false; break; }
                }
                if(aligned) { windows=w; break; }
            }
            // A uniform authored cadence can straddle the middle of the requested
            // windows (e.g. nine intervals split in two). Rounding the cadence below
            // then fits different poses on either side of a key. Try one additional
            // window only when every window can end on an authored key.
            int intervals=keys.length-1;
            if(windows==want && want>1 && want<1024 && intervals%want!=0
                    && intervals%(want+1)==0 && !clip.procedural()) {
                boolean uniform=true;
                for(int i=0;i<keys.length;i++) {
                    if(Math.abs(keys[i]*intervals/clip.length-i)>1e-7) { uniform=false; break; }
                }
                if(uniform) windows++;
            }
        }
        int grid=48;
        while(grid<clip.length/windows*256) grid*=2;
        if(clip.procedural()) {
            // Retain the Python procedural cadence, independently of the denser error oracle.
            int cadence=proceduralGrid(clip.length/windows);
            grid=cadence*Math.max(2,2*((grid+2*cadence-1)/(2*cadence)));
        } else if(keys.length>2) {
            // Preserve the authored sample cadence (e.g. 24 Hz) as an exact divisor.
            int cadence=Math.max(1,round((keys.length-1.)/windows));
            if(cadence<=grid/2) grid=2*cadence*((grid+2*cadence-1)/(2*cadence));
        }
        int minimum=grid;
        if(!extra.isEmpty()) extra.replaceAll((w,n)->2*n*Math.ceilDiv(minimum,2*n));
        return new Plan(windows,grid,keys,clip.needsDenseProbes(),extra);
    }
    private static int proceduralGrid(double seconds) {
        for(int n:new int[]{24,48,60,96,120,144,240,480}) if(seconds*96<=n+1e-6) return n;
        return 480;
    }
    private double[] times(Animation clip,Plan plan,int w) {
        double length=clip.length;
        int n=plan.grid;
        if(length==0) return new double[]{0,.5,1};
        int first=0,last=plan.keys.length;
        while(first<last) {
            int mid=(first+last)>>>1;
            if(plan.keys[mid]*plan.windows/length<=w) first=mid+1;
            else last=mid;
        }
        while(last<plan.keys.length && plan.keys[last]*plan.windows/length<=w+1) last++;
        int offset=n+1+2*(last-first);
        double[] times=new double[offset+(plan.dense?n:0)];
        for(int k=0;k<=n;k++) times[k]=(double)k/n;
        for(int k=first,i=n+1;k<last;k++) {
            double x=plan.keys[k]*plan.windows/length-w;
            if(plan.extra.containsKey(w)) {
                double node=Math.rint(x*n)/n;
                if(Math.abs(node-x)<=4*Math.ulp(w+x)) x=node;
            }
            times[i++]=x;
            times[i++]=Math.max(0,x-1e-8);
        }
        // Off-lattice probes catch procedural oscillations aliased at both nodes and midpoints.
        if(plan.dense) for(int k=0;k<n;k++)
            times[offset+k]=(k+.25+.5*((k+.5)*.6180339887498949%1))/n;
        return times;
    }
    private static double time(Animation clip,Plan plan,int w,double x) {
        double t=clip.length*(w+x)/plan.windows;
        if(!plan.extra.isEmpty()) {
            int index=Arrays.binarySearch(plan.keys,t);
            if(index<0) {
                index=-1-index;
                double eps=4*Math.ulp(t);
                if(index>0 && t-plan.keys[index-1]<=eps) t=plan.keys[index-1];
                else if(index<plan.keys.length && plan.keys[index]-t<=eps) t=plan.keys[index];
            }
        }
        return x==1 && w+1<plan.windows?Math.nextDown(t):t;
    }
    double[] frame(double pitch,double yaw,boolean spin) {
        double[] origin=mid(frameBounds);
        double radius=0,rise=0,across=0,along=0;
        double c=Math.cos(pitch),s=Math.sin(pitch),cy=Math.cos(yaw),sy=Math.sin(yaw);
        Plan plan=plans.get(primary);
        int count=0;
        for(var g:groups) for(var p:g.parts) count+=p.corners();
        try(var reserved=budget.reserve(24L*count)) {
            double[][] corners=new double[groups.size()][];
            int index=0;
            for(var g:groups) {
                double[] data=corners[index++]=new double[3*g.parts.stream().mapToInt(Geometry::corners).sum()];
                int at=0;
                for(var part:g.parts) for(int b=0;b<part.corners();b++) for(int j=0;j<3;j++)
                    data[at++]=part.corner(j,b)-g.origin[j];
            }
            boolean first=true;
            for(int w=0;w<plan.windows;w++) for(double t:times(primary,plan.forWindow(w),w)) {
                evaluate(primary,time(primary,plan,w,t),scratch,0);
                int k=0;
                for(Group g:groups) {
                    double[] data=corners[k/13];
                    if(scratch[k+12]!=0 && (first || g.bone>=0)) for(int b=0;b<data.length;b+=3) {
                        if((b&8191)==0) budget.check();
                        double x=data[b],y=data[b+1],z=data[b+2];
                        double a=scratch[k]*x+scratch[k+1]*y+scratch[k+2]*z+scratch[k+3]-origin[0];
                        double h=scratch[k+4]*x+scratch[k+5]*y+scratch[k+6]*z+scratch[k+7]-origin[1];
                        double d=scratch[k+8]*x+scratch[k+9]*y+scratch[k+10]*z+scratch[k+11]-origin[2];
                        double r=Math.sqrt(a*a+d*d);
                        radius=Math.max(radius,r);
                        rise=Math.max(rise,Math.abs(h)*c+Math.abs(s)*r);
                        across=Math.max(across,Math.abs(a*cy-d*sy));
                        along=Math.max(along,Math.abs(h*c-(a*sy+d*cy)*s));
                    }
                    k+=13;
                }
                first=false;
            }
        }
        double fit=Math.min(37/Math.max(.001,radius),31/Math.max(.001,rise));
        return new double[]{(origin[0]-centre[0])*unit,(origin[1]-centre[1])*unit,(origin[2]-centre[2])*unit,
            fit/unit,Math.min(37,(spin?radius:across)*fit),Math.min(31,(spin?rise:along)*fit)};
    }
    int shift,stored;
    private Animation primary;
    private final double[] frameBounds=empty();
    List<Object> write(Tape tape,int table) {
        var reports=new ArrayList<Object>();
        var encoder=new TrackEncoder(this,tape);
        for(var clip:clips) {
            var plan=plans.get(clip);
            int windows=plan.windows;
            int cadence=clip.procedural()?proceduralGrid(clip.length/windows):0;
            require(windows<=1024,"Too many animation windows");
            int stride=2+2*groups.size(),dir=tape.alloc(windows*stride);
            double[][] ranges=new double[groups.size()][];
            for(int g=0;g<groups.size();g++) ranges[g]=groups.get(g).bone<0?groups.get(g).local.clone():empty();
            for(int w=0;w<windows;w++) {
                var pending=new BitSet(groups.size());
                for(int g=0;g<groups.size();g++) if(groups.get(g).bone>=0) pending.set(g);
                Plan probe=plan.forWindow(w);
                while(!pending.isEmpty()) {
                    double[] times=times(clip,probe,w);
                    long size=(long)times.length*scratch.length;
                    try(var gridMemory=budget.reserve(size*8+probe.grid*160L+scratch.length*8L+1024)) {
                        var grid=new double[Math.toIntExact(size)];
                        for(int k=0;k<times.length;k++) evaluate(clip,time(clip,probe,w,times[k]),grid,k*scratch.length);
                        for(int g=pending.nextSetBit(0);g>=0;g=pending.nextSetBit(g+1))
                            if(encoder.fit(dir+w*stride+2+g*2,grid,g,probe.grid,times,ranges[g],clip,w,cadence))
                                pending.clear(g);
                    }
                    if(pending.isEmpty()) break;
                    require(probe.grid<=2048 && probe.grid<plan.grid*16,
                        "Cannot represent bone "+groups.get(pending.nextSetBit(0)).bone+" in "+clip.name+
                        " window "+w+" at tolerance "+tolerance+" (jump, visibility or fixed-point precision)");
                    probe=new Plan(windows,probe.grid*2,plan.keys,true,plan.extra);
                }
            }
            encoder.compact(dir,windows,stride,dir+windows*stride);
            stored=encoder.stored;
            double[] box=empty();
            for(var r:ranges) {
                if(!Double.isFinite(r[0])) Arrays.fill(r,0);
                for(int j=0;j<6;j++) r[j]=Math.clamp(r[j],-63.9,63.9);
                union(box,r);
            }
            align(box);
            int base=tape.size;
            var tree=new Index(tape,base,ranges,true,28-depth);
            int root=tree.build(box,0);
            depth=Math.max(depth,tree.depth);
            for(int w=0;w<windows;w++) {
                tape.data[dir+w*stride]=base;
                tape.data[dir+w*stride+1]=root;
            }
            tape.data[table]=clip.rate();
            tape.data[table+1]=windows | List.of("loop","once","hold").indexOf(clip.mode)<<16;
            tape.data[table+2]=dir;
            tape.bounds(table+4,box);
            table+=8;
            for(int i=0;i<6;i++) box[i]=box[i]/unit+centre[i%3];
            reports.add(map("name",clip.name,"seconds",clip.length,"mode",clip.mode,"windows",windows,
                "active_bones",pose.size(),"step_windows",plan.extra.size(),"rate",clip.rate(),"playback_seconds",clip.length==0?0:307200./clip.rate(),"box",box));
        }
        return reports;
    }
}

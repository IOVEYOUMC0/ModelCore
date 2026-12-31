package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.require;

/** Group geometry by relative motion, independently of the renderer and Bukkit. */
public final class NativeMotion {
    public record Policy(int maxEntities,double hz,double lodDistance) {
        public Policy {
            require(maxEntities>=1 && maxEntities<=1024 && hz>0 && hz<=20 &&
                lodDistance>0 && lodDistance<=256,"Invalid Native motion budget");
        }
        public static Policy defaults() { return new Policy(64,10,48); }
        public int ticks(double distance) {
            require(Double.isFinite(distance) && distance>=0,"Invalid view distance");
            if(distance>lodDistance) return 0;
            double interval=Math.ceil(20/hz)*(distance>lodDistance/2?2:1);
            return (int)Math.min(Integer.MAX_VALUE,interval);
        }
    }
    public record Group(List<Integer> bones,List<Integer> cubes,boolean moving) {}
    public record Plan(List<Group> groups,Policy policy,int samples,boolean scaled) {
        public Plan(List<Group> groups,Policy policy,int samples) { this(groups,policy,samples,false); }
        public boolean withinLimit() { return groups.size()<=policy.maxEntities; }
        /** One metadata update per moving group per viewer per interval. Excludes spawn/despawn. */
        public double updatesPerSecond(double distance,int viewers) {
            require(viewers>=0,"Invalid viewer count");
            int ticks=policy.ticks(distance);
            return ticks==0?0:groups.stream().filter(Group::moving).count()*20.0*viewers/ticks;
        }
    }

    private static final double EPS=1e-7;
    private final Scene scene;
    private final Budget budget;
    private final Animation.Pose[] stack=new Animation.Pose[11];
    private final int[] bones,owner,next;
    private final boolean[] bound,moving;
    private final double[] inverse,relative;
    private int samples;
    private long comparisons;
    private boolean export,verify,scaled,recheck;
    private final double tolerance;
    private final double[][] bounds;
    private final boolean[] divergent,inexact;
    private final int[] heads,links;
    private final long[] cells;

    public static Plan plan(Scene scene,Map<String,Object> options,Policy policy,Budget budget) {
        try(var reserve=budget.reserve(skeletonBytes(scene))) {
            var clips=NativeBank.planningClips(scene,options,Animation.select(scene,options));
            var skeleton=fold(scene,clips,budget,NativeControls.plan(scene,options,clips));
            Plan plan=plan(skeleton,options,policy,budget,false,clips);
            if(skeleton.scene==scene) return plan;
            // Public group membership always uses the caller's original bone indices.
            var groups=new ArrayList<Group>();
            for(var g:plan.groups) {
                var members=new TreeSet<Integer>();
                for(int i:g.cubes) members.add(scene.boxes.get(i).bone());
                groups.add(new Group(List.copyOf(members),g.cubes,g.moving));
            }
            return new Plan(List.copyOf(groups),policy,plan.samples,plan.scaled);
        }
    }
    record Skeleton(Scene scene,int[] active,NativeControls.Plan controls) {}
    static long skeletonBytes(Scene scene) {
        return 256L*(scene.bones.size()+ (long)scene.boxes.size());
    }
    /** Collapse only constant rigid subtrees. The original scene is also used by Ray.
     * Keep source indices for animation layers, mount frames and the exported cube lists. */
    static Skeleton fold(Scene scene,List<Animation> clips,Budget budget) {
        return fold(scene,clips,budget,null);
    }
    static Skeleton fold(Scene scene,List<Animation> clips,Budget budget,NativeControls.Plan controls) {
        require(scene.triangles.isEmpty() && !scene.boxes.isEmpty(),"Native groups require cuboids");
        int n=scene.bones.size();
        var keep=controls==null?new BitSet(n):(BitSet)controls.keep.clone();
        var scaled=new BitSet(n);
        for(var clip:clips) clip.scaleBones(scaled,0);
        for(int i=0;i<n;i++) {
            budget.check();
            int parent=scene.bones.get(i).parent();
            // Rotated descendants of non-uniform scales need their own shear validation.
            if(parent>=0 && scaled.get(parent)) scaled.set(i);
            if(parent<0 || scaled.get(i)) keep.set(i);
            for(var clip:clips) if(clip.moves(i)) { keep.set(i); break; }
        }
        for(int i=n-1;i>=0;i--) if(keep.get(i)) {
            int parent=scene.bones.get(i).parent();
            if(parent>=0) keep.set(parent);
        }
        if(keep.cardinality()==n) return new Skeleton(scene,null,controls);
        var folded=new Scene();
        folded.bones.addAll(scene.bones);
        folded.textures.addAll(scene.textures);
        int[] owner=new int[n];
        double[] matrices=new double[12*n],local=new double[12];
        for(int i=0;i<n;i++) {
            budget.check();
            if(keep.get(i)) { owner[i]=i; continue; }
            var b=scene.bones.get(i);
            int p=b.parent();
            owner[i]=owner[p];
            Affine.set(local,0,b.pivot(),b.rotation(),0,null);
            if(keep.get(p)) System.arraycopy(local,0,matrices,12*i,12);
            else Affine.compose(matrices,12*p,local,0,matrices,12*i);
        }
        for(var box:scene.boxes) {
            budget.check();
            int bone=box.bone();
            if(keep.get(bone)) folded.boxes.add(box);
            else {
                double[] transform=new double[12];
                Affine.compose(matrices,12*bone,box.transform(),0,transform,0);
                folded.boxes.add(new Scene.Box(owner[bone],box.centre(),box.half(),transform,box.faces(),box.glow()));
            }
        }
        return new Skeleton(folded,keep.stream().toArray(),controls);
    }
    static Plan plan(Skeleton skeleton,Map<String,Object> options,Policy policy,Budget budget,boolean export,List<Animation> clips) {
        Scene scene=skeleton.scene;
        NativeModel.validateMaterials(scene);
        try(var memory=budget.reserve(4096L*scene.bones.size()+(4L<<20)); var scope=budget.enter()) {
            double tolerance=Data.get(options,"native_group_error",0);
            require(tolerance>=0 && tolerance<=.05,"native_group_error must be 0..0.05 author pixels");
            var planner=new NativeMotion(scene,budget,tolerance,skeleton.active);
            // Class refinement can split but never merge these initial control partitions.
            // Equal motion in every authored clip must not fuse independently controllable parts.
            if(skeleton.controls!=null) {
                var first=new HashMap<Integer,Integer>();
                for(int i=0;i<planner.bones.length;i++) {
                    int control=skeleton.controls.sourceOwner(planner.bones[i]);
                    // -1 is one ordinary partition too. Exporting a locator must not
                    // turn every unrelated rigid bone into a separate display.
                    first.putIfAbsent(control,i);
                    planner.owner[i]=first.get(control);
                }
            }
            planner.export=export;
            for(var clip:clips) {
                if(export && !RuntimeAnimation.enabled(options)) require(clip.jumps().length==0,"Native motion cannot interpolate jumps in "+clip.name);
                planner.sample(clip);
            }
            // Tolerance is non-transitive. After a class splits, its new representative must
            // also satisfy earlier probes, including clips processed before the split.
            if(planner.recheck) {
                planner.verify=true;
                for(var clip:clips) planner.sample(clip);
                for(int i=0;i<planner.owner.length;i++) if(planner.divergent[i]) planner.owner[i]=i;
            }
            return planner.finish(policy);
        }
    }

    private NativeMotion(Scene scene,Budget budget,double tolerance,int[] active) {
        this.tolerance=tolerance;
        this.scene=scene;
        this.budget=budget;
        bones=scene.boxes.stream().mapToInt(Scene.Box::bone).distinct().sorted().toArray();
        int n=bones.length;
        owner=new int[n]; next=new int[n];
        heads=new int[Integer.highestOneBit(n)*4];
        links=new int[n]; cells=new long[n];
        bounds=new double[n][];
        divergent=new boolean[n];
        inexact=new boolean[n];
        bound=new boolean[n]; moving=new boolean[n];
        inverse=new double[12*n]; relative=new double[12*n];
        Arrays.setAll(stack,i->new Animation.Pose(scene,active));
    }

    private void sample(Animation clip) {
        int count=Math.min(4096,Math.max(16,(int)Math.ceil(clip.length*4)));
        var events=new TreeSet<Double>();
        boolean dense=clip.needsDenseProbes();
        for(int k=0;k<=count;k++) {
            events.add(clip.length*k/count);
            if(dense && k<count) events.add(clip.length*(k+.38196601125)/count);
        }
        for(double[] keys:List.of(clip.knots(),clip.jumps())) for(double t:keys) {
            budget.check();
            if(t<0 || t>clip.length) continue;
            events.add(t);
            if(t>0) events.add(Math.nextDown(t));
            if(t<clip.length) events.add(Math.nextUp(t));
            require(events.size()<=65536,"Native event budget exceeded");
        }
        double a=events.first();
        var left=stack[0];
        var right=stack[1];
        evaluate(clip,a,left);
        for(double b:events.tailSet(a,false)) {
            evaluate(clip,b,right);
            refine(clip,a,b,left,right,2);
            var t=left; left=right; right=t;
            a=b;
        }
    }

    private void refine(Animation clip,double a,double b,Animation.Pose left,Animation.Pose right,int depth) {
        if(b-a<=1e-6 || depth==stack.length) return;
        double mid=(a+b)/2;
        var centre=stack[depth];
        evaluate(clip,mid,centre);
        boolean split=false;
        for(int bone:bones) {
            split=left.shown[bone]!=centre.shown[bone] || right.shown[bone]!=centre.shown[bone];
            for(int k=12*bone;k<12*bone+12 && !split;k++)
                split=Math.abs(centre.matrix[k]-(left.matrix[k]+right.matrix[k])/2)>1e-5;
            if(split) break;
        }
        if(split) {
            refine(clip,a,mid,left,centre,depth+1);
            refine(clip,mid,b,centre,right,depth+1);
        }
    }

    private void evaluate(Animation clip,double t,Animation.Pose pose) {
        budget.check();
        require((long)++samples*pose.size()<=1_000_000,"Native motion sample budget exceeded");
        clip.pose(scene,t,pose);
        var m=pose.matrix;
        if(samples==1 && !verify && tolerance>0) for(var box:scene.boxes) {
            budget.check();
            int i=Arrays.binarySearch(bones,box.bone());
            if(bounds[i]==null) bounds[i]=Geometry.empty();
            Geometry.union(bounds[i],new Geometry(box,m,12*box.bone()).bounds);
        }
        for(int i=0;i<bones.length;i++) {
            int bone=bones[i],p=12*bone,r=12*i;
            boolean shown=pose.shown[bone];
            if(export) require(shown,"Native motion cannot hide bones");
            if(shown) {
                // One bind across all clips. Orthogonal columns allow an exact inverse,
                // including positive, non-uniform scales.
                require(TrackEncoder.det(m,p)>1e-9,"Native reflection or degenerate scale");
                for(int c=0;c<3;c++) {
                    double length=dot(m,p+c,p+c);
                    scaled|=Math.abs(length-1)>=1e-7;
                    if(export && !bound[i]) require(Math.abs(length-1)<1e-7,"Native requires unit scale at bind");
                    require(length>0 && Double.isFinite(length),"Invalid Native axis");
                    for(int j=0;j<c;j++) require(Math.abs(dot(m,p+c,p+j))<=1e-6*Math.sqrt(length*dot(m,p+j,p+j)),
                        "Native shear cannot be baked");
                    if(!bound[i]) {
                        int row=r+4*c;
                        for(int j=0;j<3;j++) inverse[row+j]=m[p+4*j+c]/length;
                        inverse[row+3]=-(inverse[row]*m[p+3]+inverse[row+1]*m[p+7]+inverse[row+2]*m[p+11]);
                    }
                }
                bound[i]=true;
                Affine.compose(m,p,inverse,r,relative,r);
                if(export) checkAxes(relative,r);
                for(int j=0;j<12;j++) {
                    double value=relative[r+j];
                    require(Double.isFinite(value),"Invalid Native pose");
                    moving[i]|=Math.abs(value-(j%5==0?1:0))>EPS;
                }
            } else moving[i]=true;
        }
        if(verify) {
            for(int i=0;i<bones.length;i++) if(i!=owner[i] && pose.shown[bones[i]] && !equal(i,owner[i]))
                divergent[i]=true;
            return;
        }
        partition(pose.shown);
    }

    private void partition(boolean[] visible) {
        // The previous class is a rolling fingerprint. Check its representative first.
        // Only splits need a spatial index, and a singleton can never merge again.
        int axis=-1;
        for(int i=0;i<bones.length;i++) {
            int parent=owner[i];
            if(parent==i) continue;
            boolean shown=visible[bones[i]];
            if(shown==visible[bones[parent]] && (!shown || equal(i,parent))) continue;
            if(axis<0) {
                Arrays.fill(heads,-1);
                System.arraycopy(owner,0,next,0,owner.length);
                axis=0;
                if(tolerance==0) {
                    double spread=0;
                    for(int k=0;k<12;k++) {
                        double d=Math.abs(relative[12*i+k]-relative[12*parent+k]);
                        if(d>spread) { spread=d; axis=k; }
                    }
                }
            }
            // Different translations can cancel rotations at a remote pivot. In error
            // mode bucket only by history and visibility, then test the full bind AABB.
            int range=shown && tolerance==0?1:0;
            long cell=cells[i]=range==0?0:(long)Math.floor(relative[12*i+axis]/(4*EPS));
            int best=i;
            for(int delta=-range;delta<=range;delta++) {
                long key=cell+delta;
                for(int j=heads[bucket(owner[i],key,shown)];j>=0;j=links[j]) {
                    if(++comparisons%4096==0) budget.check();
                    require(comparisons<=64_000_000,"Native grouping budget exceeded");
                    if(j<best && parent==owner[j] && key==cells[j] && shown==visible[bones[j]]
                            && (!shown || equal(i,j))) best=j;
                }
            }
            next[i]=best;
            if(best!=i && (tolerance>0 || inexact[best])) recheck=true;
            if(best==i) {
                int slot=bucket(owner[i],cell,shown);
                links[i]=heads[slot];
                heads[slot]=i;
            }
        }
        if(axis>=0) System.arraycopy(next,0,owner,0,owner.length);
    }

    private int bucket(int owner,long cell,boolean shown) {
        long mixed=(owner*0x9e3779b9L+cell*0x85ebca6bL+(shown?1:0));
        return (int)(mixed^(mixed>>>32)) & (heads.length-1);
    }
    private static double dot(double[] m,int a,int b) {
        return m[a]*m[b]+m[a+4]*m[b+4]+m[a+8]*m[b+8];
    }
    static void checkAxes(double[] relative,int r) {
        for(int a=0;a<3;a++) for(int b=0;b<a;b++)
            require(Math.abs(dot(relative,r+a,r+b))<EPS*Math.sqrt(dot(relative,r+a,r+a)*dot(relative,r+b,r+b)),
                "Native relative shear cannot be represented by left rotation and scale");
    }
    private boolean equal(int i,int j) {
        if(tolerance>0) return matches(relative,12*i,relative,12*j,bounds[i],tolerance);
        boolean exact=true;
        for(int k=0;k<12;k++) {
            double diff=relative[12*i+k]-relative[12*j+k];
            if(Math.abs(diff)>EPS) return false;
            exact&=diff==0;
        }
        inexact[i]|=!exact;
        return true;
    }
    static boolean matches(double[] left,int a,double[] right,int b,double[] box,double tolerance) {
        if(tolerance>0) {
            // Convex Euclidean displacement attains its maximum at an AABB corner.
            for(int corner=0;corner<8;corner++) {
                double sum=0;
                for(int r=0;r<12;r+=4) {
                    double d=left[a+r+3]-right[b+r+3];
                    for(int k=0;k<3;k++) d+=(left[a+r+k]-right[b+r+k])*box[k+3*((corner>>k)&1)];
                    sum+=d*d;
                }
                if(sum>tolerance*tolerance) return false;
            }
            return true;
        }
        for(int j=0;j<12;j++) if(Math.abs(left[a+j]-right[b+j])>EPS) return false;
        return true;
    }
    private Plan finish(Policy policy) {
        var members=new LinkedHashMap<Integer,List<Integer>>();
        var cubes=new HashMap<Integer,List<Integer>>();
        var active=new HashSet<Integer>();
        for(int i=0;i<bones.length;i++) if(bound[i]) {
            members.computeIfAbsent(owner[i],k->new ArrayList<>()).add(bones[i]);
            if(moving[i]) active.add(owner[i]);
        }
        for(int i=0;i<scene.boxes.size();i++) {
            budget.check();
            int b=Arrays.binarySearch(bones,scene.boxes.get(i).bone());
            if(bound[b]) cubes.computeIfAbsent(owner[b],k->new ArrayList<>()).add(i);
        }
        var groups=new ArrayList<Group>();
        members.forEach((id,list)->groups.add(new Group(List.copyOf(list),List.copyOf(cubes.get(id)),active.contains(id))));
        return new Plan(List.copyOf(groups),policy,samples,scaled);
    }
}

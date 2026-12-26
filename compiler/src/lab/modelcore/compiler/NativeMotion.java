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
    public record Plan(List<Group> groups,Policy policy,int samples) {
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
    private boolean export;

    public static Plan plan(Scene scene,Map<String,Object> options,Policy policy,Budget budget) {
        return plan(scene,options,policy,budget,false);
    }
    static Plan plan(Scene scene,Map<String,Object> options,Policy policy,Budget budget,boolean export) {
        require(scene.triangles.isEmpty() && !scene.boxes.isEmpty(),"Native groups require cuboids");
        require(scene.boxes.stream().noneMatch(Scene.Box::glow) &&
            scene.textures.stream().allMatch(t->t.frames()==1),"Native groups cannot preserve emissive or animated textures");
        try(var memory=budget.reserve(4096L*scene.bones.size()+(4L<<20)); var scope=budget.enter()) {
            var planner=new NativeMotion(scene,budget);
            planner.export=export;
            for(var clip:Animation.select(scene,options)) {
                if(export) require(clip.jumps().length==0,"Native motion cannot interpolate jumps in "+clip.name);
                planner.sample(clip);
            }
            return planner.finish(policy);
        }
    }

    private NativeMotion(Scene scene,Budget budget) {
        this.scene=scene;
        this.budget=budget;
        bones=scene.boxes.stream().mapToInt(Scene.Box::bone).distinct().sorted().toArray();
        int n=bones.length;
        owner=new int[n]; next=new int[n];
        bound=new boolean[n]; moving=new boolean[n];
        inverse=new double[12*n]; relative=new double[12*n];
        Arrays.setAll(stack,i->new Animation.Pose(scene));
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
        require((long)++samples*scene.bones.size()<=1_000_000,"Native motion sample budget exceeded");
        clip.pose(scene,t,pose);
        var m=pose.matrix;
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
                    if(export) require(Math.abs(length-1)<1e-7,"Native motion requires rigid bones without scaling");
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
                for(int j=0;j<12;j++) {
                    double value=relative[r+j];
                    require(Double.isFinite(value),"Invalid Native pose");
                    moving[i]|=Math.abs(value-(j%5==0?1:0))>EPS;
                }
            } else moving[i]=true;
            // Split existing classes only. A later coincidence never erases a past difference.
            next[i]=i;
            for(int j=owner[i];j<i;j++) {
                if(++comparisons%4096==0) budget.check();
                require(comparisons<=64_000_000,"Native grouping budget exceeded");
                if(owner[i]!=owner[j] || next[j]!=j || shown!=pose.shown[bones[j]]) continue;
                if(!shown || equal(r,j*12)) { next[i]=j; break; }
            }
        }
        System.arraycopy(next,0,owner,0,owner.length);
    }

    private static double dot(double[] m,int a,int b) {
        return m[a]*m[b]+m[a+4]*m[b+4]+m[a+8]*m[b+8];
    }
    private boolean equal(int a,int b) {
        for(int j=0;j<12;j++) if(Math.abs(relative[a+j]-relative[b+j])>EPS) return false;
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
        return new Plan(List.copyOf(groups),policy,samples);
    }
}

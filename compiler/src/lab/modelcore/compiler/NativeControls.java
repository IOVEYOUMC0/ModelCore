package lab.modelcore.compiler;

import java.nio.ByteBuffer;
import java.util.*;

import static lab.modelcore.compiler.Data.*;

/**
 * Optional v1 extension inside a Native rig. Part transforms remain relative to the item's bind.
 * Local keyframes are sampled before rigid grouping so an animated parent without cubes survives.
 * The correction for a part is determined by its nearest controlled ancestor, never by its index.
 */
public final class NativeControls {
    public static final int VERSION=1;
    private static final int MAX_NODES=128, WIDTH=8;
    public record Node(int source,String key,String id,String name,int parent,List<Double> pivot,
                       List<Double> rotation,boolean writable,boolean locator) {}
    private record Track(double[] times,float[] values) {}
    private final List<Node> nodes;
    private final List<Track> tracks;
    private final int[] owners,parts;
    // Reuse the existing server-side cube map. Distinguish an empty control, a
    // separable part and a rigid group spanning more than one source node.
    private final int[][] partBones;
    private final int[] parents;
    private volatile Map<String,Integer> aliases;
    public record Spring(int node,List<Double> influence,List<Double> minimum,List<Double> maximum,
                         double frequency,double damping,double weight,double threshold,List<Double> drive) {}
    private final List<Spring> springs;
    public List<Spring> springs() { return springs; }
    private List<Spring> springs(Map<String,Object> config) {
        if(config.isEmpty()) return List.of();
        require(integer(config.get("version"))==1,"Unknown runtime_springs version");
        var specs=sub(config,"nodes");
        require(specs.size()<=bones,"Too many runtime_springs");
        var list=new ArrayList<Spring>();
        var used=new BitSet();
        for(var entry:specs.entrySet()) {
            int node=resolve(entry.getKey());
            require(nodes.get(node).writable() && !used.get(node),"Expected unique writable runtime_springs target "+entry.getKey());
            used.set(node);
            var spec=obj(entry.getValue());
            for(var field:spec.keySet()) require(Set.of("influence","min","max","frequency","damping","weight","threshold","drive")
                .contains(field),"Unknown runtime_springs field "+field);
            var influence=axes(spec,"influence",1);
            var min=axes(spec,"min",-30);
            var max=axes(spec,"max",30);
            for(int i=0;i<3;i++) require(min.get(i)>=-180 && min.get(i)<=0 && max.get(i)>=0 && max.get(i)<=180,
                "Invalid runtime_springs limits at "+entry.getKey());
            double f=get(spec,"frequency",3),d=get(spec,"damping",.75),w=get(spec,"weight",1),t=get(spec,"threshold",.01);
            require(f>=.05 && f<=15 && d>=.05 && d<=4 && w>=0 && w<=1 && t>=1e-6 && t<=1,
                "Invalid runtime_springs settings at "+entry.getKey());
            list.add(new Spring(node,influence,min,max,f,d,w,t,axes(spec,"drive",0)));
        }
        return List.copyOf(list);
    }
    private static List<Double> axes(Map<String,Object> spec,String key,double value) {
        var v=spec.containsKey(key)?vec(spec.get(key),3):new double[]{value,value,value};
        for(double d:v) require(Math.abs(d)<=3600,"Invalid runtime_springs axis "+key);
        return List.of(v[0],v[1],v[2]);
    }
    private final int bones;
    private final List<Double> origin;
    private final double unit;
    private final double[] minimum,maximum;

    private NativeControls(List<Node> nodes,int bones,List<Track> tracks,int[] owners,int[] parts,
                           List<Double> origin,double unit,int[][] partBones,int[] parents,Map<String,Object> config) {
        this.partBones=partBones;
        this.parents=parents;
        this.nodes=List.copyOf(nodes);
        this.bones=bones;
        this.springs=springs(config);
        this.tracks=List.copyOf(tracks);
        this.owners=owners;
        this.parts=parts;
        this.origin=origin;
        this.unit=unit;
        minimum=new double[bones];
        maximum=new double[bones];
        Arrays.fill(minimum,Double.POSITIVE_INFINITY);
        for(var track:tracks) for(int p=7;p<track.values.length;p+=WIDTH) {
            int i=(p/WIDTH)%bones;
            minimum[i]=Math.min(minimum[i],track.values[p]);
            maximum[i]=Math.max(maximum[i],track.values[p]);
        }
        // Between two keys the local scale is a convex combination. Bound all
        // ancestor products before an instance tries to invert an animated frame.
        var low=minimum.clone();
        var high=maximum.clone();
        for(int i=0;i<bones;i++) {
            int parent=nodes.get(i).parent;
            if(parent>=0) {
                low[i]*=low[parent];
                high[i]*=high[parent];
            }
            require(low[i]>=1./4096 && high[i]<=4096,"Unsupported Native scale chain at "+nodes.get(i).key);
        }
    }
    public List<Node> nodes() { return nodes; }
    public int bones() { return bones; }
    /** Immutable per-skeleton index, built only on first named lookup. */
    public int resolve(String key) {
        if(key==null || key.isBlank()) throw new IllegalArgumentException("Expected a Native bone or locator");
        var table=aliases;
        if(table==null) aliases=table=index();
        Integer value=table.get(key);
        if(value==null) throw new IllegalArgumentException("Unknown runtime node "+key);
        if(value<0) throw new IllegalArgumentException("Ambiguous runtime node "+key+"; use a full path or canonical key");
        return value;
    }
    private Map<String,Integer> index() {
        var map=new HashMap<String,Integer>();
        var paths=new String[nodes.size()];
        for(int i=0;i<nodes.size();i++) {
            var n=nodes.get(i);
            String prefix=n.parent<0?"":paths[n.parent];
            // Bound the quadratic prefix expansion of deep hierarchies.
            paths[i]=prefix!=null && n.name.length()<4096-prefix.length()?prefix+"/"+n.name:null;
            for(String label:new String[]{n.id,n.name,paths[i]}) if(label!=null && label.length()<=4096 && !label.isBlank()) {
                map.merge(label,i,(a,b)->a.equals(b)?a:-1);
                map.merge((n.locator?"locator:":"bone:")+label,i,(a,b)->a.equals(b)?a:-1);
            }
        }
        for(int i=0;i<nodes.size();i++) map.put(nodes.get(i).key,i);
        return Map.copyOf(map);
    }
    public boolean matches(int node,int ancestor,boolean subtree) {
        for(int i=node;i>=0;i=subtree?nodes.get(i).parent:-1) if(i==ancestor) return true;
        return false;
    }
    /** 0 = no geometry, 1 = whole part, -1 = only part of a merged group. */
    public int coverage(int part,int node,boolean subtree) {
        var n=nodes.get(node);
        if(n.locator) return 0;
        int count=0;
        for(int bone:partBones[part]) {
            for(int i=bone;i>=0;i=subtree?parents[i]:-1) if(i==n.source) { count++; break; }
        }
        return count==0?0:count==partBones[part].length?1:-1;
    }
    /** Fold all ordered visibility rules before testing a rigid part for mixed membership.
     * Sizes include the unexported static source branches. Positive stamps show, negative hide.
     * The newest matching rule wins, including explicit child overrides of a parent rule. */
    public final class Visibility {
        private final int[] direct=new int[parents.length],subtree=new int[parents.length];
        private int sequence;
        private Visibility() {}
        public void set(int node,boolean descendants,boolean show) {
            var n=nodes.get(node);
            if(!n.locator) {
                int stamp=++sequence;
                (descendants?subtree:direct)[n.source]=show?stamp:-stamp;
            }
        }
        public BitSet hiddenParts() {
            int[] inherited=subtree.clone();
            var hidden=new BitSet();
            for(int i=0;i<parents.length;i++) {
                int parent=parents[i];
                if(parent>=0 && Math.abs(inherited[parent])>Math.abs(inherited[i]))
                    inherited[i]=inherited[parent];
                int last=Math.abs(inherited[i])>Math.abs(direct[i])?inherited[i]:direct[i];
                if(last<0) hidden.set(i);
            }
            var parts=new BitSet();
            for(int part=0;part<partBones.length;part++) {
                int[] bones=partBones[part];
                if(bones.length==0) continue;
                boolean hide=hidden.get(bones[0]);
                for(int bone:bones) if(hidden.get(bone)!=hide)
                    throw new UnsupportedOperationException("Merged geometry for Native part "+part+
                        " (source bones "+bones[0]+" and "+bone+"), export separate runtime_bones");
                parts.set(part,hide);
            }
            return parts;
        }
    }
    public Visibility visibility() { return new Visibility(); }
    public int parts() { return parts.length; }
    /** Nearest independent runtime or writable ancestor. Legacy static branches use -1. */
    public int partOwner(int part) { return parts[part]; }
    public int sourceOwner(int bone) { return owners[bone]; }
    public double origin(int axis) { return origin.get(axis); }
    public double unit() { return unit; }
    public double minimumScale(int node) { return minimum[node]; }
    public double maximumScale(int node) { return maximum[node]; }
    public boolean compatible(NativeControls other) {
        return other!=null && nodes.equals(other.nodes) && origin.equals(other.origin) && unit==other.unit &&
            Arrays.equals(owners,other.owners) && Arrays.equals(parts,other.parts);
    }
    boolean sameTrack(int clip,NativeControls other,int slot) {
        if(!compatible(other) || !springs.equals(other.springs) || !Arrays.deepEquals(partBones,other.partBones) ||
                !Arrays.equals(parents,other.parents)) return false;
        var a=tracks.get(clip);
        var b=other.tracks.get(slot);
        return Arrays.equals(a.times,b.times) && Arrays.equals(a.values,b.values);
    }
    /** Local translation in author pixels, xyzw rotation and positive uniform scale per bone. */
    public void sample(int clip,double phase,double[] dst) {
        require(clip>=0 && clip<tracks.size() && phase>=0 && phase<=1 && dst.length>=bones*WIDTH,"Invalid Native control sample");
        var track=tracks.get(clip);
        int i=Arrays.binarySearch(track.times,phase==0?0:phase);
        int left=i>=0?i:-i-2,right=i>=0?i:left+1;
        double weight=i>=0?0:(phase-track.times[left])/(track.times[right]-track.times[left]);
        var values=track.values;
        int offset=left*bones*WIDTH,target=right*bones*WIDTH;
        for(int p=0;p<bones*WIDTH;p+=WIDTH) {
            double dot=0,norm=0;
            for(int k=p+3;k<p+7;k++) dot+=(double)values[offset+k]*values[target+k];
            for(int k=p;k<p+WIDTH;k++) {
                boolean q=k>=p+3 && k<p+7;
                double v=dst[k]=values[offset+k]*(1-weight)+values[target+k]*(q && dot<0?-weight:weight);
                if(q) norm+=v*v;
            }
            double inv=1/Math.sqrt(norm);
            for(int k=p+3;k<p+7;k++) dst[k]*=inv;
        }
    }

    /** Preserve these source bones in geometry variants, including locator and control ancestry. */
    public static BitSet protectedBones(Scene scene,Map<String,Object> options) {
        var explicit=new LinkedHashMap<>(options);
        explicit.remove("runtime_animation");
        var plan=plan(scene,explicit,List.of());
        return plan==null?new BitSet():(BitSet)plan.keep.clone();
    }

    static Plan plan(Scene scene,Map<String,Object> options,List<Animation> clips) {
        boolean dynamic=RuntimeAnimation.enabled(options);
        if(!dynamic && !options.containsKey("runtime_bones") && !options.containsKey("runtime_locators")) return null;
        var bones=rows(options,"runtime_bones");
        var locators=rows(options,"runtime_locators");
        require((dynamic || bones.size()+locators.size()>0) && bones.size()+locators.size()<=MAX_NODES,
            "Expected 1..128 runtime_bones and runtime_locators combined");
        var plan=new Plan(scene);
        for(Object value:bones) {
            String name=selector(value);
            var target=ModelPose.resolve(scene,name.startsWith("bone#") || name.startsWith("bone:")?name:"bone:"+name);
            require(!plan.writable.get(target.bone()),"Duplicate runtime bone "+name);
            plan.writable.set(target.bone());
            plan.keep.set(target.bone());
        }
        for(Object value:locators) {
            String name=selector(value);
            var target=ModelPose.resolve(scene,name.startsWith("locator#") || name.startsWith("locator:")?name:"locator:"+name);
            int index=scene.locators.indexOf(target.locator());
            require(index>=0 && !plan.locators.get(index),"Duplicate runtime locator "+name);
            plan.locators.set(index);
            plan.keep.set(target.bone());
        }
        if(dynamic) {
            require(scene.bones.size()+scene.locators.size()<=MAX_NODES,"Runtime animation exceeds 128 bones and locators");
            plan.keep.set(0,scene.bones.size());
            plan.locators.set(0,scene.locators.size());
            for(int bone=0;bone<scene.bones.size();bone++) {
                if(scene.bones.get(bone).parent()<0) plan.independent.set(bone);
                for(var clip:clips) if(clip.moves(bone)) { plan.independent.set(bone); break; }
            }
        }
        plan.independent.or(plan.writable);
        for(int i=scene.bones.size()-1;i>=0;i--) {
            int parent=scene.bones.get(i).parent();
            require(parent>=-1 && parent<i,"Invalid runtime bone hierarchy");
            if(plan.keep.get(i) && parent>=0) plan.keep.set(parent);
        }
        require(plan.keep.cardinality()+plan.locators.cardinality()<=MAX_NODES,
            "Runtime bone and locator ancestry exceeds 128 nodes");
        plan.active=plan.keep.stream().toArray();
        for(int i=0,n=0;i<scene.bones.size();i++) {
            Budget.poll();
            int parent=scene.bones.get(i).parent();
            if(plan.keep.get(i)) plan.index[i]=n++;
            plan.owner[i]=plan.independent.get(i)?plan.index[i]:parent<0?-1:plan.owner[parent];
            // A world-locked child may cancel only part of its parent's change. Applying the same
            // correction to the subtree would be incorrect. Fail at compilation, before publication.
            if(!dynamic && parent>=0 && (plan.keep.get(i) || plan.owner[i]>=0))
                for(var clip:clips) require(!clip.globalRotation(i),
                    "Native runtime bones do not support global rotation at "+scene.bones.get(i).name()+" in "+clip.name);
        }
        return plan;
    }
    private static String selector(Object value) {
        require(value instanceof String s && !s.isBlank() && s.length()<=4096,"Invalid runtime node name");
        return (String)value;
    }

    static final class Plan {
        final BitSet keep=new BitSet(),writable=new BitSet(),locators=new BitSet(),independent=new BitSet();
        final int[] owner,index;
        private final List<String> tracks=new ArrayList<>();
        private final double[] matrix=new double[12],quaternion=new double[4],zero=new double[3];
        private int[] active;
        private ByteBuffer pending;
        private final Scene source;
        Plan(Scene scene) {
            source=scene;
            owner=new int[scene.bones.size()];
            index=new int[owner.length];
            Arrays.fill(index,-1);
        }
        int keyBytes() { return 8+WIDTH*4*active.length; }
        /** Control owner for an original source bone, or -1 when its subtree is not controlled. */
        int sourceOwner(int bone) {
            return owner[Objects.checkIndex(bone, owner.length)];
        }
        void begin(int count,int remaining,int partSize) {
            require((long)count*(partSize+keyBytes())<=remaining,
                "Native motion and runtime bone tracks exceed 1 MiB per model ("+active.length+" retained bones)");
            pending=ByteBuffer.allocate(count*keyBytes());
        }
        void validate(Animation.Pose pose) {
            for(int bone:active) {
                int p=10*bone;
                var v=pose.state;
                if(!pose.shown[bone]) throw new IllegalArgumentException("Native runtime node "+bone+" is hidden");
                if(!(v[p+6]>0 && v[p+6]<=64 && v[p+6]==v[p+7] && v[p+6]==v[p+8]))
                    throw new IllegalArgumentException("Native runtime bone "+bone+" requires a positive uniform scale up to 64");
            }
        }
        void write(double phase,Animation.Pose pose,Animation clip) {
            pending.putDouble(phase);
            for(int bone:active) {
                int p=10*bone;
                var v=pose.state;
                clip.localRotation(source,bone,pose,matrix,quaternion,zero);
                for(int k=3;k<6;k++) {
                    require(Math.abs(v[p+k])<=65536,"Invalid Native runtime translation");
                    pending.putFloat((float)v[p+k]);
                }
                for(double q:quaternion) pending.putFloat((float)q);
                pending.putFloat((float)v[p+6]);
            }
        }
        int finish() {
            require(!pending.hasRemaining(),"Incomplete Native control track");
            int n=pending.capacity();
            tracks.add(Base64.getEncoder().encodeToString(pending.array()));
            pending=null;
            return n;
        }
        Map<String,Object> report(Scene source,Map<String,Object> options,NativeMotion.Plan plan) {
            var entries=new ArrayList<Object>();
            var names=ModelPose.nodes(source);
            for(int i:active) {
                var b=source.bones.get(i);
                entries.add(map("source",i,"key",names.get(i),"id",b.id(),"name",b.name(),
                    "parent",b.parent()<0?-1:index[b.parent()],"pivot",values(b.pivot()),
                    "rotation",values(b.rotation()),"writable",writable.get(i)));
            }
            for(int i=locators.nextSetBit(0);i>=0;i=locators.nextSetBit(i+1)) {
                var spot=source.locators.get(i);
                entries.add(map("source",i,"key",names.get(index.length+i),"id",spot.name(),"name",spot.name(),
                    "parent",index[spot.bone()],"pivot",values(spot.position()),"rotation",values(spot.rotation()),
                    "locator",true,"writable",false));
            }
            var world=sub(options,"world");
            var report=map("version",VERSION,"nodes",entries,"origin",values(xyz(world,"origin")),"unit",get(world,"scale",1)/16,
                "parents",source.bones.stream().map(Scene.Bone::parent).toList(),
                "cubes",source.boxes.stream().map(Scene.Box::bone).toList(),
                "owners",plan.groups().stream().map(g->owner[g.bones().getFirst()]).toList(),"tracks",tracks);
            if(options.containsKey("runtime_springs"))
                report.put("springs",map("version",1,"nodes",sub(options,"runtime_springs")));
            if(RuntimeAnimation.enabled(options)) report.put("independent",independent.stream().boxed().toList());
            return report;
        }
    }

    static NativeControls read(Map<String,Object> data,List<List<Integer>> groups,int clips,int remaining) {
        require(integer(data.get("version"))==VERSION,"Unsupported native_motion.controls version");
        var origin=values(vec(data.get("origin"),3));
        double unit=num(data.get("unit"));
        require(unit>=.01/16 && unit<=4,"Invalid runtime bone scale");
        var parents=rows(data,"parents");
        var entries=rows(data,"nodes");
        require(!parents.isEmpty() && parents.size()<=5000 && !entries.isEmpty() && entries.size()<=MAX_NODES,
            "Invalid runtime skeleton dimensions");
        int[] index=new int[parents.size()],owners=new int[parents.size()];
        Arrays.fill(index,-1);
        var nodes=new ArrayList<Node>();
        int bones=0,previous=-1;
        var keys=new HashSet<String>();
        var locators=new HashSet<Integer>();
        for(Object raw:entries) {
            var entry=obj(raw);
            int i=integer(entry.get("source")),parent=integer(entry.get("parent"));
            boolean writable=flag(entry,"writable",false),locator=flag(entry,"locator",false);
            String key=selector(entry.get("key"));
            require(keys.add(key) && parent>=-1 && parent<bones,"Invalid or duplicate runtime node "+key);
            String id=str(entry,"id",""),name=str(entry,"name","");
            if(locator) {
                require((key.equals("locator:"+name) && !name.isBlank() || key.equals("locator#"+i))
                        && i>=0 && locators.add(i) && parent>=0 && !writable,
                    "Invalid runtime locator "+key);
            } else {
                require((key.equals("bone:"+name) && !name.isBlank() || key.equals("bone:"+id) && !id.isBlank() ||
                        key.equals("bone#"+i)) && bones==nodes.size() && i>previous && i<index.length,
                    "Invalid runtime bone index "+key);
                index[i]=bones++;
                previous=i;
            }
            nodes.add(new Node(i,key,id,name,parent,
                values(vec(entry.get("pivot"),3)),values(vec(entry.get("rotation"),3)),writable,locator));
        }
        boolean dynamic=data.containsKey("independent");
        var independent=new BitSet();
        for(Object value:rows(data,"independent")) {
            int bone=integer(value);
            require(bone>=0 && bone<bones && !independent.get(bone),"Invalid runtime part owner");
            independent.set(bone);
        }
        require(!dynamic || bones==parents.size() && !independent.isEmpty(),"Incomplete runtime skeleton");
        require(bones>0 && (dynamic || nodes.stream().anyMatch(n->n.writable || n.locator)),"No runtime targets");
        for(int i=0;i<parents.size();i++) {
            int parent=integer(parents.get(i));
            require(parent>=-1 && parent<i,"Invalid runtime source hierarchy");
            if(index[i]>=0) {
                int p=nodes.get(index[i]).parent;
                require(parent<0?p==-1:p>=0 && p==index[parent],"Missing runtime ancestor");
            }
            if(dynamic && (nodes.get(i).writable || parent<0)) require(independent.get(i),"Missing runtime owner");
            owners[i]=index[i]>=0 && (nodes.get(index[i]).writable || independent.get(i))?index[i]:parent<0?-1:owners[parent];
        }
        var cubes=rows(data,"cubes");
        var assigned=rows(data,"owners");
        require(cubes.size()==groups.stream().mapToInt(List::size).sum() && assigned.size()==groups.size(),
            "Incomplete Native control mapping");
        var parts=new int[groups.size()];
        int[][] partBones=new int[parts.length][];
        for(int part=0;part<parts.length;part++) {
            var unique=new BitSet();
            parts[part]=integer(assigned.get(part));
            for(int cube:groups.get(part)) {
                int bone=integer(cubes.get(cube));
                require(bone>=0 && bone<owners.length && owners[bone]==parts[part],"Native control boundary mismatch");
                unique.set(bone);
            }
            partBones[part]=unique.stream().toArray();
        }
        var tracks=new ArrayList<Track>();
        int stride=WIDTH*bones,bytes=8+4*stride;
        require(rows(data,"tracks").size()==clips,"Native control clip count mismatch");
        for(Object raw:rows(data,"tracks")) {
            require(raw instanceof String text && text.length()<=4*((remaining+2)/3),"Native control track size limit");
            var buffer=ByteBuffer.wrap(Base64.getDecoder().decode((String)raw));
            remaining-=buffer.remaining();
            int count=buffer.remaining()/bytes;
            require(remaining>=0 && count>=2 && count*bytes==buffer.remaining(),"Invalid Native control track length");
            var times=new double[count];
            var values=new float[count*stride];
            for(int i=0;i<count;i++) {
                if((i&127)==0) Budget.poll();
                double t=times[i]=buffer.getDouble();
                require(i==0?t==0:t>times[i-1] && t<=1,"Invalid Native control key order");
                for(int j=0;j<bones;j++) {
                    double norm=0;
                    for(int k=0;k<WIDTH;k++) {
                        float value=values[i*stride+j*WIDTH+k]=buffer.getFloat();
                        require(Float.isFinite(value) && Math.abs(value)<=65536,
                            "Non-finite or excessive runtime channel");
                        if(k>=3 && k<7) norm+=(double)value*value;
                        if(k==7) require(value>0 && value<=64,"Invalid runtime scale");
                    }
                    require(Math.abs(norm-1)<1e-5,"Invalid runtime quaternion");
                }
            }
            require(times[count-1]==1,"Incomplete Native control track");
            tracks.add(new Track(times,values));
        }
        return new NativeControls(nodes,bones,tracks,owners,parts,origin,unit,partBones,parents.stream().mapToInt(Data::integer).toArray(),sub(data,"springs"));
    }
}

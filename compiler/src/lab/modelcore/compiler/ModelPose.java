package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** Samples source animation before backend grouping, quantization or world placement. */
public final class ModelPose {
    private ModelPose() {}

    /**
     * Node-local to model-space affine transform in author pixels, row-major 3x4.
     * The final column (x, y, z) is the transformed pivot or locator position.
     * The linear part retains inherited scale, reflections and shear.
     */
    public record Sample(String clip,String node,boolean locator,double seconds,boolean visible,
                         double x,double y,double z,List<Double> matrix) {
        public Sample { matrix=List.copyOf(matrix); }
    }

    /**
     * Unambiguous selectors in scene order. A duplicate bone name falls back to its ID.
     * For unnamed or duplicate nodes, bone#N and locator#N use their zero-based scene index.
     */
    public static List<String> nodes(Scene scene) {
        var labels=new ArrayList<String>(scene.bones.size()+scene.locators.size());
        var counts=new HashMap<String,Integer>();
        for(var b:scene.bones) {
            Budget.poll();
            counts.merge(b.name(),1,Integer::sum);
            if(!b.id().equals(b.name())) counts.merge(b.id(),1,Integer::sum);
        }
        for(int i=0;i<scene.bones.size();i++) {
            var b=scene.bones.get(i);
            String key=!b.name().isBlank() && counts.get(b.name())==1?b.name():b.id();
            labels.add(!key.isBlank() && counts.get(key)==1?"bone:"+key:"bone#"+i);
        }
        counts.clear();
        for(var l:scene.locators) counts.merge(l.name(),1,Integer::sum);
        for(int i=0;i<scene.locators.size();i++) {
            Budget.poll();
            String name=scene.locators.get(i).name();
            labels.add(!name.isBlank() && counts.get(name)==1?"locator:"+name:"locator#"+i);
        }
        return List.copyOf(labels);
    }

    record Node(int bone,Scene.Locator locator) {}

    static Node resolve(Scene scene,String node) {
        require(node!=null && !node.isBlank(),"Expected a bone or locator");
        if(node.startsWith("bone#") || node.startsWith("locator#")) {
            boolean locator=node.startsWith("locator#");
            int i=Integer.parseInt(node.substring(node.indexOf('#')+1));
            require(i>=0 && i<(locator?scene.locators.size():scene.bones.size()),"Unknown node "+node);
            if(!locator) return new Node(i,null);
            var spot=scene.locators.get(i);
            return new Node(spot.bone(),spot);
        }
        boolean bone=node.startsWith("bone:"),locator=node.startsWith("locator:");
        String name=bone || locator?node.substring(node.indexOf(':')+1):node;
        require(!name.isBlank(),"Missing node name");
        if(!locator && (scene.aliases.containsKey(name) || name.startsWith("/")))
            return new Node(scene.bone(name),null);
        if(locator && name.startsWith("/")) {
            int slash=name.lastIndexOf('/');
            require(slash>0 && slash+1<name.length(),"Expected a locator path under a bone");
            int parent=scene.path(name.substring(0,slash));
            String leaf=name.substring(slash+1);
            Scene.Locator match=null;
            for(var spot:scene.locators) if(spot.bone()==parent && spot.name().equals(leaf)) {
                require(match==null,"Ambiguous node "+node);
                match=spot;
            }
            require(match!=null,"Unknown node "+node);
            return new Node(parent,match);
        }
        Node found=null;
        if(!locator) for(int i=0;i<scene.bones.size();i++) {
            Budget.poll();
            var b=scene.bones.get(i);
            if(b.id().equals(name) || b.name().equals(name)) {
                require(found==null,"Ambiguous bone "+node);
                found=new Node(i,null);
            }
        }
        if(!bone) for(var spot:scene.locators) {
            Budget.poll();
            if(spot.name().equals(name)) {
                require(found==null,"Ambiguous node "+node);
                found=new Node(spot.bone(),spot);
            }
        }
        require(found!=null,"Unknown node "+node);
        return found;
    }

    private static Animation select(Scene scene,Map<String,Object> options,String clip) {
        var configured=Animation.selectedMetadata(scene,options);
        if(clip==null || clip.isBlank()) return configured.getFirst();
        for(var action:configured) if(action.name.equals(clip)) return action;
        require(clip.equals("static") || scene.clips.containsKey(clip),"Unknown animation "+clip);
        // The source may contain more clips than the pack exports. Do not inherit
        // the primary animation's duration, blend or layers when inspecting another clip.
        return Animation.selectedMetadata(scene,map("animation",clip)).getFirst();
    }

    private static double[] local(Scene scene,Node target) {
        var spot=target.locator;
        var pivot=spot==null?scene.bones.get(target.bone).pivot():spot.position();
        double[] local=Affine.rotation(new double[3],spot==null?new double[3]:spot.rotation());
        for(int i=0;i<3;i++) local[4*i+3]=pivot[i];
        return local;
    }

    /** Immutable animation program for selected nodes. A cursor owns its scratch space. */
    public static final class Prepared {
        private final Scene skeleton=new Scene();
        private final List<Animation> clips;
        private final int[] bones,sourceBones;
        private final BitSet locators=new BitSet();
        private final double[][] locals;
        private final double[] origin;
        private final double unit;

        private Prepared(Scene scene,Map<String,Object> options,List<String> names) {
            require(!names.isEmpty() && names.size()<=128,"Expected 1..128 bone or locator selectors");
            var targets=new HashSet<Node>();
            var used=new BitSet();
            bones=new int[names.size()];
            locals=new double[names.size()][];
            for(int i=0;i<names.size();i++) {
                Budget.poll();
                var node=resolve(scene,names.get(i));
                require(targets.add(node),"Duplicate node "+names.get(i));
                bones[i]=node.bone;
                if(node.locator!=null) locators.set(i);
                locals[i]=local(scene,node);
                for(int b=node.bone;b>=0 && !used.get(b);b=scene.bones.get(b).parent()) used.set(b);
            }
            int[] index=new int[scene.bones.size()];
            Arrays.fill(index,-1);
            for(int i=used.nextSetBit(0);i>=0;i=used.nextSetBit(i+1)) {
                Budget.poll();
                var b=scene.bones.get(i);
                require(b.parent()<i,"Invalid bone hierarchy");
                int next=index[i]=skeleton.bones.size();
                skeleton.bones.add(new Scene.Bone(b.id(),b.name(),b.parent()<0?-1:index[b.parent()],
                    b.pivot().clone(),b.rotation().clone()));
                if(scene.initiallyHidden.get(i)) skeleton.initiallyHidden.set(next);
                if(scene.neverRender.get(i)) skeleton.neverRender.set(next);
            }
            sourceBones=bones.clone();
            for(int i=0;i<bones.length;i++) bones[i]=index[bones[i]];
            clips=Animation.project(Animation.selectedMetadata(scene,options),index);
            var world=sub(options,"world");
            origin=xyz(world,"origin");
            unit=get(world,"scale",1)/16;
            require(unit>=.01/16 && unit<=4 && !flag(world,"stretch",false),"Invalid bone world transform");
        }

        public int activeBones() { return skeleton.bones.size(); }
        public int sourceBone(int node) { return sourceBones[node]; }
        public int size() { return bones.length; }
        public List<String> clips() { return clips.stream().map(a->a.name).toList(); }
        public double seconds(int clip) { return clips.get(clip).length; }
        public double origin(int axis) { return origin[axis]; }
        public double unit() { return unit; }
        public List<Animation.Event> events(int clip) { return clips.get(clip).events(); }
        public Map<String,Molang.Source> inputs(int clip) { return clips.get(clip).molangInputs(); }
        public Cursor cursor() { return new Cursor(); }

        public final class Cursor {
            private final Animation.Pose pose=new Animation.Pose(skeleton);
            private Animation.Pose layer;
            private final BitSet mask=new BitSet(),processed=new BitSet();
            private Animation base;
            private Cursor() {}
            private Animation action(int clip,double phase) {
                Budget.poll();
                require(clip>=0 && clip<clips.size() && phase>=0 && phase<=1,"Invalid clip or phase");
                return clips.get(clip);
            }
            public void begin(int clip,double phase,Molang.Runtime runtime) {
                base=null;
                var current=action(clip,phase);
                current.local(skeleton,phase*current.length,pose,runtime);
                base=current;
            }
            private int bone(int node) {
                Objects.checkIndex(node,bones.length);
                require(!locators.get(node),"Cannot transform a locator directly");
                return bones[node];
            }
            public void transition(int clip,double phase,double weight,Molang.Runtime runtime) {
                require(base!=null && weight>=0 && weight<=1,"Invalid transition");
                var current=action(clip,phase);
                if(weight==0) return;
                if(weight==1) { begin(clip,phase,runtime); return; }
                if(layer==null) layer=new Animation.Pose(skeleton);
                current.local(skeleton,phase*current.length,layer,runtime);
                current.transition(base,layer,pose,weight);
            }
            public void overlay(int clip,double phase,double weight,Set<Integer> nodes,Molang.Runtime runtime) {
                require(base!=null && weight>=0 && weight<=1,"Invalid layer");
                var current=action(clip,phase);
                mask.clear();
                for(int node:nodes) mask.set(bone(node));
                if(weight==0) return;
                if(layer==null) layer=new Animation.Pose(skeleton);
                current.local(skeleton,phase*current.length,layer,runtime);
                current.mix(base,layer,pose,weight,nodes.isEmpty()?null:mask,processed);
            }
            public void adjust(int node,double rx,double ry,double rz,double x,double y,double z,
                               double sx,double sy,double sz,Boolean visible) {
                require(base!=null,"Begin sampling before a bone adjustment");
                int i=10*bone(node);
                var v=pose.state;
                v[i]+=rx; v[i+1]+=ry; v[i+2]+=rz;
                v[i+3]+=x; v[i+4]+=y; v[i+5]+=z;
                v[i+6]*=sx; v[i+7]*=sy; v[i+8]*=sz;
                if(visible!=null) v[i+9]=visible?1:0;
            }
            public void finish(double[] matrices,boolean[] visible) {
                require(base!=null,"No pending sample");
                var current=base;
                base=null;
                current.compose(skeleton,pose);
                write(matrices,visible);
            }

            /** One evaluation of the shared ancestry. Matrices are contiguous 3x4 rows in author pixels. */
            public void sample(int clip,double phase,double[] matrices,boolean[] visible) {
                begin(clip,phase,null);
                finish(matrices,visible);
            }
            private void write(double[] matrices,boolean[] visible) {
                require(matrices.length>=bones.length*12 && visible.length>=bones.length,"Bone output too small");
                for(int i=0;i<bones.length;i++) {
                    int b=bones[i];
                    Affine.compose(pose.matrix,12*b,locals[i],0,matrices,12*i);
                    visible[i]=pose.shown[b] && !skeleton.neverRender.get(b);
                }
                for(int i=0;i<12*bones.length;i++)
                    require(Double.isFinite(matrices[i]),"Non-finite bone transform");
            }
        }
    }

    public static Prepared prepare(Scene scene,Map<String,Object> options,List<String> names) {
        return new Prepared(scene,options,names);
    }

    /**
     * Accepts a selector from {@link #nodes}, or a unique bare name or ID.
     * A blank clip selects the configured primary action. Explicit unexported clips
     * use their source settings. Time is in source seconds, inclusive of the last key.
     * Beyond the endpoint, looping actions wrap and once/hold clamp to the final pose.
     */
    public static Sample sample(Scene scene,Map<String,Object> options,String clip,String node,double seconds) {
        Budget.poll();
        require(Double.isFinite(seconds) && seconds>=0,"Expected finite nonnegative seconds");
        Node target=resolve(scene,node);
        var action=select(scene,options,clip);
        if(seconds>action.length)
            seconds=action.length>0 && action.mode.equals("loop")?seconds%action.length:action.length;
        var pose=new Animation.Pose(scene);
        action.pose(scene,seconds,pose);
        double[] local=local(scene,target);
        double[] matrix=new double[Affine.STRIDE];
        Affine.compose(pose.matrix,target.bone*Affine.STRIDE,local,0,matrix,0);
        for(double value:matrix) require(Double.isFinite(value),"Non-finite transform for "+node);
        return new Sample(action.name,node,target.locator!=null,seconds,pose.shown[target.bone] && !scene.neverRender.get(target.bone),
            matrix[3],matrix[7],matrix[11],values(matrix));
    }
}

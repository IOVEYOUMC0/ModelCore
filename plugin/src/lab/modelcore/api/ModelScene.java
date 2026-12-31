package lab.modelcore.api;

import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Groups existing models without importing their bone hierarchies. Definitions and frames are immutable.
 * Each Instance and View belongs to one scheduler. No implicit world reads, tasks or persistent cache.
 */
public final class ModelScene {
    public enum Kind { GROUP, MODEL, STRUCTURE, ITEM, LABEL }
    public enum Change { GEOMETRY, TRANSFORM, POSE, MATERIAL, VISIBILITY, VIEW }
    public record Asset(String key,String revision,Kind kind,String resource) {
        public Asset {
            validate(key);
            if(revision.isBlank() || resource.isBlank()) throw new IllegalArgumentException("Missing scene asset identity");
            Objects.requireNonNull(kind);
        }
    }

    /** Right-handed local block units. Apply uniform scale, quaternion rotation about the local origin, translation. */
    public record Pose(float x,float y,float z,float qx,float qy,float qz,float qw,float scale) {
        public static final Pose ZERO=new Pose(0,0,0,0,0,0,1,1);
        public Pose {
            float n=(float)Math.sqrt(qx*qx+qy*qy+qz*qz+qw*qw);
            if(!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z) || !(n>0 && n<Float.POSITIVE_INFINITY)
                || !(scale>0 && Float.isFinite(scale))) throw new IllegalArgumentException("Invalid scene pose");
            qx/=n; qy/=n; qz/=n; qw/=n;
        }
        public static Pose at(float x,float y,float z,float yawDegrees,float scale) {
            float a=(float)Math.toRadians(yawDegrees)*.5f;
            return new Pose(x,y,z,0,(float)Math.sin(a),0,(float)Math.cos(a),scale);
        }
        public Quaternionf rotation() { return new Quaternionf(qx,qy,qz,qw); }
        public Vector3f position() { return new Vector3f(x,y,z); }
        public Pose compose(Pose child) {
            if(this==ZERO) return child;
            if(child==ZERO) return this;
            var r=rotation();
            var t=r.transform(child.position().mul(scale)).add(x,y,z);
            r.mul(child.rotation());
            return new Pose(t.x,t.y,t.z,r.x,r.y,r.z,r.w,scale*child.scale);
        }
        /** Bridge to a pre-resolved Native locator. Scale is supplied explicitly because bone matrices map author pixels. */
        public static Pose anchor(BonePoint point,float scale) {
            if(!point.valid()) throw new IllegalStateException("Scene anchor expired");
            var m=point.pose().world();
            var r=new org.joml.Matrix3f(m.get(0).floatValue(),m.get(4).floatValue(),m.get(8).floatValue(),
                m.get(1).floatValue(),m.get(5).floatValue(),m.get(9).floatValue(),
                m.get(2).floatValue(),m.get(6).floatValue(),m.get(10).floatValue())
                .getUnnormalizedRotation(new Quaternionf());
            return new Pose(m.get(3).floatValue(),m.get(7).floatValue(),m.get(11).floatValue(),r.x,r.y,r.z,r.w,scale);
        }
    }

    /** Include all deterministic blend/Molang inputs. Non-shared springs and randomness must bypass Samples. */
    public record Sample(Asset asset,String clip,double phase,Map<String,Double> inputs) {
        public Sample {
            Objects.requireNonNull(asset); Objects.requireNonNull(clip);
            inputs=Map.copyOf(inputs);
            if(!(phase>=0 && phase<=1) || inputs.values().stream().anyMatch(x->!Double.isFinite(x)))
                throw new IllegalArgumentException("Invalid sample");
        }
    }
    /** Caller-owned, one-frame cache of immutable samples. */
    public static final class Samples<T> {
        private final Map<Sample,T> values=new HashMap<>();
        private long tick=-1;
        public T resolve(long tick,Sample key,boolean share,Supplier<T> sampler) {
            if(tick<0 || tick<this.tick) throw new IllegalArgumentException("sample tick");
            if(tick!=this.tick) { values.clear(); this.tick=tick; }
            if(!share) return sampler.get();
            return values.computeIfAbsent(key,k->Objects.requireNonNull(sampler.get()));
        }
        public int size() { return values.size(); }
    }

    /** Orthographic camera for layout. Only yaw, pitch and zoom are encoded by the Ray chest sprite. */
    public record Camera(double yaw,double pitch,double zoom,double panX,double panY) {
        public static final Camera PRODUCT=new Camera(22.5,30,.84,0,0);
        public Camera {
            if(!Double.isFinite(yaw) || !(pitch>=-70 && pitch<=70) || !(zoom>=.25 && zoom<=Math.pow(2,1.75))
                    || !Double.isFinite(panX) || !Double.isFinite(panY)) throw new IllegalArgumentException("scene camera");
        }
        public Camera orbit(double degrees) { return new Camera(yaw+degrees,pitch,zoom,panX,panY); }
        public Camera pan(double x,double y) { return new Camera(yaw,pitch,zoom,x,y); }
        /** Recenter on an authored point without changing the established zoom or orientation. */
        public Camera lookAt(Pose target) {
            var offset=project(target);
            return pan(panX-offset.x,panY-offset.y);
        }
        /** Keep the last valid view when a sampled target disappears. */
        public Camera follow(Pose root,BonePoint point) {
            if(point==null || !point.valid() || !point.visible()) return this;
            return lookAt(root.compose(Pose.anchor(point,1)));
        }
        /** Shortest turn with a smooth start and stop. Retarget from the returned camera to interrupt. */
        public Camera transition(Camera next,double progress) {
            if(!(progress>=0 && progress<=1)) throw new IllegalArgumentException("Camera transition in 0..1");
            if(progress==0) return this;
            if(progress==1) return next;
            double t=progress*progress*(3-2*progress);
            double turn=Math.IEEEremainder(next.yaw%360-yaw%360,360);
            return new Camera(yaw+turn*t,pitch+(next.pitch-pitch)*t,
                zoom+(next.zoom-zoom)*t,panX+(next.panX-panX)*t,panY+(next.panY-panY)*t);
        }
        public Camera fit(double referenceDiameter,double diameter) {
            if(!(referenceDiameter>0 && diameter>0)) throw new IllegalArgumentException("camera extent");
            return new Camera(yaw,pitch,Math.clamp(.84*referenceDiameter/diameter,.25,Math.pow(2,1.75)),panX,panY);
        }
        public MenuPreview.Camera menu() {
            if(panX!=0 || panY!=0) throw new UnsupportedOperationException("Ray chest portrait has a fixed center");
            return new MenuPreview.Camera(yaw,pitch,zoom,false);
        }
        public Vector3f project(Pose world) {
            return world.position().rotateY((float)Math.toRadians(yaw)).rotateX((float)Math.toRadians(pitch))
                .mul((float)zoom).add((float)panX,(float)panY,0);
        }
    }

    public record Node(String id,String parent,Asset asset,Pose local) {
        public Node { validate(id); Objects.requireNonNull(parent); Objects.requireNonNull(asset); Objects.requireNonNull(local); }
    }
    private static void validate(String id) {
        if(!id.matches("[a-z0-9._-]+:[a-z0-9._/-]+")) throw new IllegalArgumentException("Expected namespaced key: "+id);
    }
    private final List<Node> nodes;
    private final Map<String,Integer> indices;
    private final Map<String,Asset> assets;
    private final int[] parents,end;

    /** Stable depth-first order means a moved subtree occupies one contiguous interval. */
    public ModelScene(List<Node> input) {
        var byId=new LinkedHashMap<String,Node>();
        var children=new HashMap<String,List<Node>>();
        var resources=new HashMap<String,Asset>();
        for(var node:input) {
            var asset=resources.computeIfAbsent(node.asset.key,k->node.asset);
            if(!asset.equals(node.asset)) throw new IllegalArgumentException("Conflicting scene asset: "+asset.key);
            var normalized=new Node(node.id,node.parent,asset,node.local);
            if(byId.put(node.id,normalized)!=null) throw new IllegalArgumentException("Duplicate scene node "+node.id);
            children.computeIfAbsent(node.parent,k->new ArrayList<>()).add(normalized);
        }
        for(var node:input) if(!node.parent.isEmpty() && !byId.containsKey(node.parent))
            throw new IllegalArgumentException("Missing parent "+node.parent);
        assets=Map.copyOf(resources);
        parents=new int[input.size()];
        end=new int[input.size()];
        var sorted=new ArrayList<Node>();
        var index=new HashMap<String,Integer>();
        var stack=new ArrayDeque<Node>();
        var roots=children.getOrDefault("",List.of());
        for(int i=roots.size()-1;i>=0;i--) stack.push(roots.get(i));
        while(!stack.isEmpty()) {
            var n=stack.pop();
            int i=sorted.size();
            parents[i]=n.parent.isEmpty()?-1:index.get(n.parent);
            end[i]=i+1;
            index.put(n.id,i);
            sorted.add(n);
            var kids=children.getOrDefault(n.id,List.of());
            for(int k=kids.size()-1;k>=0;k--) stack.push(kids.get(k));
        }
        if(index.size()!=input.size()) {
            byId.keySet().removeAll(index.keySet());
            throw new IllegalArgumentException("Parent cycle: "+byId.keySet());
        }
        for(int i=sorted.size()-1;i>=0;i--) if(parents[i]>=0) end[parents[i]]=Math.max(end[parents[i]],end[i]);
        indices=Map.copyOf(index);
        nodes=List.copyOf(sorted);
    }
    public List<Node> nodes() { return nodes; }
    public Map<String,Asset> assets() { return assets; }
    /** Resolve each resource once for this immutable revision. */
    public <T> Map<String,T> resolve(Function<Asset,T> loader) {
        var out=new LinkedHashMap<String,T>();
        assets.forEach((k,v)->out.put(k,loader.apply(v)));
        return Map.copyOf(out);
    }
    private int index(String id) {
        var i=indices.get(id);
        if(i==null) throw new IllegalArgumentException("Unknown scene node "+id);
        return i;
    }
    public Instance instantiate() { return new Instance(); }

    // The six flags have only 64 combinations. Intern immutable sets on first observation
    // so queued frames may outlive flush without building an EnumSet for every node.
    private static final class Changes {
        static final List<Set<Change>> BY_MASK=build();
        static final int ALL=BY_MASK.size()-1;
        private static List<Set<Change>> build() {
            var flags=Change.values();
            int size=1<<flags.length;
            var result=new ArrayList<Set<Change>>(size);
            for(int mask=0;mask<size;mask++) {
                var changes=EnumSet.noneOf(Change.class);
                for(var flag:flags) if((mask&(1<<flag.ordinal()))!=0) changes.add(flag);
                result.add(Set.copyOf(changes));
            }
            return List.copyOf(result);
        }
    }
    public record Frame(Node node,Pose world,boolean visible,String material,Sample sample,Set<Change> changes) {
        public Frame { changes=Set.copyOf(changes); }
        /** Scene coordinates relative to a common display location. Each separate carrier still needs its own write. */
        public void transform(NativeDisplay display,int ticks) {
            if(changes.contains(Change.TRANSFORM)) display.transform(world.position(),world.rotation(),world.scale,ticks);
        }
    }
    @FunctionalInterface public interface Sink { void submit(Frame frame,Camera camera); }

    public final class Instance implements AutoCloseable {
        private final Pose[] local=nodes.stream().map(Node::local).toArray(Pose[]::new);
        private final Pose[] world=new Pose[local.length];
        private final boolean[] hidden=new boolean[local.length],effective=new boolean[local.length];
        private final String[] materials=new String[local.length];
        private final Sample[] poses=new Sample[local.length];
        private final BitSet dirty=new BitSet();
        private final Set<View> views=new LinkedHashSet<>();
        private boolean closed;
        private Instance() { dirty.set(0,local.length); Arrays.fill(materials,""); }
        private void active() { if(closed) throw new IllegalStateException("Scene closed"); }
        private void mark(int i,int limit,Change change) {
            if(change==Change.TRANSFORM || change==Change.VISIBILITY) dirty.set(i,limit);
            for(var v:views) v.mark(i,limit,change);
        }
        public int observers() { return views.size(); }
        public View observe(Sink sink) {
            active();
            var v=new View(Objects.requireNonNull(sink));
            views.add(v);
            return v;
        }
        public void move(String id,Pose value) {
            active(); int i=index(id);
            if(Objects.requireNonNull(value).equals(local[i])) return;
            local[i]=value;
            mark(i,end[i],Change.TRANSFORM);
        }
        public void visible(String id,boolean on) {
            active(); int i=index(id);
            if(hidden[i]!=on) return;
            hidden[i]=!on;
            mark(i,end[i],Change.VISIBILITY);
        }
        public void material(String id,String key) {
            active(); int i=index(id);
            if(Objects.requireNonNull(key).equals(materials[i])) return;
            materials[i]=key;
            mark(i,i+1,Change.MATERIAL);
        }
        public void pose(String id,Sample value) {
            active(); int i=index(id);
            if(value!=null && !value.asset.equals(nodes.get(i).asset)) throw new IllegalArgumentException("Wrong scene sample");
            if(Objects.equals(value,poses[i])) return;
            poses[i]=value;
            mark(i,i+1,Change.POSE);
        }
        /** Commit once per owner tick. Unobserved instances retain dirties without processing them. */
        public int flush() {
            active();
            if(views.isEmpty()) return 0;
            for(int i=dirty.nextSetBit(0);i>=0;i=dirty.nextSetBit(i+1)) {
                int p=parents[i];
                world[i]=p<0?local[i]:world[p].compose(local[i]);
                effective[i]=!hidden[i] && (p<0 || effective[p]);
            }
            dirty.clear();
            int count=0;
            for(var view:List.copyOf(views)) count+=view.emit();
            return count;
        }
        @Override public void close() {
            if(closed) return;
            closed=true;
            for(var v:List.copyOf(views)) v.close();
        }
        /** Submit callbacks may close their own connection. Schedule state mutations after flush. */
        public final class View implements AutoCloseable {
            private Sink sink;
            private Camera camera=Camera.PRODUCT;
            private final BitSet pending=new BitSet();
            private final int[] flags=new int[local.length];
            private View(Sink sink) {
                this.sink=sink;
                Arrays.fill(flags,Changes.ALL);
                pending.set(0,flags.length);
            }
            private void mark(int i,int stop,Change c) {
                pending.set(i,stop);
                int mask=1<<c.ordinal();
                while(i<stop) flags[i++]|=mask;
            }
            public void camera(Camera next) {
                if(sink==null) throw new IllegalStateException("View closed");
                if(!Objects.requireNonNull(next).equals(camera)) {
                    camera=next;
                    mark(0,flags.length,Change.VIEW);
                }
            }
            private int emit() {
                int count=0;
                for(int i=pending.nextSetBit(0);i>=0 && sink!=null;i=pending.nextSetBit(i+1)) {
                    var changes=Changes.BY_MASK.get(flags[i]);
                    sink.submit(new Frame(nodes.get(i),world[i],effective[i],materials[i],poses[i],changes),camera);
                    pending.clear(i);
                    flags[i]=0;
                    count++;
                }
                return count;
            }
            @Override public void close() { views.remove(this); pending.clear(); sink=null; }
        }
    }
}

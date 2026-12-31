package lab.modelcore;

import java.util.*;
import lab.modelcore.api.BoneSpring;
import lab.modelcore.api.BoneSpring.*;
import lab.modelcore.compiler.NativeControls;
import org.joml.Quaterniond;

/** Per-instance fixed-step rotation offsets. Render passes can only read these values. */
final class NativeSprings {
    private final NativeDisplays.Group group;
    private final Entry[] slots;
    private int count,enabled;
    private long last,requested=Long.MIN_VALUE;
    private boolean dormant;
    NativeSprings(NativeDisplays.Group group) {
        this.group=group;
        slots=new Entry[group.rig.controls().bones()];
        last=group.worldTick();
    }
    private static Axes axes(List<Double> a) { return new Axes(a.get(0),a.get(1),a.get(2)); }
    void defaults(List<NativeControls.Spring> specs) {
        for(var s:specs) {
            var entry=put(s.node(),new Settings(axes(s.influence()),axes(s.minimum()),axes(s.maximum()),
                s.frequency(),s.damping(),s.weight(),s.threshold()));
            entry.target=axes(s.drive());
        }
    }
    Entry put(int node,Settings settings) {
        var next=new Entry(node,Objects.requireNonNull(settings));
        var old=slots[node];
        if(old==null) count++;
        if(old==null || !old.on) enabled++;
        slots[node]=next;
        group.bonePose.invalidate();
        return next;
    }
    Map<String,BoneSpring> handles() {
        var map=new LinkedHashMap<String,BoneSpring>();
        for(var e:slots) if(e!=null) map.put(group.rig.controls().nodes().get(e.node).key(),e);
        return Map.copyOf(map);
    }
    boolean enabled() { return enabled>0; }
    void demand() { requested=group.worldTick(); }
    boolean apply(int index,Quaterniond rotation) {
        var e=slots[index];
        if(e==null || !e.on || e.settings.weight()==0) return false;
        double unit=Math.PI/180*e.settings.weight();
        rotation.rotateZYX(e.angle[2]*unit,e.angle[1]*unit,e.angle[0]*unit).normalize();
        return true;
    }
    void removeAll() {
        Arrays.fill(slots,null);
        count=enabled=0;
        group.removeSprings();
        group.bonePose.invalidate();
        group.refreshOverrides();
    }
    void resetAll() {
        for(var e:slots) if(e!=null) e.zero();
        last=group.worldTick();
        group.bonePose.invalidate();
    }
    void tick(long now,boolean observed,boolean paused) {
        if(now==last) return;
        long dt=now-last;
        last=now;
        if(!enabled()) return;
        if(!observed && requested<now-1) {
            if(!dormant) { resetAll(); dormant=true; }
            return;
        }
        if(dormant || dt<=0 || dt>5) { resetAll(); dormant=false; return; }
        if(paused) return;
        boolean changed=false;
        for(var entry:slots) if(entry!=null && entry.on && !entry.sleeping) {
            entry.step((int)dt);
            changed=true;
        }
        if(changed) group.bonePose.invalidate();
    }
    final class Entry implements BoneSpring {
        final int node;
        final double[] angle=new double[3],velocity=new double[3];
        Axes target=Axes.all(0);
        Settings settings;
        boolean on=true,sleeping;
        long steps;
        Entry(int node,Settings settings) { this.node=node; this.settings=settings; }
        @Override public boolean active() {
            ExternalDisplays.requireMain();
            return slots[node]==this && group.isAlive();
        }
        private void check() {
            if(!active()) throw new IllegalStateException("Bone spring retired");
        }
        public State state() {
            check();
            return new State(settings,target,new Axes(angle[0],angle[1],angle[2]),on,sleeping,steps);
        }
        public void drive(Axes input) {
            check();
            if(!target.equals(Objects.requireNonNull(input))) { target=input; sleeping=false; }
        }
        public void configure(Settings value) {
            check();
            settings=Objects.requireNonNull(value);
            for(int i=0;i<3;i++) angle[i]=clamp(i,angle[i]);
            sleeping=false;
            group.bonePose.invalidate();
            group.refreshOverrides();
        }
        public void enabled(boolean value) {
            check();
            if(on==value) return;
            on=value;
            enabled+=on?1:-1;
            reset();
        }
        void zero() {
            Arrays.fill(angle,0);
            Arrays.fill(velocity,0);
            sleeping=false;
        }
        public void reset() {
            check();
            zero();
            group.bonePose.invalidate();
            group.refreshOverrides();
        }
        public void close() {
            if(!active()) return;
            slots[node]=null;
            if(on) enabled--;
            if(--count==0) group.removeSprings();
            group.bonePose.invalidate();
            group.refreshOverrides();
        }
        private static double axis(Axes a,int i) { return i==0?a.x():i==1?a.y():a.z(); }
        private double clamp(int i,double v) {
            return Math.max(axis(settings.minimum(),i),Math.min(axis(settings.maximum(),i),v));
        }
        // Backward Euler is stable even at the largest accepted damping and frequency.
        // Eight substeps per game tick, at most five ticks of catch-up.
        void step(int ticks) {
            double h=1./160,omega=2*Math.PI*settings.frequency();
            double k=omega*omega,denominator=1+2*h*settings.damping()*omega+h*h*k;
            sleeping=true;
            for(int i=0;i<3;i++) {
                double to=clamp(i,Math.IEEEremainder(axis(target,i),360)*axis(settings.influence(),i));
                double x=angle[i],v=velocity[i];
                for(int j=0;j<ticks*8;j++) {
                    double error=to-x;
                    if(axis(settings.minimum(),i)==-180 && axis(settings.maximum(),i)==180)
                        error=Math.IEEEremainder(error,360);
                    v=(v+h*k*error)/denominator;
                    double next=x+h*v;
                    if(axis(settings.minimum(),i)==-180 && axis(settings.maximum(),i)==180)
                        next=Math.IEEEremainder(next,360);
                    x=clamp(i,next);
                    if(x!=next) v=0;
                }
                double gap=x-to;
                if(axis(settings.minimum(),i)==-180 && axis(settings.maximum(),i)==180)
                    gap=Math.IEEEremainder(gap,360);
                if(Math.abs(gap)<=settings.threshold() && Math.abs(v)<=settings.threshold()) { x=to; v=0; }
                else sleeping=false;
                angle[i]=x;
                velocity[i]=v;
            }
            steps+=ticks;
        }
    }
}

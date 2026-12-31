package lab.modelcore.api;

import java.util.*;
import java.util.function.Consumer;

/**
 * Caller-owned logical clock for one source action. Advance on the owning scheduler.
 * Markers are data only. The engine never executes scripts or plays untrusted sounds.
 */
public final class AnimationTimeline {
    public record Marker(double seconds,String kind,String payload) {
        public Marker {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(payload);
            if(!Double.isFinite(seconds) || seconds<0) throw new IllegalArgumentException("marker time");
        }
    }
    public record State(double seconds,double phase,double speed,boolean paused,boolean finished) {}
    @FunctionalInterface public interface Crossing {
        void accept(long cycle,int sequence,double absolute);
    }

    /** Scan ordered events without modifying a clock. End of one cycle precedes the next zero.
     * Callers accumulate into a bounded batch and only publish after the entire scan succeeds. */
    public static <T> void scan(List<T> sorted,java.util.function.ToDoubleFunction<T> time,
                               double length,boolean loop,double from,double to,boolean initial,Crossing out) {
        if(!(length>0 && length<=3600 && from>=0 && to>=from && to<=1e12) || sorted.size()>4096)
            throw new IllegalArgumentException("Timeline interval");
        if(sorted.isEmpty()) return;
        double tolerance=Math.max(1e-12,4*Math.ulp(to));
        long first=loop?(long)Math.floor((from+tolerance)/length):0;
        long last=loop?(long)Math.floor((to+tolerance)/length):0;
        if(last-first>256 || last==Long.MAX_VALUE) throw new IllegalArgumentException("Timeline cycle limit");
        for(long cycle=first;cycle<=last;cycle++) {
            double base=length*cycle;
            int low=0,high=sorted.size();
            if(!initial && cycle==first) {
                while(low<high) {
                    int mid=(low+high)>>>1;
                    if(base+time.applyAsDouble(sorted.get(mid))<=from+tolerance) low=mid+1;
                    else high=mid;
                }
            }
            for(int i=low;i<sorted.size();i++) {
                double at=base+time.applyAsDouble(sorted.get(i));
                if(at>to+tolerance) break;
                if(at>from+tolerance || initial && Math.abs(at-from)<=tolerance) out.accept(cycle,i,at);
            }
        }
    }
    private final double length;
    private final List<Marker> markers;
    private final boolean loop;
    private double seconds,speed=1;
    private boolean paused,finished,includeStart=true;
    private long revision;

    public AnimationTimeline(double length,boolean loop,List<Marker> markers) {
        if(!(length>0 && length<=3600) || markers.size()>4096) throw new IllegalArgumentException("timeline");
        this.length=length;
        this.loop=loop;
        this.markers=markers.stream().sorted(Comparator.comparingDouble(Marker::seconds)).toList();
        if(!markers.isEmpty() && this.markers.getLast().seconds()>length) throw new IllegalArgumentException("late marker");
    }
    public State state() { return new State(seconds,seconds/length,speed,paused,finished); }
    public void pause() { paused=true; }
    public void resume() { paused=false; }
    public void speed(double value) {
        if(!(value>0 && value<=16)) throw new IllegalArgumentException("speed");
        speed=value;
    }
    /** Seeking never emits missed markers. A seek to zero rearms the initial marker. */
    public void seek(double phase) {
        if(!(phase>=0 && phase<=1)) throw new IllegalArgumentException("phase");
        seconds=phase*length;
        finished=!loop && phase==1;
        includeStart=phase==0;
        revision++;
    }
    /** A large catch-up is rejected before changing state. Split it into smaller advances. */
    public void advance(double delta,Consumer<Marker> listener,Runnable onComplete) {
        Objects.requireNonNull(listener);
        Objects.requireNonNull(onComplete);
        if(!Double.isFinite(delta) || delta<0) throw new IllegalArgumentException("delta");
        if(paused || finished || delta==0) return;
        double start=seconds,end=start+delta*speed;
        if(!Double.isFinite(end) || loop && end/length>Math.min(256,16384/Math.max(1,markers.size())))
            throw new IllegalArgumentException("timeline catch-up limit");
        // Use the same quotient for marker dispatch and phase. Binary remainder can
        // disagree with floor(end/length), for example at three 0.1-second periods.
        double periods=end/length,nearest=Math.rint(periods);
        boolean seam=nearest>=1 && Double.isFinite(periods) && Math.abs(periods-nearest)<=4*Math.ulp(periods);
        int cycles=loop?(int)(seam?nearest:Math.floor(periods)):0;
        boolean first=includeStart;
        includeStart=false;
        seconds=loop?(seam?0:Math.max(0,end-cycles*length)):(seam?length:Math.min(end,length));
        finished=!loop && seconds==length;
        long stamp=++revision;
        for(int i=0;i<=cycles;i++) {
            double lo=i==0?start:0,hi=i==cycles?seconds:length;
            for(var m:markers) {
                if(m.seconds()>hi) break;
                if(m.seconds()>lo || m.seconds()==lo && (first || i>0)) {
                    listener.accept(m);
                    if(stamp!=revision) return;
                }
            }
        }
        if(finished) onComplete.run();
    }
}

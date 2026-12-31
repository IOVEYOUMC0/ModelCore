package lab.modelcore;

import java.util.*;
import java.util.function.Consumer;
import lab.modelcore.api.*;
import lab.modelcore.api.AnimationTimeline.Marker;

/** Immutable lookup table for an existing binding's unwrapped interval.
 * No clock, tasks or event state are maintained here. */
final class SyncMarkers {
    private record Key(double phase,Marker marker,boolean reflected) {}
    private final Key[] keys;
    private final boolean clamp,ping;
    private final int period;
    SyncMarkers(List<Marker> markers,double seconds,Binding.Boundary boundary) {
        if(markers.isEmpty() || markers.size()>4096 || !(seconds>0 && Double.isFinite(seconds)))
            throw new IllegalArgumentException("Expected 1..4096 markers and a positive clip duration");
        clamp=boundary==Binding.Boundary.CLAMP;
        ping=boundary==Binding.Boundary.PING_PONG;
        period=ping?2:1;
        var entries=new ArrayList<Key>();
        var seams=new HashSet<Marker>();
        for(var marker:markers) {
            if(marker.seconds()>seconds) throw new IllegalArgumentException("Marker outside synchronized clip");
            double p=marker.seconds()/seconds;
            if(!clamp && !ping && (p==1 || p==0)) {
                if(!seams.add(new Marker(0,marker.kind(),marker.payload()))) continue;
                p=0;
            }
            entries.add(new Key(p,marker,false));
            if(ping && p>0 && p<1) entries.add(new Key(2-p,marker,true));
        }
        entries.sort(Comparator.comparingDouble(Key::phase));
        keys=entries.toArray(Key[]::new);
    }

    // Adjacent intervals must agree on ownership of a rounded endpoint, even
    // when e.g. 0.1 + 0.2 is used to reach a marker at 0.3.
    private static int compare(double key,double endpoint) {
        double tolerance=Math.min(1e-9,4*Math.max(Math.ulp(key),Math.ulp(endpoint)));
        return Math.abs(key-endpoint)<=tolerance?0:Double.compare(key,endpoint);
    }
    /** Forward (from,to], reverse [to,from). Returns false only on truncation. */
    boolean scan(double from,double to,long sequence,int budget,Consumer<SyncBinding.Crossing> emit) {
        if(from==to) return true;
        boolean reverse=to<from;
        int step=reverse?-1:1;
        double base=clamp?0:period*Math.floor(from/period);
        if(reverse && !clamp && compare(base+period,from)==0) base+=period;
        // Every full period contains at least one key. Neither time nor memory
        // can grow with the number of skipped cycles once the budget is spent.
        for(;;) {
            int lo=0,hi=keys.length;
            while(lo<hi) {
                int mid=(lo+hi)>>>1;
                double v=base+keys[mid].phase;
                if(reverse?compare(v,from)<0:compare(v,from)<=0) lo=mid+1;
                else hi=mid;
            }
            for(int i=reverse?lo-1:lo;i>=0 && i<keys.length;i+=step) {
                var key=keys[i];
                double at=base+key.phase;
                if(reverse?compare(at,to)<0:compare(at,to)>0) return true;
                if(budget--<=0) return false;
                boolean backward=reverse!=key.reflected;
                if(ping && (key.phase==0 || key.phase==1)) backward=key.phase==0;
                emit.accept(new SyncBinding.Crossing(sequence,at,backward,key.marker));
            }
            if(clamp || (reverse?compare(base,to)<=0:compare(base+period,to)>0)) return true;
            double next=base+step*period;
            if(next==base) return false;
            base=next;
        }
    }
}

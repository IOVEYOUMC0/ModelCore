package lab.modelcore;

import java.util.*;
import lab.modelcore.PacketDisplays.Group;
import lab.modelcore.api.ViewerBudget;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/** A single connection's ranking, residence and accounting. Used only on the Paper tick thread. */
final class ViewerPlan {
    enum Tier { FULL, SLOW, LOW, HOLD, HIDDEN }
    private static final class Choice {
        Tier tier=Tier.FULL,wanted;
        long since,seen,waiting;
        final Group group;
        boolean admitted,protectedView,prior;
        int rank;
        double adjustedDistance,coverage;
        Choice(Group group) { this.group=group; }
        // One choice per connection and group. Snapshot ranking keys once per tick,
        // before admissions change waiting times or the previous visibility bonus.
        void score(ViewerBudget limits,double distance) {
            var id=group.firstId();
            protectedView=limits.interacting().contains(id);
            rank=limits.priority().getOrDefault(id,0);
            adjustedDistance=distance-(admitted?1.5:0)-Math.min(4,waiting/40.);
            coverage=group.partCount()/(1+distance*distance);
        }
        static int compare(Choice a,Choice b) {
            int result=Boolean.compare(b.protectedView,a.protectedView);
            if(result==0) result=Integer.compare(b.rank,a.rank);
            if(result==0) result=Double.compare(a.adjustedDistance,b.adjustedDistance);
            if(result==0) result=Double.compare(b.coverage,a.coverage);
            if(result==0) result=Long.compare(a.group.serial,b.group.serial);
            return result;
        }
    }
    private final ViewerBudget limits;
    private final Map<Group,Choice> choices=new IdentityHashMap<>();
    private int eligible,rendered,full,reduced,held,hidden,switches,protectedParts;
    private long messages,bytes;
    private final ArrayList<Choice> candidates=new ArrayList<>();
    ViewerPlan(ViewerBudget limits) { this.limits=limits; }

    Tier tier(Group group) {
        if(limits.mode()!=ViewerBudget.Mode.APPLY) return Tier.FULL;
        var state=choices.get(group);
        return state==null?Tier.FULL:state.tier;
    }
    void forget(Group group) { choices.remove(group); }
    void release(Player viewer) {
        if(limits.mode()==ViewerBudget.Mode.APPLY)
            for(var group:choices.keySet()) group.releaseBudget(viewer);
    }
    void sent(int count,long estimate) {
        messages+=count;
        bytes+=estimate;
    }
    ViewerBudget.Report report() {
        return new ViewerBudget.Report(limits.mode(),eligible,rendered,full,reduced,held,hidden,switches,messages,bytes,
            protectedParts,Math.max(0,rendered-limits.visibleParts()),Math.max(0,switches-limits.maxChanges()));
    }
    void plan(Player viewer,Location location,List<Group> frame,long tick) {
        eligible=rendered=full=reduced=held=hidden=switches=protectedParts=0;
        if(location==null) {
            choices.clear();
            return;
        }
        try { rank(viewer,location,frame,tick); }
        finally { candidates.clear(); }
    }

    private void rank(Player viewer,Location location,List<Group> frame,long tick) {
        boolean apply=limits.mode()==ViewerBudget.Mode.APPLY;
        for(var group:frame) {
            if(group.closed) continue;
            boolean delivered=group.delivered(viewer);
            if(!delivered && !group.entering(viewer)) continue;
            var state=choices.computeIfAbsent(group,Choice::new);
            state.seen=tick;
            state.prior=apply?delivered:state.admitted;
            state.score(limits,location.distance(group.at));
            if(state.protectedView) protectedParts+=group.partCount();
            candidates.add(state);
            eligible+=group.partCount();
        }
        if(choices.size()!=candidates.size()) choices.values().removeIf(c->c.seen!=tick);
        candidates.sort(Choice::compare);
        int allocated=0,reserved=0;
        for(var state:candidates) {
            Group g=state.group;
            int size=g.partCount();
            int next=allocated+size;
            int headroom=limits.visibleParts()-limits.fullParts();
            Tier want=state.protectedView || next<=limits.fullParts()?Tier.FULL:
                next>limits.visibleParts()?Tier.HIDDEN:
                next<=limits.fullParts()+headroom/3?Tier.SLOW:
                next<=limits.fullParts()+2*headroom/3?Tier.LOW:Tier.HOLD;
            if(want!=Tier.HIDDEN) allocated=next;
            state.wanted=want;
            if(state.prior) reserved+=size;
        }
        // Free slots before admitting a challenger. A resident still in its dwell
        // interval keeps its reservation even if it has moved down the ranking.
        for(int i=candidates.size()-1;i>=0;i--) {
            var state=candidates.get(i);
            if(state.wanted!=Tier.HIDDEN || !state.prior) continue;
            if(switches>=limits.maxChanges() || state.admitted && tick-state.since<limits.residenceTicks())
                state.wanted=state.tier;
            else {
                reserved-=state.group.partCount();
                switches++;
                state.since=tick;
                state.tier=Tier.HIDDEN;
                state.admitted=state.prior=false;
                if(apply) state.group.drop(viewer,true);
            }
        }
        for(var state:candidates) {
            Group g=state.group;
            int size=g.partCount();
            boolean prior=state.prior;
            Tier want=state.wanted;
            // On the first APPLY frame a delivered model already costs a switch,
            // even though this policy has not yet started its residence interval.
            if(!state.protectedView && prior && want!=state.tier &&
                (switches>=limits.maxChanges() || state.admitted && tick-state.since<limits.residenceTicks()))
                want=state.tier;
            if(!prior && !state.protectedView && (switches>=limits.maxChanges() || reserved+size>limits.visibleParts())) want=Tier.HIDDEN;
            if(!prior && want!=Tier.HIDDEN) reserved+=size;
            if(want!=state.tier || !prior && want!=Tier.HIDDEN) {
                if(prior || want!=Tier.HIDDEN) switches++;
                state.since=tick;
                if(apply && prior && want.ordinal()<state.tier.ordinal()) {
                    g.resume(viewer);
                }
            }
            state.tier=want;
            state.admitted=want!=Tier.HIDDEN;
            state.waiting=state.admitted?0:state.waiting+1;
            switch(want) {
                case FULL -> full++;
                case SLOW,LOW -> reduced++;
                case HOLD -> held++;
                case HIDDEN -> {
                    hidden++;
                    if(apply) {
                        if(g.entering(viewer)) g.drop(viewer,false);
                        g.recheckDistance=true;
                    }
                }
            }
            if(!apply || state.admitted) rendered+=size;
        }
    }
}

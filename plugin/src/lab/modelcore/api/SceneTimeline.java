package lab.modelcore.api;

import java.util.*;
import java.util.function.Consumer;

/**
 * Immutable, seekable composition of numeric state tracks. A score tick is 1/20 second at speed one.
 * An authoring cursor sequences operations. Parallel branches fork that cursor and join at the latest end.
 * Tracks are pure. The API intentionally has no callback which could repeat gameplay on a seek.
 */
public final class SceneTimeline {
    private record Cue(String key,double start,double end,double a,double b,int priority,int order) {
        double at(double t) { return t>=end?b:a+(b-a)*((t-start)/(end-start)); }
        boolean wins(Cue old) {
            return old==null || priority>old.priority || priority==old.priority && (start>old.start || start==old.start && order>old.order);
        }
    }
    public record State(double tick,double phase,boolean paused,boolean waiting,Map<String,Double> values) {
        public State { values=Map.copyOf(values); }
        public double get(String key,double fallback) { return values.getOrDefault(key,fallback); }
    }
    private final double length;
    private final NavigableSet<Double> waits;
    private final Map<String,Double> marks;
    private final NavigableMap<Double,List<Cue>> checkpoints;

    private SceneTimeline(Builder b) {
        length=b.cursor;
        if(!(length>0 && length<=72000) || b.cues.size()>4096) throw new IllegalArgumentException("Invalid duration or cue count");
        waits=Collections.unmodifiableNavigableSet(new TreeSet<>(b.waits));
        marks=Map.copyOf(b.marks);
        var cuts=new TreeMap<Double,List<Cue>>();
        cuts.put(0d,List.of());
        var sorted=new ArrayList<>(b.cues);
        sorted.sort(Comparator.comparingDouble(Cue::start));
        var current=new LinkedHashMap<String,Cue>();
        for(int i=0;i<sorted.size();i++) {
            var cue=sorted.get(i);
            var old=current.get(cue.key);
            if(cue.wins(old)) current.put(cue.key,cue);
            if(i+1==sorted.size() || sorted.get(i+1).start!=cue.start) cuts.put(cue.start,List.copyOf(current.values()));
        }
        checkpoints=cuts;
    }
    public static final class Builder {
        private final List<Cue> cues;
        private final NavigableSet<Double> waits;
        private final Map<String,Double> marks;
        private double cursor;
        public Builder() { cues=new ArrayList<>(); waits=new TreeSet<>(); marks=new LinkedHashMap<>(); }
        private Builder(Builder from) { cues=from.cues; waits=from.waits; marks=from.marks; cursor=from.cursor; }
        private static void check(String key) {
            if(!key.matches("[a-z0-9._-]+:[a-z0-9._/-]+")) throw new IllegalArgumentException("Expected namespaced key "+key);
        }
        public Builder delay(double ticks) {
            if(!(ticks>=0 && ticks<=72000)) throw new IllegalArgumentException("duration");
            cursor+=ticks;
            return this;
        }
        public Builder step(String name) {
            check(name);
            if(marks.putIfAbsent(name,cursor)!=null) throw new IllegalArgumentException("Duplicate step "+name);
            return this;
        }
        public Builder await() {
            if(cursor==0) throw new IllegalArgumentException("Use pause() to begin paused");
            waits.add(cursor);
            return this;
        }
        public Builder set(String property,double value) { return tween(property,value,value,0,0); }
        /** A winning cue replaces an earlier lower-priority track and holds until superseded. */
        public Builder tween(String property,double start,double end,double ticks,int priority) {
            check(property);
            if(!Double.isFinite(start) || !Double.isFinite(end) || !Double.isFinite(end-start)) throw new IllegalArgumentException("cue");
            double at=cursor;
            delay(ticks);
            cues.add(new Cue(property,at,cursor,start,end,priority,cues.size()));
            return this;
        }
        @SafeVarargs public final Builder parallel(Consumer<Builder>... branches) {
            double end=cursor;
            for(var branch:branches) {
                var child=new Builder(this);
                branch.accept(child);
                end=Math.max(end,child.cursor);
            }
            cursor=end;
            return this;
        }
        public SceneTimeline build() { return new SceneTimeline(this); }
    }

    public Map<String,Double> steps() { return marks; }
    /** Build file tracks with the same priorities, checkpoints and wait semantics as Java tracks. */
    public static SceneTimeline compile(lab.modelcore.composer.SceneDocument document) {
        var b=new Builder();
        b.cursor=document.duration();
        document.marks().forEach((name,tick)->b.marks.put(name,tick.doubleValue()));
        for(int tick:document.waits()) b.waits.add((double)tick);
        for(var cue:document.tracks()) {
            Builder.check(cue.key());
            b.cues.add(new Cue(cue.key(),cue.tick(),cue.tick()+cue.duration(),cue.from(),cue.to(),
                cue.priority(),b.cues.size()));
        }
        return b.build();
    }
    public double duration() { return length; }
    private State sample(double tick,boolean paused,boolean waiting) {
        if(!(tick>=0 && tick<=length)) throw new IllegalArgumentException("scene tick");
        var out=new LinkedHashMap<String,Double>();
        for(var cue:checkpoints.floorEntry(tick).getValue()) out.put(cue.key,cue.at(tick));
        return new State(tick,tick/length,paused,waiting,out);
    }
    public State sample(double tick) { return sample(tick,false,false); }
    public Session play(long now,boolean loop) { return new Session(now,loop); }

    /** One session per independent audience. Mutations use nondecreasing server ticks. */
    public final class Session implements AutoCloseable {
        private final AnimationDriver clock=Drivers.timeCyclesPerSecond(20);
        private final boolean loop;
        private boolean waiting,paused,sleep;
        private double tick;
        private Session(long now,boolean loop) { this.loop=loop; clock.advance(now); clock.seekCycles(0); }
        public State state() { return sample(tick,paused||waiting||sleep,waiting); }
        private void sync() {
            if(paused || waiting || sleep) clock.pause(); else clock.resume();
        }
        private void position(double target) {
            tick=target;
            clock.seekCycles(target);
        }
        public State advance(long now) {
            double next=clock.advance(now).position();
            if(next==tick) return state();
            boolean forward=next>tick;
            Double barrier=forward?waits.higher(tick):waits.lower(tick);
            double crossing=forward?Double.POSITIVE_INFINITY:Double.NEGATIVE_INFINITY;
            if(barrier!=null) crossing=barrier;
            else if(loop && !waits.isEmpty()) {
                barrier=forward?waits.first():waits.last();
                crossing=forward?length+barrier:barrier-length;
            }
            if(barrier!=null && (forward?next>=crossing:next<=crossing)) {
                position(barrier);
                waiting=true;
                sync();
            } else if(next>=length || next<0) {
                position(loop?next-Math.floor(next/length)*length:Math.clamp(next,0,length));
            } else tick=next;
            return state();
        }
        public State seek(long now,double target) {
            if(!(target>=0 && target<=length)) throw new IllegalArgumentException("scene tick");
            clock.advance(now);
            position(target);
            waiting=false;
            sync();
            return state();
        }
        public State seek(long now,String name) {
            var tick=marks.get(name);
            if(tick==null) throw new IllegalArgumentException("Unknown step "+name);
            return seek(now,tick);
        }
        public void rate(long now,double speed) {
            if(!Double.isFinite(speed) || Math.abs(speed)>16) throw new IllegalArgumentException("scene speed");
            advance(now);
            clock.setRate(speed*20);
        }
        public void pause(long now) { advance(now); paused=true; sync(); }
        public void resume(long now) { advance(now); paused=false; waiting=false; sync(); }
        /** Keep logical time running without observers or freeze until a viewer returns. */
        public void audience(long now,boolean present,boolean advanceWhileEmpty) {
            advance(now);
            sleep=!present && !advanceWhileEmpty;
            sync();
        }
        @Override public void close() { clock.close(); }
    }
}

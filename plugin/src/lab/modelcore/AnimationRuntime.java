package lab.modelcore;

import java.util.*;
import java.util.function.*;
import lab.modelcore.api.*;
import lab.modelcore.compiler.*;
import lab.modelcore.compiler.RuntimeControllerSpec.*;

/** Owner-local logical state. Rendering only reads the last committed pose. */
final class AnimationRuntime implements AnimationController {
    interface Output {
        void check();
        UUID world();
        default boolean needsPose() { return true; }
        default boolean channels() { return true; }
        BonePose locator(String key,double fraction,double phase,double[] local);
    }
    record Clip(RuntimeAnimation source,int index,byte[] channels,List<RuntimeAnimation.Event> events) {
        static Clip of(RuntimeAnimation source,int index,int bones) {
            var ordered=new ArrayList<>(source.events(index));
            ordered.addAll(source.controller().markers(source.name(index)));
            ordered.sort(Comparator.comparingDouble(RuntimeAnimation.Event::seconds));
            if(ordered.size()>4096) throw new IllegalArgumentException("Runtime event count");
            var channels=new byte[bones];
            for(int i=0;i<bones;i++) channels[i]=(byte)source.channels(index,i);
            return new Clip(source,index,channels,List.copyOf(ordered));
        }
        double length() { return source.seconds(index); }
    }
    private record Hit(double fraction,Voice voice,long cycle,int index) {}
    private static final int MAX_TRACKS=16,MAX_EVENTS=128,MAX_COST=131072;
    private static final double EPS=1e-10;
    private final Output output;
    private final Function<String,Clip> lookup;
    private final RuntimeControllerSpec spec;
    private final NativeControls controls;
    private final UUID id=UUID.randomUUID();
    private final Map<String,RuntimeAnimation.Variable> definitions;
    private final Map<String,Double> values=new LinkedHashMap<>();
    private final Set<String> triggers=new LinkedHashSet<>();
    private final List<Voice> voices=new ArrayList<>();
    // Allocated only if a replacement moves below another priority. At most
    // one outgoing snapshot per live track can cross a priority boundary.
    private ArrayList<Voice> exits;
    private final Map<String,Machine> machines=new LinkedHashMap<>();
    private final List<Listener> listeners=new ArrayList<>();
    private final List<Hit> hits=new ArrayList<>();
    private final List<Event> prepared=new ArrayList<>();
    private final Deque<Runnable> queue=new ArrayDeque<>();
    private final double[] local,scratch,scale;
    private Clip deferred;
    private double deferredPosition;
    private final AnimationMixer mixer;
    private final RuntimeAnimation.Workspace workspace;
    private final Inputs resolver=new Inputs();
    /** Keyframe programs belong to the immutable library. Cached results belong only to this actor. */
    private final class Inputs implements Molang.Evaluator {
        final IdentityHashMap<Molang.Program,Double> cache=new IdentityHashMap<>();
        @Override public OptionalDouble resolve(String name,List<Object> args,double seconds,double age) {
            return AnimationRuntime.this.resolve(name,args,seconds,age);
        }
        @Override public double evaluate(Molang.Program program,double seconds,double age) {
            if(program.cacheable()) {
                var cached=cache.get(program);
                if(cached!=null) return cached;
            }
            expressions++;
            double value=program.evaluate(seconds,age,this);
            if(program.cacheable() && cache.size()<512) cache.put(program,value);
            return value;
        }
        void hostChanged(AnimationHost input) {
            if(cache.isEmpty()) return;
            cache.keySet().removeIf(program->{
                for(var name:program.inputs().keySet())
                    if(name.startsWith("query.") && host.query(name)!=input.query(name)) return true;
                return false;
            });
        }
        void set(String key,double value) {
            if(!Objects.equals(values.put(key,value),value) && !cache.isEmpty()) {
                String input="variable."+key;
                cache.keySet().removeIf(p->p.inputs().containsKey(input));
            }
        }
    }
    private AnimationHost host=AnimationHost.DEFAULT;
    private long revision;
    boolean paused() { return paused; }
    long revision() { return revision; }
    private long serial,generation=1,lastTick,events,evaluations,expressions,dirty,faults;
    private String diagnostic="";
    private double life,time,delta,lifeStep,rate=1;
    private int cost,crossings;
    private double stepStart,stepSpan,inputDelta;
    private boolean paused,dispatching,closed,dirtyInput=true;
    private final Track base;
    private final double initialPhase;
    private final boolean initiallyPaused;

    AnimationRuntime(RuntimeAnimation source,NativeControls controls,Function<String,Clip> lookup,
                     Track base,double phase,boolean paused,long tick,Output output) {
        this.output=output;
        this.lookup=lookup;
        this.controls=controls;
        workspace=source.workspace();
        this.spec=source.controller();
        definitions=source.variables();
        this.base=base;
        this.initialPhase=phase;
        this.initiallyPaused=paused;
        lastTick=tick;
        local=new double[controls.bones()*8];
        source.bind(local);
        mixer=new AnimationMixer(local.clone());
        scratch=new double[local.length];
        scale=new double[controls.bones()];
        for(var layer:spec.layers()) machines.put(layer.id(),new Machine(layer));
        defaults();
        initialize();
        commit();
    }
    private void initialize() {
        paused=initiallyPaused;
        if(machines.isEmpty()) {
            var v=create(base,null);
            v.elapsed=initialPhase*v.clip.length();
            v.first=initialPhase==0;
            insert(v,End.REPLACED);
        }
        for(var m:machines.values()) m.reset();
    }
    private void defaults() { definitions.forEach((k,v)->resolver.set(k,v.value())); }
    private void check() {
        if(closed) throw new IllegalStateException("Animation controller retired");
        output.check();
    }
    private void mutate(Runnable action) {
        check();
        if(dispatching) {
            if(queue.size()>=64) throw new IllegalStateException("Runtime callback queue exhausted");
            queue.addLast(action);
        } else {
            action.run();
            dirtyInput=true;
        }
    }
    boolean hasTrigger(String name) { return spec.triggers().contains(name); }
    @Override public void trigger(String name) {
        if(!hasTrigger(name)) throw new IllegalArgumentException("Unknown runtime trigger "+name);
        mutate(()->{
            if(triggers.size()>=32 && !triggers.contains(name)) throw new IllegalStateException("Runtime trigger budget exhausted");
            triggers.add(name);
        });
    }
    @Override public void variables(Map<String,Double> updates) {
        if(updates.size()>definitions.size()) throw new IllegalArgumentException("Too many runtime variables");
        var copy=Map.copyOf(updates);
        copy.forEach((name,x)->{
            var def=definitions.get(name);
            if(def==null || !(x>=def.min() && x<=def.max()) ||
                def.type().equals("boolean") && x!=0 && x!=1)
                throw new IllegalArgumentException("Unknown or invalid runtime variable "+name);
        });
        mutate(()->copy.forEach(resolver::set));
    }
    @Override public Map<String,Double> persistentVariables() {
        check();
        var selected=new HashMap<String,Double>();
        definitions.forEach((k,v)->{ if(v.persistent()) selected.put(k,values.get(k)); });
        return Map.copyOf(selected);
    }
    @Override public void resetVariables() { mutate(this::defaults); }
    private OptionalDouble resolve(String name,List<Object> args,double seconds,double age) {
        if(name.startsWith("variable.")) return OptionalDouble.of(values.get(name.substring(9)));
        return OptionalDouble.of(switch(name) {
            case "query.anim_time" -> seconds;
            case "query.life_time" -> age;
            case "query.time_stamp" -> Math.floor(age*20+EPS);
            case "query.delta_time" -> inputDelta;
            default -> host.query(name);
        });
    }
    private double expression(Molang.Program program,double seconds,double age) {
        charge(program.cost());
        double x=program.at(seconds,age,resolver);
        if(!Double.isFinite(x)) throw new IllegalArgumentException("Non-finite animation expression");
        return x;
    }
    private void charge(int amount) {
        if(amount<0 || amount>MAX_COST-cost) throw new IllegalStateException("Runtime expression budget exhausted");
        cost+=amount;
    }
    private void fault(String where,Throwable error) {
        faults++;
        String message=where+": "+error.getMessage();
        diagnostic=message.substring(0,Math.min(512,message.length()));
    }
    private static double fade(double seconds) {
        if(!(seconds>=0 && seconds<=60)) throw new IllegalArgumentException("fade");
        return seconds;
    }
    private static double rate(double factor) {
        if(!(factor>=.001 && factor<=16)) throw new IllegalArgumentException("speed");
        return factor;
    }
    // Only the named base track is eligible. Automatic state layers keep their
    // own transitions and never silently lose control to a group.
    private Voice driven;
    private ArrayDeque<Hit> synchronizedHits;
    private boolean pendingBase;
    private void independent() {
        if(driven!=null) throw new IllegalStateException("Unbind the synchronized base track first");
    }
    void validateBase(String clip) {
        var voice=current("base");
        if(!machines.isEmpty() || voice==null || !voice.track.clip().equals(clip) || voice.done || dispatching)
            throw new IllegalStateException("Synchronization requires the matching active base track without state layers");
    }
    record BaseState(double mapped,double elapsed,boolean frozen,boolean first,boolean bound) {}
    BaseState saveBase() {
        var v=current("base");
        return new BaseState(v.mapped,v.elapsed,v.frozen,v.first,driven!=null);
    }
    void restoreBase(BaseState state) {
        var v=current("base");
        driven=state.bound?v:null;
        v.mapped=state.mapped;
        v.elapsed=state.elapsed;
        v.frozen=state.frozen;
        v.first=state.first;
        pendingBase=dirtyInput=true;
    }
    void bindBase() {
        driven=Objects.requireNonNull(current("base"));
        driven.first=false;
        synchronizedHits=null;
    }
    void positionBase(double phase) {
        if(driven.mapped==phase) return;
        driven.mapped=phase;
        driven.elapsed=phase*driven.clip.length();
        dirtyInput=pendingBase=true;
    }
    void releaseBase() {
        if(driven==null) return;
        driven.frozen=true;
        driven=null;
        synchronizedHits=null;
    }
    void syncEvents(BiConsumer<List<AnimationTimeline.Marker>,ObjDoubleConsumer<SyncBinding.Crossing>> register) {
        var voice=driven;
        if(!voice.track.events() || voice.clip.events.isEmpty()) return;
        var markers=new ArrayList<AnimationTimeline.Marker>();
        var indices=new IdentityHashMap<AnimationTimeline.Marker,Integer>();
        for(int i=0;i<voice.clip.events.size();i++) {
            var event=voice.clip.events.get(i);
            var marker=new AnimationTimeline.Marker(event.seconds(),event.kind(),
                event.id()+"\0"+event.locator()+"\0"+event.payload());
            markers.add(marker);
            indices.put(marker,i);
        }
        synchronizedHits=new ArrayDeque<>();
        register.accept(markers,(crossing,fraction)->{
            if(closed || voice!=driven || voice.weight==0) return;
            var index=indices.get(crossing.marker());
            long cycle=(long)Math.floor(crossing.localCycles());
            if(cycle>Long.MIN_VALUE && crossing.marker().seconds()==voice.clip.length()) cycle--;
            // Gather before the controller step. Evaluate in the same event batch
            // as upper tracks, with updated host, locator, budget and callback rules.
            if(synchronizedHits.size()>=MAX_EVENTS) throw new IllegalStateException("Runtime event budget exhausted");
            if(!synchronizedHits.isEmpty()) fraction=Math.max(fraction,synchronizedHits.getLast().fraction);
            synchronizedHits.addLast(new Hit(fraction,voice,cycle,index));
        });
    }
    @Override public void pause() { mutate(()->{ independent(); paused=true; }); }
    @Override public void resume() {
        mutate(()->{
            independent();
            paused=false;
            var voice=current("base");
            if(voice!=null && Double.isFinite(voice.mapped)) { voice.frozen=false; voice.mapped=Double.NaN; }
        });
    }
    @Override public void speed(double factor) { mutate(()->{ independent(); rate=rate(factor); }); }
    @Override public void reset() {
        mutate(()->{
            independent();
            clear(0,End.STOPPED);
            if(closed) return;
            generation++;
            time=0;
            rate=1;
            triggers.clear();
            initialize();
        });
    }
    private final class Voice implements Handle {
        final Track track;
        final Clip clip;
        final Mask mask;
        final Molang.Program program;
        final long stamp=++serial;
        double elapsed,speed,weight,gain,age,fadeAge,fadeLength,begin,step,mapped=Double.NaN;
        boolean first=true,frozen,done,ending,notified;
        boolean channelTrack,channelExit;
        byte[] channels;
        double[] exit;
        int exitPriority;
        AnimationMixer.Weighted contribution;
        byte[] affected;
        void select(List<Channels> rules) {
            channelTrack=!rules.isEmpty();
            if(rules.size()>128) throw new IllegalArgumentException("Too many channel masks");
            if(rules.isEmpty() && mask==null) { channels=clip.channels; return; }
            channels=new byte[controls.bones()];
            if(rules.isEmpty()) Arrays.fill(channels,(byte)7);
            for(var rule:rules) {
                int root=rule.node().isEmpty()?-1:controls.resolve(rule.node());
                if(root>=channels.length) throw new IllegalArgumentException("Mask target is a locator "+rule.node());
                int bits=0;
                for(var channel:rule.include()) bits|=switch(channel) {
                    case POSITION -> 1;
                    case ROTATION -> 2;
                    case SCALE -> 4;
                };
                for(int i=0;i<channels.length;i++) if(root<0 || controls.matches(i,root,rule.subtree()))
                    channels[i]|=bits;
            }
            for(int i=0;i<channels.length;i++) channels[i]&=mask!=null && !mask.includes(i)?0:clip.channels[i];
        }
        Voice(Track track,Clip clip,Molang.Program program) {
            this.track=track;
            exitPriority=track.priority();
            this.clip=clip;
            this.program=program;
            mask=spec.masks().get(track.mask());
            select(List.of());
            speed=track.speed();
            weight=track.weight();
            gain=weight;
        }
        @Override public long generation() { return stamp; }
        @Override public boolean active() {
            if(closed) return false;
            check();
            return !ending && voices.contains(this);
        }
        private void update(Runnable task) {
            mutate(()->{
                if(ending || !voices.contains(this)) throw new IllegalStateException("Expired animation track "+stamp);
                if(this==driven) independent();
                task.run();
            });
        }
        @Override public void pause() { update(()->frozen=true); }
        @Override public void resume() { update(()->{ frozen=false; mapped=Double.NaN; }); }
        @Override public void speed(double value) { update(()->speed=rate(value)); }
        @Override public void weight(double value) {
            if(!(value>=0 && value<=1)) throw new IllegalArgumentException("weight");
            update(()->weight=value);
        }
        @Override public void seek(double seconds) {
            if(!(seconds>=0 && seconds<=1e9)) throw new IllegalArgumentException("seek");
            update(()->{
                mapped=Double.NaN;
                elapsed=loop()?seconds:Math.min(clip.length(),seconds);
                done=!loop() && elapsed>=clip.length();
                first=false;
            });
        }
        @Override public void stop(double fade) {
            if(!closed) mutate(()->{ if(!ending && voices.contains(this)) end(this,fade(fade),End.STOPPED); });
        }
        boolean loop() { return track.loop()==Loop.LOOP; }
        long cycle(double t) { return loop()?(long)Math.floor((t+EPS)/clip.length()):0; }
        double position(double t) {
            return Double.isFinite(mapped)?mapped*clip.length():Math.min(clip.length(),Math.max(0,t-cycle(t)*clip.length()));
        }
        double envelope(double dt) {
            if(ending) return fadeLength==0?0:Math.max(0,1-(fadeAge+dt)/fadeLength);
            return track.fade()==0?1:Math.min(1,(age+dt)/track.fade());
        }
        @Override public Playback playback() {
            check();
            return new Playback(track.key(),stamp,track.clip(),elapsed,cycle(elapsed),position(elapsed)/clip.length(),
                gain,speed,frozen,done,ending);
        }
        void scan(double dt) {
            begin=elapsed;
            step=this==driven || frozen || done?0:dt*speed;
            if(step==0 || ending || !track.events() || weight==0) return;
            AnimationTimeline.scan(clip.events,RuntimeAnimation.Event::seconds,clip.length(),loop(),elapsed,elapsed+step,
                first,(cycle,index,t)->{
                    if(++crossings>MAX_EVENTS) throw new IllegalStateException("Runtime event budget exhausted");
                    hits.add(new Hit(Math.max(0,Math.min(1,(t-begin)/step)),this,cycle,index));
                });
        }
        void advance(double dt) {
            if(ending) fadeAge+=dt;
            if(!frozen) age+=dt;
            if(!ending && age>=track.fade()) {
                exit=null; contribution=null; affected=null; exitPriority=track.priority(); channelExit=false;
            }
            if(step>0) {
                first=false;
                elapsed=begin+step;
                if(!loop() && elapsed+EPS>=clip.length()) {
                    elapsed=clip.length();
                    done=true;
                }
            }
        }
    }
    private Voice current(String key) {
        for(var v:voices) if(!v.ending && v.track.key().equals(key)) return v;
        return null;
    }
    private Voice create(Track track,Molang.Program program) {
        if(!track.mask().isEmpty() && !spec.masks().containsKey(track.mask()))
            throw new IllegalArgumentException("Unknown runtime mask "+track.mask());
        var clip=Objects.requireNonNull(lookup.apply(track.clip()));
        if(!(clip.length()>0)) throw new IllegalArgumentException("Runtime action requires a positive length");
        return new Voice(track,clip,program);
    }
    /** Sample just the outgoing layer, before higher layers, manual edits and physics.
     * The previous voice is released immediately. No chained players or old markers. */
    private void capture(Voice previous,Voice next) {
        int saved=cost;
        cost=0;
        try {
            byte[] affected=previous.affected==null?previous.channels.clone():previous.affected.clone();
            for(int i=0;i<affected.length;i++) affected[i]|=previous.channels[i];
            if(previous.track.blend()==Blend.WEIGHTED && next.track.blend()==Blend.WEIGHTED &&
                    previous.track.priority()==next.track.priority() && previous.exit==null) {
                mixer.begin();
                layerMix(previous,-1,null,0,life);
                next.contribution=mixer.freeze();
            } else {
                // A moved layer changes its ordering relative to intervening
                // voices. Capture and fade at the upper end of that interval,
                // so they appear exactly once on both sides of the fade.
                int through=Math.max(previous.exitPriority,next.track.priority());
                boolean same=through==previous.track.priority() && through==next.track.priority();
                mixLayers(-1,null,0,life,same?previous:null,through,false);
                next.exit=mixer.pose.clone();
                next.exitPriority=through;
                next.contribution=null;
                for(int i=0;i<affected.length;i++) affected[i]|=next.channels[i];
            }
            next.affected=affected;
            next.channelExit=previous.channelTrack || previous.channelExit;
        } finally { cost=saved; }
    }
    private void insert(Voice voice,End reason) {
        Voice previous=null;
        for(var v:voices) if(v.track.key().equals(voice.track.key())) { previous=v; break; }
        if(voices.size()>=MAX_TRACKS && previous==null)
            throw new IllegalStateException("Runtime track budget exhausted for "+voice.track.key());
        int pos=-1;
        if(previous!=null) {
            if(previous==driven) independent();
            if(voice.track.fade()>0) capture(previous,voice);
            if(previous.track.priority()==voice.track.priority()) pos=voices.indexOf(previous);
            end(previous,0,reason);
        }
        if(closed) return;
        if(pos<0) {
            pos=voices.size();
            while(pos>0 && voices.get(pos-1).track.priority()>voice.track.priority()) pos--;
        }
        voices.add(pos,voice);
    }
    boolean channelDriven() { return driven!=null && driven.channelTrack; }
    /** Drop only per-channel layers. Automatic states and unmasked tracks retain their clocks. */
    boolean clearChannels() {
        boolean changed=false;
        for(var v:List.copyOf(voices)) {
            if(closed) break;
            if(v.channelTrack || v.channelExit && v.ending) {
                end(v,0,End.STOPPED);
                changed=true;
            } else if(v.channelExit) {
                v.exit=null; v.contribution=null; v.affected=null; v.exitPriority=v.track.priority();
                v.age=Math.max(v.age,v.track.fade());
                v.channelExit=false;
                changed=true;
            }
        }
        if(changed && !closed) { cost=0; commit(); }
        return changed;
    }
    @Override public Handle play(Track track,Replay replay) { return play(track,replay,List.of()); }
    @Override public Handle play(Track track,Replay replay,List<Channels> channels) {
        check();
        Objects.requireNonNull(replay);
        if(!channels.isEmpty() && !output.channels())
            throw new UnsupportedOperationException("ModelCore module disabled: modules.channel-mixing");
        if(machines.containsKey(track.key())) throw new IllegalArgumentException("Reserved state layer "+track.key());
        var old=current(track.key());
        if(old!=null && old.track.clip().equals(track.clip()) && replay!=Replay.RESTART) {
            if(replay==Replay.CONTINUE) old.resume();
            return old;
        }
        var next=create(track,null);
        if(!channels.isEmpty()) next.select(List.copyOf(channels));
        mutate(()->{
            if(!next.channelTrack || output.channels()) insert(next,End.REPLACED);
        });
        return next;
    }
    private void end(Voice voice,double fade,End reason) {
        if(voice==null) return;
        if(voice==driven && !closed) independent();
        if(fade>0) capture(voice,voice);
        voice.fadeLength=fade;
        voice.fadeAge=0;
        voice.ending=true;
        if(fade==0) voices.remove(voice);
        notifyEnd(voice,reason);
    }
    private void notifyEnd(Voice voice,End reason) {
        if(voice.notified) return;
        voice.notified=true;
        if(!listeners.isEmpty()) broadcast(null,new Termination(voice.track.key(),voice.track.clip(),voice.stamp,reason));
    }
    private void clear(double fade,End reason) {
        for(var voice:List.copyOf(voices)) end(voice,fade,reason);
    }
    @Override public void stop(String key,double duration) {
        if(machines.containsKey(key)) { clearLayer(key,duration); return; }
        mutate(()->end(current(key),fade(duration),End.STOPPED));
    }
    @Override public void stopAll(double duration) {
        mutate(()->{
            independent();
            clear(fade(duration),End.STOPPED);
            for(var m:machines.values()) m.locked=true;
        });
    }

    private final class Machine {
        final Layer layer;
        final double[] available;
        State state;
        double entered,completedAt=Double.NaN;
        boolean locked;
        Machine(Layer layer) { this.layer=layer; available=new double[layer.rules().size()]; }
        void reset() {
            Arrays.fill(available,0);
            locked=false;
            change(layer.initial(),0,End.EXITED);
        }
        void change(String target,double fade,End reason) {
            var next=layer.states().get(target);
            if(next==null) throw new IllegalArgumentException("Unknown state "+layer.id()+"."+target);
            if(next.clip().isEmpty()) end(current(layer.id()),fade,reason);
            else insert(create(new Track(layer.id(),next.clip(),Loop.valueOf(next.loop().toUpperCase(Locale.ROOT)),
                Blend.valueOf(next.blend().toUpperCase(Locale.ROOT)),layer.priority(),layer.mask(),1,
                next.speed(),fade,true),next.weight()),reason);
            state=next;
            entered=time;
            completedAt=Double.NaN;
        }
        void advance(boolean atEnd) {
            if(locked || state.terminal()) return;
            var voice=current(layer.id());
            // ONCE leaves the mixer after its last sample. A hold, guard or cooldown may
            // defer the state exit beyond that tick, so retain completion on the state.
            if(atEnd && voice!=null && voice.done) completedAt=voice.clip.length();
            for(int i=0;i<available.length;i++) {
                var r=layer.rules().get(i);
                if(atEnd!=r.finished() || (!r.from().equals("*") && !r.from().equals(state.id())) ||
                    r.to().equals(state.id()) || time+EPS<available[i]) continue;
                if(atEnd && Double.isNaN(completedAt)) continue;
                if(!atEnd && !r.interrupt() && !state.interruptible()) continue;
                if(!r.interrupt() && time-entered+EPS<Math.max(state.hold(),r.hold())) continue;
                if(!r.trigger().isEmpty() && !triggers.contains(r.trigger())) continue;
                if(r.condition()!=null && expression(r.condition(),voice!=null?voice.position(voice.elapsed):Double.isNaN(completedAt)?time-entered:completedAt,life)==0)
                    continue;
                change(r.to(),r.fade(),atEnd?End.COMPLETED:End.INTERRUPTED);
                available[i]=time+r.cooldown();
                triggers.remove(r.trigger());
                if(r.exclusive()) {
                    for(var other:machines.values()) if(other!=this) other.locked=true;
                    for(var v:List.copyOf(voices)) if(!v.track.key().equals(layer.id())) end(v,r.fade(),End.INTERRUPTED);
                }
                break;
            }
        }
    }
    private Machine layer(String name) {
        var result=machines.get(name);
        if(result==null) throw new IllegalArgumentException("Unknown runtime layer "+name);
        return result;
    }
    @Override public void force(String name,String state,double seconds) {
        mutate(()->{
            var m=layer(name);
            m.change(state,fade(seconds),End.INTERRUPTED);
            m.locked=true;
        });
    }
    @Override public void release(String name) { mutate(()->layer(name).reset()); }
    @Override public void clearLayer(String name,double seconds) {
        mutate(()->{
            var m=layer(name);
            end(current(name),fade(seconds),End.EXITED);
            m.locked=true;
        });
    }

    private final class Listener implements Subscription {
        final String kind,id;
        final Consumer<Event> onEvent;
        final Consumer<Termination> onEnd;
        boolean cancelled;
        Listener(String kind,String id,Consumer<Event> onEvent,Consumer<Termination> onEnd) {
            this.kind=Objects.requireNonNull(kind);
            this.id=Objects.requireNonNull(id);
            this.onEvent=onEvent;
            this.onEnd=onEnd;
        }
        @Override public void close() {
            if(!closed && !cancelled) {
                check();
                cancelled=true;
                listeners.remove(this);
            }
        }
    }
    private Subscription add(Listener next) {
        mutate(()->{
            if(listeners.size()>=64) throw new IllegalStateException("Runtime subscription budget exhausted");
            if(!next.cancelled) listeners.add(next);
        });
        return next;
    }
    @Override public Subscription subscribe(String kind,String key,Consumer<Event> listener) {
        return add(new Listener(kind,key,Objects.requireNonNull(listener),null));
    }
    @Override public Subscription onEnd(Consumer<Termination> listener) {
        return add(new Listener("","",null,Objects.requireNonNull(listener)));
    }
    private void broadcast(Event event,Termination end) {
        boolean before=dispatching;
        dispatching=true;
        try {
            for(var listener:List.copyOf(listeners)) {
                if(closed && (end==null || end.reason()!=End.DESTROYED)) return;
                if(listener.cancelled) continue;
                try {
                    if(event!=null && listener.onEvent!=null &&
                        (listener.kind.isEmpty() || listener.kind.equals(event.kind())) &&
                        (listener.id.isEmpty() || listener.id.equals(event.id()))) listener.onEvent.accept(event);
                    if(end!=null && listener.onEnd!=null) listener.onEnd.accept(end);
                } catch(RuntimeException | LinkageError ex) { fault("Animation callback",ex); }
            }
        } finally { dispatching=before; }
    }
    void close() {
        if(closed) return;
        closed=true;
        clear(0,End.DESTROYED);
        listeners.clear();
        queue.clear();
        synchronizedHits=null;
        hits.clear();
        triggers.clear();
    }

    private double layerMix(Voice v,double fraction,Voice eventVoice,double eventTime,double age) {
        boolean current=fraction<0;
        double offset=current || v.frozen && !v.ending?0:delta*fraction;
        double envelope=v.envelope(offset);
        double from=v.ending?envelope:1-envelope;
        if(v.contribution!=null && from>0) mixer.add(v.contribution,v.affected,from);
        double w=v.ending?0:v.weight*(v.exit==null?envelope:1);
        if(w>0) {
            double position=v==eventVoice?eventTime:current?v.position(v.elapsed):v.position(v.begin+fraction*v.step);
            if(v.program!=null) {
                double factor=expression(v.program,position,age);
                if(!(factor>=0 && factor<=1)) throw new IllegalArgumentException("State weight outside 0..1 in "+v.track.key());
                w*=factor;
            }
            if(w>0) {
                charge(v.clip.source.cost(v.clip.index));
                w*=v.clip.source.sample(v.clip.index,position,age,resolver,scratch,workspace);
                if(!(w>=0 && w<=1+EPS)) throw new IllegalArgumentException("Invalid weight in "+v.track.clip());
                mixer.add(scratch,v.channels,null,v.track.blend(),Math.min(1,w));
            }
        }
        if(v.exit!=null && from>0) {
            if(v.exitPriority==v.track.priority()) mixer.add(v.exit,v.affected,null,Blend.OVERRIDE,from);
            else {
                if(exits==null) exits=new ArrayList<>();
                int at=exits.size();
                while(at>0 && exits.get(at-1).exitPriority<=v.exitPriority) at--;
                exits.add(at,v);
            }
        }
        return v.ending?envelope:v.exit==null?w:w*envelope;
    }

    private void flushExits(double fraction,long before) {
        while(!exits.isEmpty() && exits.getLast().exitPriority<before) {
            var v=exits.removeLast();
            double offset=fraction<0 || v.frozen && !v.ending?0:delta*fraction;
            double envelope=v.envelope(offset);
            mixer.add(v.exit,v.affected,null,Blend.OVERRIDE,v.ending?envelope:1-envelope);
        }
    }
    private void mixLayers(double fraction,Voice eventVoice,double eventTime,double age,
                           Voice stop,int through,boolean publish) {
        mixer.begin();
        int priority=Integer.MIN_VALUE;
        try {
            for(var v:voices) {
                if(v.track.priority()>through) break;
                if(priority!=v.track.priority()) {
                    mixer.flush();
                    priority=v.track.priority();
                    if(exits!=null) flushExits(fraction,priority);
                }
                double gain=layerMix(v,fraction,eventVoice,eventTime,age);
                if(publish) v.gain=gain;
                if(v==stop) break;
            }
            mixer.flush();
            if(exits!=null) flushExits(fraction,(long)through+1);
        } finally {
            if(exits!=null) exits.clear();
        }
    }
    private double[] mix(double fraction,Voice eventVoice,double eventTime) {
        boolean current=fraction<0;
        double age=life+(current?0:fraction*lifeStep);
        mixLayers(fraction,eventVoice,eventTime,age,null,Integer.MAX_VALUE,current);
        for(int i=0,p=0;i<scale.length;i++,p+=8) {
            int parent=controls.nodes().get(i).parent();
            double s=scale[i]=mixer.pose[p+7]*(parent<0?1:scale[parent]);
            if(!(s>=1./4096 && s<=4096)) throw new IllegalArgumentException("Invalid mixed scale at "+controls.nodes().get(i).key());
            for(int j=p;j<p+8;j++) if(!(Math.abs(mixer.pose[j])<=65536))
                throw new IllegalArgumentException("Invalid mixed transform at "+controls.nodes().get(i).key());
        }
        evaluations++;
        return mixer.pose;
    }
    private void commit() {
        pendingBase=false;
        revision++;
        // A numeric unmasked base loop has no mutable inputs. Keep its exact sampling
        // coordinates until a viewer or a synchronous bone query actually needs them.
        if(voices.size()==1 && !output.needsPose()) {
            var v=voices.getFirst();
            if(v.program==null && v.mask==null && v.channels==v.clip.channels && v.loop() && !v.ending && v.weight==1 &&
                    v.envelope(0)==1 && v.track.blend()==Blend.OVERRIDE &&
                    !v.clip.source.dynamic(v.clip.index) && v.clip.source.cost(v.clip.index)==0) {
                deferred=v.clip;
                deferredPosition=v.position(v.elapsed);
                v.gain=1;
                dirtyInput=false;
                return;
            }
        }
        try {
            var next=mix(-1,null,0);
            for(int p=0;p<next.length;p+=8) if(!Arrays.equals(local,p,p+8,next,p,p+8)) dirty++;
            System.arraycopy(next,0,local,0,local.length);
            deferred=null;
            dirtyInput=false;
        } catch(RuntimeException ex) { fault("Runtime pose",ex); }
    }
    private void prepare(Hit hit) {
        var voice=hit.voice;
        var item=voice.clip.events.get(hit.index);
        double age=life+hit.fraction*lifeStep;
        if(voice.program!=null) {
            double weight=expression(voice.program,item.seconds(),age);
            if(!(weight>=0 && weight<=1)) throw new IllegalArgumentException("Invalid event weight in "+voice.track.key());
            if(weight==0) return;
        }
        if(voice.clip.source.dynamic(voice.clip.index)) {
            charge(voice.clip.source.cost(voice.clip.index));
            if(voice.clip.source.weight(voice.clip.index,item.seconds(),age,resolver)==0) return;
        }
        BonePose pose=null;
        if(!item.locator().isEmpty()) {
            var sample=mix(hit.fraction,voice,item.seconds());
            pose=output.locator(item.locator(),Math.min(1,stepStart+stepSpan*hit.fraction),
                item.seconds()/voice.clip.length(),sample);
        }
        prepared.add(new Event(id,generation,voice.stamp,voice.track.key(),voice.track.clip(),hit.cycle,
            hit.index,item.seconds(),item.kind(),item.id(),item.source(),item.payload(),output.world(),pose));
    }

    /** A tick token prevents duplicate advancement. A jump of the token is not elapsed wall time. */
    boolean tick(long token,AnimationHost input) {
        if(closed) return false;
        if(token==lastTick) {
            if(synchronizedHits!=null && !synchronizedHits.isEmpty()) {
                cost=crossings=0;
                stationaryHits();
            }
            return false;
        }
        lastTick=token;
        return advance(.05,input);
    }
    void rebase(long token) { lastTick=token; }
    boolean advance(double seconds,AnimationHost input) {
        if(!(seconds>0 && seconds<=60)) throw new IllegalArgumentException("Animation interval");
        if(dispatching || closed) throw new IllegalStateException("Recursive or retired animation step");
        cost=crossings=0;
        for(int n=queue.size();n>0 && !closed;n--) {
            try { queue.removeFirst().run(); dirtyInput=true; }
            catch(RuntimeException ex) { fault("Deferred animation input",ex); }
        }
        if(closed) return false;
        if(!input.equals(host)) { resolver.hostChanged(input); host=input; dirtyInput=true; }
        lifeStep=seconds;
        inputDelta=delta=paused?0:seconds*rate;
        if(paused) {
            stationaryHits();
            life+=seconds;
            if(dirtyInput) commit();
            return true;
        }
        try {
            for(var m:machines.values()) {
                m.advance(false);
                if(closed) return false;
            }
            // Settle non-looping endpoints chronologically. A finished rule can start a
            // new action within the remaining interval. Never replay the input triggers.
            double remaining=inputDelta;
            int segments=0;
            do {
                if(++segments>32) throw new IllegalStateException("Runtime transition budget exhausted");
                delta=remaining;
                for(var v:voices) if(v!=driven && !v.loop() && !v.done && !v.frozen && !v.ending) {
                    double left=(v.clip.length()-v.elapsed)/v.speed;
                    if(left>EPS && left<delta-EPS) delta=left;
                }
                stepStart=(inputDelta-remaining)/inputDelta;
                stepSpan=delta/inputDelta;
                lifeStep=seconds*stepSpan;
                if(!segment()) return false;
                remaining-=delta;
            } while(remaining>EPS);
            triggers.clear();
            commit();
            return true;
        } catch(RuntimeException ex) {
            // Earlier complete segments already advanced their cursors. A rejected
            // segment cannot publish a partial batch or replay an earlier segment.
            paused=true;
            triggers.clear();
            fault("Runtime step paused",ex);
            return false;
        } finally {
            hits.clear(); prepared.clear();
            if(synchronizedHits!=null) synchronizedHits.clear();
        }
    }
    private void stationaryHits() {
        if(synchronizedHits==null || synchronizedHits.isEmpty()) return;
        stepStart=delta=lifeStep=0;
        stepSpan=1;
        for(var voice:voices) { voice.begin=voice.elapsed; voice.step=0; }
        try { dispatchHits(); }
        catch(RuntimeException ex) { fault("Synchronized event",ex); }
        finally {
            hits.clear(); prepared.clear();
            if(synchronizedHits!=null) synchronizedHits.clear();
        }
    }
    private boolean segment() {
        hits.clear();
        prepared.clear();
        for(var v:voices) v.scan(delta);
        dispatchHits();
        if(closed) return false;
        life+=lifeStep;
        time+=delta;
        for(var v:voices) v.advance(delta);
        for(int i=voices.size()-1;i>=0 && !closed;i--) {
            var v=voices.get(i);
            if(v.ending && v.fadeAge+EPS>=v.fadeLength) voices.remove(i);
            else if(v.done && !v.ending) notifyEnd(v,End.COMPLETED);
        }
        for(var m:machines.values()) {
            if(closed) return false;
            m.advance(true);
        }
        if(closed) return false;
        voices.removeIf(v->v.done && !v.ending && v.track.loop()==Loop.ONCE);
        return true;
    }
    private void dispatchHits() {
        if(synchronizedHits!=null) while(!synchronizedHits.isEmpty()) {
            var hit=synchronizedHits.getFirst();
            if(hit.fraction>stepStart+stepSpan+EPS) break;
            synchronizedHits.removeFirst();
            if(++crossings>MAX_EVENTS) throw new IllegalStateException("Runtime event budget exhausted");
            double t=Math.max(0,Math.min(1,(hit.fraction-stepStart)/stepSpan));
            hits.add(new Hit(t,hit.voice,hit.cycle,hit.index));
        }
        if(!hits.isEmpty()) {
            hits.sort(Comparator.comparingDouble(Hit::fraction));
            // Validate the entire batch before the first irreversible callback. A later
            // locator/budget error can then pause and retry without duplicating an earlier hit.
            for(var hit:hits) prepare(hit);
            for(int i=0;i<prepared.size() && !closed;i++) {
                events++;
                broadcast(prepared.get(i),null);
            }
        }
    }
    double[] local() {
        if(pendingBase) { cost=0; commit(); }
        if(deferred!=null) {
            deferred.source.sample(deferred.index,deferredPosition,0,null,scratch,workspace);
            System.arraycopy(scratch,0,local,0,local.length);
            deferred=null;
        }
        return local;
    }
    private Voice primary() {
        for(var v:voices) if(!v.ending) return v;
        return null;
    }
    String primaryClip() { var v=primary(); return v==null?null:v.track.clip(); }
    double progress() { var v=primary(); return v==null?1:v.position(v.elapsed)/v.clip.length(); }
    boolean finished() { var v=primary(); return v==null || v.done; }
    /** Only an exact single baked loop at normal speed may reuse a carrier. */
    boolean baked(String clip) {
        if(voices.size()!=1 || paused || rate!=1 || driven!=null) return false;
        var v=voices.getFirst();
        return !v.frozen && !v.ending && v.loop() && v.mask==null && v.channels==v.clip.channels && v.speed==1 && v.gain==1 &&
            v.track.clip().equals(clip) && !v.clip.source.dynamic(v.clip.index) &&
            Math.abs(v.elapsed*20-Math.rint(v.elapsed*20))<1e-6;
    }
    long elapsedTicks() { var v=primary(); return v==null?0:Math.round(v.elapsed*20); }
    @Override public Snapshot snapshot() {
        check();
        var states=new LinkedHashMap<String,String>();
        machines.forEach((key,m)->states.put(key,m.state.id()));
        return new Snapshot(id,generation,life,time,paused,states,voices.stream().map(Voice::playback).toList(),
            values,events,evaluations,expressions,dirty,faults,diagnostic);
    }
}

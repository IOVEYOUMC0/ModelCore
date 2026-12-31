package lab.modelcore;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import javax.imageio.ImageIO;
import lab.modelcore.api.BonePose;
import lab.modelcore.compiler.NativeRig;
import lab.modelcore.composer.Json;
import lab.modelcore.pack.PackBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.api.AnimationController.*;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

/** A real, verified Native program driven by explicit logical steps. No server clock or viewers. */
final class AnimationRuntimeTest {
    private static final AnimationHost HOST=AnimationHost.DEFAULT;
    private static NativeRig rig;
    private static Map<String,AnimationRuntime.Clip> clips;

    @BeforeAll static void compile(@TempDir Path root) throws Exception {
        var dir=Files.createDirectory(root.resolve("models"));
        var image=new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB);
        assertTrue(ImageIO.write(image,"png",dir.resolve("signal.png").toFile()));
        Files.writeString(dir.resolve("signal.geo.json"),"""
            {"minecraft:geometry":[{"bones":[
              {"name":"root","pivot":[0,0,0],"locators":{"tip":[0,0,0]},
               "cubes":[{"origin":[-1,0,-1],"size":[2,2,2],"uv":[0,0]}]}
            ]}]}
            """);
        var animated=map("root",map("position",map("0",List.of(0,0,0),"1",List.of(0,10,0))));
        var actions=map("idle",map("animation_length",1,"loop",true),
            "lift",map("animation_length",1,"loop",true,"bones",animated),
            "gate",map("animation_length",1,"loop",true,"blend_weight","v.source_weight","bones",animated),
            "batch",map("animation_length",1,"loop",true,"bones",animated),
            "edge",map("animation_length",1,"loop",true),
            "dupes",map("animation_length",1,"loop",true,"timeline",map("0.4",List.of("hit","hit"))),
            "dense",map("animation_length",1,"loop",true),
            "right",map("animation_length",1,"loop",true,"bones",map("root",map(
                "rotation",List.of(0,0,90),"position",List.of(0,200,0),"scale",List.of(2,2,2)))),
            "zero",map("animation_length",1,"loop",true,"bones",map("root",map("rotation",List.of(0,0,0)))),
            "jump",map("animation_length",1,"loop",true,"bones",map("root",map("rotation",List.of(0,0,8)))));
        Files.writeString(dir.resolve("signal.animation.json"),json(map("animations",actions)));
        var factor=map("min",0,"max",1,"default",1);
        var states=map("ready",map("clip","gate","weight","v.state_weight"),
            "instant",map("clip","lift","loop",false,"min_hold",.5),
            "state_wait",map("clip","lift","loop",false,"min_hold",1.1),
            "rule_wait",map("clip","lift","loop",false,"min_hold",1.05),
            "conditional",map("clip","lift","loop",false));
        var rules=new ArrayList<Object>();
        for(String name:List.of("instant","state_wait","rule_wait","conditional")) {
            rules.add(map("from","ready","to",name,"trigger",name));
            var finish=map("from",name,"to","ready","on","finished");
            if(name.equals("state_wait")) finish.put("min_hold",1.05);
            if(name.equals("rule_wait")) finish.put("min_hold",1.1);
            if(name.equals("conditional")) finish.put("when","v.state_weight > 0.5");
            rules.add(finish);
        }
        rules.add(map("from","ready","to","instant","trigger","shared","priority",5));
        rules.add(map("from","instant","to","ready","trigger","blocked"));
        var layer=map("id","automatic","priority",20,"initial","ready","states",states,"transitions",rules);
        var secondary=map("id","fallback","initial","waiting","states",map("waiting",map(),"won",map()),
            "transitions",List.of(map("from","waiting","to","won","trigger","shared")));
        var markers=map("lift",List.of(map("time",.4,"id","hit","locator","tip")),
            "gate",List.of(map("time",.01,"id","hit")),
            "batch",List.of(map("time",.01,"id","A"),map("time",.04,"id","B","locator","tip")),
            "edge",List.of(map("time",0,"id","start"),map("time",1,"id","end")),
            "dupes",List.of(map("time",.4,"id","hit"),map("time",.4,"id","other")),
            "dense",Collections.nCopies(129,map("time",.01,"id","crowded")));
        var config=map("enabled",true,"variables",map("source_weight",factor,"state_weight",factor),
            "layers",List.of(secondary,layer),"markers",markers);
        var options=map("backend","native","native_motion",true,"animation","idle","animations","all",
            "runtime_animation",config);
        Files.writeString(dir.resolve("signal.ui.json"),json(options));
        var out=root.resolve("built");
        PackBuilder.build(root,out,new PackBuilder.Options(1,900,Duration.ofMinutes(1),256L<<20,
            root.resolve("cache"),PackBuilder.Profile.NATIVE_ONLY),null);
        PackBuilder.verify(out);
        var rows=list(Json.parse(Files.readString(out.resolve(PackBuilder.REPORT))));
        assertEquals(1,rows.size());
        rig=NativeRig.read(obj(rows.getFirst()));
        var source=rig.runtimeAnimation();
        var loaded=new HashMap<String,AnimationRuntime.Clip>();
        for(int i=0;i<source.clips();i++)
            loaded.put(source.name(i),AnimationRuntime.Clip.of(source,i,rig.controls().bones()));
        clips=Map.copyOf(loaded);
    }

    private static final class Sink implements AnimationRuntime.Output {
        final List<Double> fractions=new ArrayList<>(),positions=new ArrayList<>();
        boolean fail;
        @Override public void check() {}
        @Override public UUID world() { return new UUID(0,1); }
        @Override public BonePose locator(String key,double fraction,double phase,double[] local) {
            if(!"locator:tip".equals(key)) throw new AssertionError(key);
            if(fail) throw new IllegalArgumentException("injected locator failure");
            fractions.add(fraction);
            positions.add(local[1]);
            return null; // The display integration tests cover world-space conversion.
        }
    }
    private final Sink sink=new Sink();
    private AnimationRuntime create(boolean automatic) {
        var controller=new AnimationRuntime(rig.runtimeAnimation(),rig.controls(),clips::get,
            Track.loop("base","idle"),0,false,0,sink);
        if(!automatic) controller.stopAll(0);
        return controller;
    }
    private static Track track(String clip,Loop loop,Blend blend,double fade) {
        return new Track("manual",clip,loop,blend,0,"",1,1,fade,true);
    }
    private static double degrees(AnimationRuntime controller) {
        var out=controller.local();
        return Math.toDegrees(2*Math.atan2(out[5],out[6]));
    }

    @Test void preparingALaterLocatorCannotPublishOrRepeatAnEarlierMarkerOnRetry() {
        for(boolean fail:List.of(false,true)) {
            var controller=create(false);
            var seen=new ArrayList<String>();
            controller.subscribe("marker","",event->seen.add(event.id()));
            controller.play(Track.loop("manual","batch"));
            sink.fail=fail;
            assertEquals(!fail,controller.advance(.05,HOST));
            if(fail) {
                assertTrue(controller.snapshot().paused());
                assertTrue(controller.snapshot().diagnostic().contains("injected locator failure"));
                assertTrue(seen.isEmpty(),"A must not escape an unprepared batch");
                sink.fail=false;
                controller.resume();
            }
            assertTrue(controller.advance(.05,HOST));
            assertEquals(List.of("A","B"),seen);
            assertEquals(2,controller.snapshot().events());
        }
    }

    @Test void zeroManualStateAndSourceWeightsSuppressEventsWithoutStoppingTheClock() {
        for(String muted:List.of("none","manual","state_weight","source_weight")) {
            var controller=create(!muted.equals("manual"));
            var hits=new ArrayList<Event>();
            controller.marker("hit",hits::add);
            if(muted.equals("manual")) controller.play(Track.loop("manual","gate")).weight(0);
            else if(!muted.equals("none")) controller.variables(Map.of(muted,0d));
            assertTrue(controller.advance(.05,HOST));
            var track=controller.snapshot().tracks().getFirst();
            assertEquals(.05,track.elapsed(),1e-12);
            assertEquals(muted.equals("none")?1:0,track.weight(),1e-12);
            assertEquals(muted.equals("none")?1:0,hits.size(),muted);
        }
    }

    @Test void interruptionCapturesOnlyLayerExitAndKeepsLiveLowerChannels() {
        var controller=create(false);
        controller.play(Track.loop("base","lift"));
        var mask=List.of(Channels.rotation("root",true));
        var right=track("right",Loop.LOOP,Blend.OVERRIDE,1);
        var zero=track("zero",Loop.LOOP,Blend.OVERRIDE,1);
        controller.play(track("zero",Loop.LOOP,Blend.OVERRIDE,0),Replay.RESTART,mask);
        controller.play(right,Replay.RESTART,mask);
        assertTrue(controller.advance(.4,HOST));
        assertEquals(36,degrees(controller),1e-8);
        assertEquals(4,controller.local()[1],1e-8);
        assertEquals(1,controller.local()[7],1e-8);
        var upper=controller.play(new Track("higher","jump",Loop.LOOP,Blend.ADDITIVE,5,"",1,1,0,false));
        controller.pause();
        assertTrue(controller.advance(.05,HOST));
        assertEquals(44,degrees(controller),1e-8);
        for(int n=0;n<100;n++) {
            controller.play(zero,Replay.RESTART,mask);
            assertTrue(controller.advance(.05,HOST));
            assertEquals(44,degrees(controller),1e-8,"upper additive applied once");
            assertEquals(3,controller.snapshot().tracks().size());
        }
        upper.close();
        assertTrue(controller.advance(.05,HOST));
        assertEquals(36,degrees(controller),1e-8);
        controller.resume();
        assertTrue(controller.advance(.5,HOST));
        assertEquals(18,degrees(controller),1e-8);
        assertEquals(9,controller.local()[1],1e-8);
        controller.stop("manual",.2);
        assertTrue(controller.advance(.1,HOST));
        assertEquals(9,degrees(controller),1e-8);
        assertTrue(controller.advance(.1,HOST));
        assertEquals(0,degrees(controller),1e-8);
        assertEquals(1,controller.local()[1],1e-8);
        assertEquals(1,controller.snapshot().events());
        assertThrows(IllegalArgumentException.class,()->controller.play(right,Replay.RESTART,List.of(Channels.rotation("tip",true))));
    }

    @Test void replacingTheSamePoseKeepsItsAmplitudeThroughoutTheFade() {
        for(var blend:Blend.values()) {
            var controller=create(false);
            controller.play(track("jump",Loop.LOOP,blend,0));
            assertTrue(controller.advance(.05,HOST));
            assertEquals(8,degrees(controller),1e-8);
            controller.play(track("jump",Loop.LOOP,blend,.1),Replay.RESTART);
            assertTrue(controller.advance(.05,HOST));
            assertEquals(8,degrees(controller),1e-8,blend.name());
            assertTrue(controller.advance(.05,HOST));
            assertEquals(8,degrees(controller),1e-8);
            assertEquals(1,controller.snapshot().tracks().size());
        }
    }

    @Test void changingPriorityDoesNotDoubleOrDropAnInterveningAdditiveLayer() {
        for(int original:List.of(-10,10)) {
            var controller=create(false);
            var mask=List.of(Channels.rotation("root",true));
            controller.play(new Track("middle","jump",Loop.LOOP,Blend.ADDITIVE,0,"",1,1,0,false));
            controller.play(new Track("top","jump",Loop.LOOP,Blend.ADDITIVE,20,"",1,1,0,false));
            controller.play(new Track("turn","right",Loop.LOOP,Blend.OVERRIDE,original,"",1,1,0,false),Replay.RESTART,mask);
            assertTrue(controller.advance(.05,HOST));
            double from=original<0?106:98;
            double to=original<0?8:16;
            assertEquals(from,degrees(controller),1e-8);
            controller.pause();
            for(int i=0;i<51;i++) {
                controller.play(new Track("turn","zero",Loop.LOOP,Blend.OVERRIDE,
                    i%2==0?-original:original,"",1,1,1,false),Replay.RESTART,mask);
                assertTrue(controller.advance(.05,HOST));
                assertEquals(from,degrees(controller),1e-8,"priority "+original+", interrupt "+i);
                assertEquals(3,controller.snapshot().tracks().size());
            }
            controller.resume();
            assertTrue(controller.advance(.5,HOST));
            assertEquals((from+to)*.5,degrees(controller),1e-8);
            assertTrue(controller.advance(.5,HOST));
            assertEquals(to,degrees(controller),1e-8);
        }
    }

    @Test void aRepeatedInterruptionKeepsTheWeightedPeerAndItsOwnAmplitude() {
        var controller=create(false);
        var mask=List.of(Channels.rotation("root",true));
        controller.play(new Track("peer","zero",Loop.LOOP,Blend.WEIGHTED,0,"",.5,1,0,false));
        controller.play(new Track("turn","right",Loop.LOOP,Blend.WEIGHTED,0,"",.5,1,0,false),Replay.RESTART,mask);
        assertTrue(controller.advance(.05,HOST));
        assertEquals(45,degrees(controller),1e-8);
        var target=new Track("turn","zero",Loop.LOOP,Blend.WEIGHTED,0,"",.5,1,1,false);
        controller.play(target,Replay.RESTART,mask);
        assertTrue(controller.advance(.4,HOST));
        assertEquals(27,degrees(controller),1e-8);
        controller.pause();
        for(int i=0;i<64;i++) {
            controller.play(target,Replay.RESTART,mask);
            assertTrue(controller.advance(.05,HOST));
            assertEquals(27,degrees(controller),1e-8);
        }
        controller.resume();
        assertTrue(controller.advance(.5,HOST));
        assertEquals(13.5,degrees(controller),1e-8);
    }

    @Test void finishedOnceStateHonorsTheLongerHoldWithoutLosingItsCompletion() {
        for(String state:List.of("instant","state_wait","rule_wait")) {
            var controller=create(true);
            var ends=new ArrayList<Termination>();
            var events=new ArrayList<Event>();
            controller.onEnd(end->{ if(end.clip().equals("lift")) ends.add(end); });
            controller.marker("hit",event->{ if(event.clip().equals("lift")) events.add(event); });
            controller.trigger(state);
            for(int step=1;step<=19;step++) assertTrue(controller.tick(step,HOST));
            assertEquals(state,controller.snapshot().states().get("automatic"));
            assertTrue(ends.isEmpty());
            assertTrue(controller.tick(20,HOST));
            assertEquals(1,ends.size());
            assertEquals(End.COMPLETED,ends.getFirst().reason());
            assertEquals(state.equals("instant")?"ready":state,controller.snapshot().states().get("automatic"));
            assertTrue(controller.tick(21,HOST));
            assertEquals(state.equals("instant")?"ready":state,controller.snapshot().states().get("automatic"));
            assertTrue(controller.tick(22,HOST));
            assertEquals("ready",controller.snapshot().states().get("automatic"),state);
            assertEquals(1,ends.size(),"releasing the waiting state must not complete its track twice");
            assertEquals(1,events.size());
        }
    }

    @Test void aFinishedConditionalRuleMayBecomeEligibleLaterAndResetClearsPendingCompletion() {
        var controller=create(true);
        controller.variables(Map.of("state_weight",0d));
        controller.trigger("conditional");
        assertTrue(controller.advance(1,HOST));
        assertEquals("conditional",controller.snapshot().states().get("automatic"));
        controller.variables(Map.of("state_weight",1d));
        assertTrue(controller.advance(.05,HOST));
        assertEquals("ready",controller.snapshot().states().get("automatic"));
        controller.trigger("rule_wait");
        assertTrue(controller.advance(1,HOST));
        assertEquals("rule_wait",controller.snapshot().states().get("automatic"));
        controller.reset();
        controller.trigger("instant");
        assertTrue(controller.advance(.1,HOST));
        assertEquals("instant",controller.snapshot().states().get("automatic"));
        assertEquals(.1,controller.progress(),1e-10);
    }

    @Test void variableBatchIsAtomicAndCallbackWritesWaitUntilTheNextStep() {
        var controller=create(true);
        var initial=controller.snapshot().variables();
        assertThrows(IllegalArgumentException.class,()->controller.variables(Map.of("state_weight",.5,"source_weight",2d)));
        assertThrows(IllegalArgumentException.class,()->controller.variables(Map.of("unknown",1d)));
        assertThrows(IllegalArgumentException.class,()->controller.variables(Map.of("state_weight",Double.NaN)));
        assertEquals(initial,controller.snapshot().variables());
        var seen=new ArrayList<Double>();
        controller.marker("hit",event->{
            controller.variables(Map.of("state_weight",.5,"source_weight",.8));
            seen.add(controller.snapshot().variables().get("state_weight"));
        });
        assertTrue(controller.advance(.05,HOST));
        assertEquals(List.of(1d),seen);
        assertEquals(initial,controller.snapshot().variables());
        assertTrue(controller.advance(.05,HOST));
        assertEquals(.4,controller.snapshot().tracks().getFirst().weight(),1e-10);
        assertEquals(.4,controller.local()[1],1e-10);
        controller.resetVariables();
        assertEquals(initial,controller.snapshot().variables());
    }

    @Test void higherPriorityLayerConsumesOneCoalescedTriggerAndBlockedInputsExpire() {
        var controller=create(true);
        assertThrows(IllegalArgumentException.class,()->controller.trigger("unknown"));
        controller.pause();
        controller.trigger("shared");
        controller.trigger("shared");
        assertTrue(controller.advance(.05,HOST));
        assertEquals("ready",controller.snapshot().states().get("automatic"));
        controller.resume();
        assertTrue(controller.advance(.05,HOST));
        assertEquals(Map.of("automatic","instant","fallback","waiting"),controller.snapshot().states());
        controller.trigger("blocked");
        assertTrue(controller.advance(.05,HOST)); // blocked by the .5 second minimum hold
        assertTrue(controller.advance(.5,HOST));
        assertTrue(controller.advance(.05,HOST));
        assertEquals(Map.of("automatic","instant","fallback","waiting"),controller.snapshot().states());
        controller.trigger("shared"); // the higher layer has no matching rule in this state
        controller.trigger("blocked");
        assertTrue(controller.advance(.05,HOST));
        assertEquals(Map.of("automatic","ready","fallback","won"),controller.snapshot().states());
    }

    @Test void simultaneousSourceAndConfiguredMarkersKeepTheirOwnSequenceAndSubscriptionLifetime() {
        var controller=create(false);
        var all=new ArrayList<Event>();
        var filtered=new ArrayList<Event>();
        controller.subscribe("marker","",all::add);
        var subscription=controller.marker("hit",filtered::add);
        controller.play(Track.loop("manual","dupes"));
        assertTrue(controller.advance(.4,HOST));
        assertEquals(List.of("gecko","gecko","config","config"),all.stream().map(Event::source).toList());
        assertEquals(List.of("hit","hit","hit","other"),all.stream().map(Event::id).toList());
        assertEquals(List.of(0,1,2,3),all.stream().map(Event::sequence).toList());
        assertEquals(3,filtered.size());
        subscription.close();
        subscription.close();
        assertTrue(controller.advance(1,HOST));
        assertEquals(8,all.size());
        assertEquals(3,filtered.size());
    }

    @Test void aSingleStepFromPointThreeToTwoPointFiveCrossesThreeMarkersInOrder() {
        var controller=create(false);
        var hits=new ArrayList<Event>();
        controller.marker("hit",hits::add);
        var track=controller.play(Track.loop("manual","lift"));
        track.seek(.30);
        assertTrue(controller.advance(2.20,HOST));
        assertEquals(List.of(0L,1L,2L),hits.stream().map(Event::cycle).toList());
        assertTrue(hits.stream().allMatch(e->e.playback()==track.generation() && e.seconds()==.4));
        assertEquals(2.5,track.playback().elapsed(),1e-12);
        assertEquals(5,controller.local()[1],1e-10);
        for(int i=0;i<3;i++) {
            assertEquals((.1+i)/2.2,sink.fractions.get(i),1e-10);
            assertEquals(4,sink.positions.get(i),1e-10);
        }
    }

    @Test void duplicateTicksSamplingPauseAndForwardSeekNeverRedeliver() {
        for(int speed:List.of(1,2)) {
            var controller=create(false);
            var hits=new ArrayList<Event>();
            controller.marker("hit",hits::add);
            var track=controller.play(Track.loop("manual","lift"));
            track.speed(speed);
            int expected=8/speed;
            for(int tick=1;tick<=expected;tick++) {
                assertTrue(controller.tick(tick,HOST));
                assertFalse(controller.tick(tick,HOST));
                for(int sample=0;sample<10;sample++) {
                    assertEquals(tick*.05*speed,controller.progress(),1e-10);
                    assertEquals(tick*.5*speed,controller.local()[1],1e-10);
                }
                assertEquals(tick==expected?1:0,hits.size());
            }
            controller.pause();
            assertTrue(controller.tick(expected+1,HOST));
            assertEquals(.4,controller.progress(),1e-10);
            controller.resume();
            track.seek(.2);
            track.seek(.6);
            assertTrue(controller.tick(expected+2,HOST));
            assertEquals(1,hits.size());
        }
    }

    @Test void oldGenerationLosesAllFutureMarkersAsSoonAsFadeOutBegins() {
        var controller=create(false);
        var hits=new ArrayList<Event>();
        controller.marker("hit",hits::add);
        var old=controller.play(Track.loop("manual","lift"));
        assertTrue(controller.advance(.35,HOST));
        var next=controller.play(track("lift",Loop.LOOP,Blend.OVERRIDE,.2));
        assertFalse(old.active());
        old.stop(0);
        assertTrue(next.active());
        assertTrue(controller.advance(.1,HOST));
        assertTrue(hits.isEmpty());
        assertTrue(controller.advance(.3,HOST));
        assertEquals(List.of(next.generation()),hits.stream().map(Event::playback).toList());
    }

    @Test void endPrecedesTheNextStartAndNonLoopingTracksFinishOnlyOnce() {
        for(var mode:Loop.values()) {
            var controller=create(false);
            var notices=new ArrayList<String>();
            controller.subscribe("marker","",e->notices.add(e.id()+"@"+e.cycle()));
            controller.onEnd(e->notices.add(e.reason().name()));
            var handle=controller.play(track("edge",mode,Blend.OVERRIDE,0));
            assertTrue(controller.advance(1,HOST));
            assertTrue(controller.advance(.05,HOST));
            if(mode==Loop.LOOP) assertEquals(List.of("start@0","end@0","start@1"),notices);
            else {
                assertEquals(List.of("start@0","end@0","COMPLETED"),notices);
                assertEquals(mode==Loop.HOLD,handle.active());
                if(handle.active()) assertEquals(1,handle.playback().phase(),1e-10);
            }
        }
    }

    @Test void overBudgetBatchAndInCallbackRetirementCannotLeakSubsequentEvents() {
        var over=create(false);
        var seen=new ArrayList<String>();
        over.subscribe("marker","",e->seen.add(e.id()));
        over.play(Track.loop("manual","dense"));
        assertFalse(over.advance(.05,HOST));
        assertTrue(over.snapshot().paused());
        assertTrue(over.snapshot().diagnostic().contains("budget"));
        assertTrue(seen.isEmpty());

        var retiring=create(false);
        retiring.subscribe("marker","",e->{ seen.add(e.id()); retiring.close(); });
        retiring.subscribe("marker","",e->seen.add("retired"));
        retiring.play(Track.loop("manual","batch"));
        assertFalse(retiring.advance(.05,HOST));
        assertEquals(List.of("A"),seen);
        assertThrows(IllegalStateException.class,retiring::snapshot);
    }
}

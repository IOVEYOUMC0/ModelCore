package lab.modelcore.api;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AnimationTimelineTest {
    private static AnimationTimeline clock(boolean loop) {
        return new AnimationTimeline(1,loop,List.of(new AnimationTimeline.Marker(.5,"sound_effects","s"),
            new AnimationTimeline.Marker(1,"particle_effects","p"),new AnimationTimeline.Marker(0,"timeline","t")));
    }

    @Test void orderedAcrossBoundariesAndCompletionOnlyOnce() {
        var clock=clock(true);
        var seen=new ArrayList<String>();
        clock.advance(2.25,m->seen.add(m.payload()),()->fail());
        assertEquals(List.of("t","s","p","t","s","p","t"),seen);
        clock.pause();
        clock.advance(1,m->fail(),()->fail());
        assertEquals(.25,clock.state().phase());
        clock.seek(.5);
        clock.resume();
        clock.speed(2);
        clock.advance(.25,m->seen.add(m.payload()),()->fail());
        assertEquals(List.of("p","t"),seen.subList(7,9));
        var once=clock(false);
        var completed=new AtomicInteger();
        for(int i=0;i<4;i++) once.advance(.5,m->{},completed::incrementAndGet);
        assertEquals(1,completed.get());
        assertTrue(once.state().finished());
    }

    @Test void fractionalPeriodsHaveOneBoundaryAndNoDuplicateMarkers() {
        var loop=new AnimationTimeline(.1,true,List.of(new AnimationTimeline.Marker(.1,"end","end"),
            new AnimationTimeline.Marker(0,"start","start")));
        var seen=new ArrayList<String>();
        loop.advance(.3,m->seen.add(m.kind()),()->fail());
        assertEquals(List.of("start","end","start","end","start","end","start"),seen);
        assertEquals(0,loop.state().phase());
        loop.advance(.01,m->fail(),()->fail());
        var once=clock(false);
        var done=new AtomicInteger();
        for(int i=0;i<10;i++) once.advance(.1,m->{},done::incrementAndGet);
        assertEquals(1,done.get());
    }

    @Test void reentrantSeekInvalidatesPreviousBatchAndCatchUpIsBounded() {
        var clock=clock(true);
        var count=new AtomicInteger();
        clock.advance(1,m->{ count.incrementAndGet(); clock.seek(.25); },()->fail());
        assertEquals(1,count.get());
        assertEquals(.25,clock.state().phase());
        assertThrows(IllegalArgumentException.class,()->clock.advance(1000,m->fail(),()->fail()));
        assertEquals(.25,clock.state().phase());
    }
}

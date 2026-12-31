package lab.modelcore;

import lab.modelcore.api.Binding;
import lab.modelcore.api.Drivers;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Fixed expected values for the public synchronization mapping. */
final class AnimationSyncMathTest {
    /** No Bukkit runtime, entities, queries, packet encoding or rendering. */
    @Test void driverAndAbsoluteMappingWorkload() {
        boolean full=Boolean.getBoolean("modelcore.fullBenchmark");
        int warm=full?1000:8, samples=full?5000:40;
        for(boolean custom:new boolean[]{false,true}) for(int size:full?new int[]{1,100,500,1000}:new int[]{1,100}) {
            var inputs=new Binding[size];
            double[] durations=new double[size];
            for(int i=0;i<size;i++) {
                inputs[i]=switch(i%3) {
                    case 0 -> Binding.loop("two");
                    case 1 -> Binding.loop("three").ratio(-.5);
                    default -> Binding.loop("five").ratio(1.5).offsetCycles(.25);
                };
                durations[i]=i%3==0?2:i%3==1?3:5;
            }
            int[] calls={0};
            var source=custom?Drivers.custom(input->{calls[0]++;return input.tick()/20.;}):Drivers.timeCyclesPerSecond(1);
            long[] nanos=new long[samples];
            double sum=0;
            for(int tick=0;tick<warm+samples;tick++) {
                long begin=System.nanoTime();
                var snapshot=source.advance(tick);
                double mapped=0;
                for(int i=0;i<size;i++) mapped+=inputs[i].phaseAt(snapshot.position(),durations[i]);
                if(tick>=warm) nanos[tick-warm]=System.nanoTime()-begin;
                sum+=mapped;
                assertSame(snapshot,source.advance(tick));
                source.predict(tick+1);
            }
            assertTrue(sum>0 && sum<(double)(warm+samples)*size);
            assertEquals(warm+samples,source.snapshot().sequence());
            assertEquals(custom?warm+samples:0,calls[0]);
            java.util.Arrays.sort(nanos);
            System.out.printf(java.util.Locale.ROOT,
                "mathBench kind=%s n=%d warm=%d samples=%d p50ns=%d p95ns=%d p99ns=%d source=%d callbacks=%d%n",
                custom?"custom":"time",size,warm,samples,nanos[samples/2],nanos[samples*95/100],nanos[samples*99/100],
                samples,custom?calls[0]-warm:0);
            source.close();
        }
    }
    @Test void cycleMappingUsesSignedUnwrappedSource() {
        var a = Binding.loop("a");
        var b = Binding.loop("b").ratio(-.5);
        var c = Binding.loop("c").ratio(1.5).offsetCycles(.25);
        assertEquals(0, AnimationSyncImpl.mapPhase(0, a, 2), 1e-12);
        assertEquals(.25, AnimationSyncImpl.mapPhase(.25, a, 2), 1e-12);
        assertEquals(.875, AnimationSyncImpl.mapPhase(.25, b, 3), 1e-12);
        assertEquals(.625, AnimationSyncImpl.mapPhase(.25, c, 5), 1e-12);
        assertEquals(.75, AnimationSyncImpl.mapPhase(1, c, 5), 1e-12);
        assertEquals(.75, AnimationSyncImpl.mapPhase(-.25, a, 2), 1e-12);
        assertEquals(.8125, AnimationSyncImpl.mapPhase(2.375, c, 5), 1e-12);
    }

    @Test void timeMappingUsesExplicitSourceSecondsAndBoundaryModes() {
        var time = Binding.time("clip", 2);
        assertEquals(.5, AnimationSyncImpl.mapPhase(.5, time, 2), 1e-12);
        assertEquals(1.0 / 3.0, AnimationSyncImpl.mapPhase(.5, time, 3), 1e-12);
        assertEquals(0, AnimationSyncImpl.mapPhase(-.25, Binding.progress("clip"), 2), 1e-12);
        assertEquals(1, AnimationSyncImpl.mapPhase(1.25, Binding.progress("clip"), 2), 1e-12);
        assertEquals(.25, AnimationSyncImpl.mapPhase(-.25,
            Binding.loop("clip").boundary(Binding.Boundary.PING_PONG), 2), 1e-12);
    }

    @Test void fixedTimelineValuesMatchThePublishedAcceptanceTable() {
        var a = Binding.loop("a");
        var b = Binding.loop("b").ratio(-.5);
        var c = Binding.loop("c").ratio(1.5).offsetCycles(.25);
        double[] source = {0, .25, 1, 1.25, 1.5, 1.5, 1.75, 1.5, 1, -.25, 2.375, 2.125};
        double[] aExpected = {0, .25, 0, .25, .5, .5, .75, .5, 0, .75, .375, .125};
        double[] bExpected = {0, .875, .5, .375, .25, .25, .125, .25, .5, .125, .8125, .9375};
        double[] cExpected = {.25, .625, .75, .125, .5, .5, .875, .5, .75, .875, .8125, .4375};
        for (int i = 0; i < source.length; i++) {
            assertEquals(aExpected[i], AnimationSyncImpl.mapPhase(source[i], a, 2), 1e-12, "A at " + i);
            assertEquals(bExpected[i], AnimationSyncImpl.mapPhase(source[i], b, 3), 1e-12, "B at " + i);
            assertEquals(cExpected[i], AnimationSyncImpl.mapPhase(source[i], c, 5), 1e-12, "C at " + i);
        }
    }
}

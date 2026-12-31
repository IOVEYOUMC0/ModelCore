package lab.modelcore.api;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Deterministic contract tests for the public driver layer. */
final class AnimationDriverTest {
    @Test void replaceCanAnchorAtTheCurrentPoseOrAdoptTheNextInput() {
        var source=Drivers.custom(input->.25);
        source.advance(0);
        source.replace(input->4+input.tick()*.5,Rebind.KEEP_POSE);
        assertEquals(.25,source.advance(1).position());
        assertEquals(.75,source.advance(2).position());
        source.replace(input->-1,Rebind.ALIGN);
        assertEquals(-1,source.advance(3).position());
        assertFalse(source.snapshot().continuous());
        assertEquals(0,source.snapshot().delta());
    }
    @Test void controlsAndOfflineMappingDoNotDriveTheSource() {
        var source=Drivers.custom(input->{throw new AssertionError("Unexpected sample");});
        assertTrue(source.supports(AnimationDriver.Control.REPLACE_SOURCE));
        assertTrue(source.supports(AnimationDriver.Control.INPUT_DATA));
        assertFalse(source.supports(AnimationDriver.Control.RATE));
        assertTrue(Drivers.timeCyclesPerSecond(0).supports(AnimationDriver.Control.RATE));
        assertTrue(Drivers.distance(4).supports(AnimationDriver.Control.DISTANCE));
        assertFalse(Drivers.manual().supports(AnimationDriver.Control.DISTANCE));
        assertThrows(UnsupportedOperationException.class,()->Drivers.manual().setData(Map.of("v",2d)));
        assertEquals(.5,Binding.loop("turn").ratio(-.5).phaseAt(1,3),1e-12);
        assertEquals(1./3,Binding.time("turn",2).phaseAt(.5,3),1e-12);
        assertEquals(.25,Binding.Boundary.PING_PONG.phase(-.25),1e-12);
        assertThrows(IllegalArgumentException.class,()->Binding.loop("still").phaseAt(0,0));
        assertEquals(0,source.snapshot().sequence());
    }
    @Test void customFailureMessagesAndRecoveryAreBoundedByASilentFirstSample() {
        var source=Drivers.custom(input->{
            if(input.tick()==1) throw new IllegalStateException("");
            if(input.tick()==2) throw new NoClassDefFoundError("unloaded provider");
            return input.tick();
        });
        assertFalse(source.advance(0).failed());
        assertTrue(source.advance(1).failed());
        source.recover();
        assertTrue(source.advance(2).failed());
        assertEquals(0,source.snapshot().position());
        source.recover();
        assertFalse(source.advance(3).continuous());
        assertEquals(3,source.snapshot().position());
        assertEquals(1,source.advance(4).delta());
    }
    private static double phase(double value) {
        return value - Math.floor(value);
    }

    @Test void timeDriverKeepsUnwrappedPositionAcrossRateChangesAndReverse() {
        var driver = Drivers.timeCyclesPerSecond(1);
        assertEquals(0, driver.advance(0).position(), 1e-12);
        assertEquals(.25, driver.advance(5).position(), 1e-12);
        assertEquals(1, driver.advance(20).position(), 1e-12);
        driver.advance(25);
        driver.setRate(.5);
        assertEquals(1.5, driver.advance(35).position(), 1e-12);
        driver.pause();
        assertEquals(1.5, driver.advance(45).position(), 1e-12);
        driver.resume();
        driver.setRate(-1);
        assertEquals(1, driver.advance(55).position(), 1e-12);
        assertEquals(-.25, driver.advance(80).position(), 1e-12);
        assertEquals(.75, phase(-.25), 1e-12);
    }

    @Test void manualProgressAndDistancePreserveSignedValues() {
        var manual = Drivers.manual();
        manual.advanceBy(-.25);
        assertEquals(-.25, manual.snapshot().position(), 1e-12);
        manual.setPosition(2.375);
        assertEquals(2.375, manual.snapshot().position(), 1e-12);

        var progress = Drivers.progress();
        progress.setProgress(.3);
        assertEquals(.3, progress.snapshot().position(), 1e-12);
        progress.setProgress(1);
        assertTrue(progress.snapshot().finished());
        progress.setProgress(.4);
        assertFalse(progress.snapshot().finished());
        assertThrows(IllegalArgumentException.class, () -> progress.setProgress(Double.NaN));

        var distance = Drivers.distance(4);
        distance.setDistance(-1, 4);
        assertEquals(-.25, distance.snapshot().position(), 1e-12);
        distance.setDistance(9, 4);
        assertEquals(2.25, distance.snapshot().position(), 1e-12);
    }

    @Test void customSourceIsEvaluatedOncePerTickAndFaultsAreRecoverable() {
        var evaluations = new AtomicInteger();
        var driver = Drivers.custom(input -> {
            evaluations.incrementAndGet();
            return input.tick() / 20.0 + input.data().getOrDefault("offset", 0d);
        });
        driver.setData(Map.of("offset", .25));
        assertEquals(0, driver.predict(20).position(), 1e-12);
        assertEquals(0, evaluations.get(), "prediction must not call a custom source");
        assertEquals(1.25, driver.advance(20).position(), 1e-12);
        assertSame(driver.snapshot(), driver.advance(20));
        assertEquals(1, evaluations.get());

        driver.replace(input -> Double.NaN);
        var failed = driver.advance(21);
        assertTrue(failed.failed());
        assertTrue(failed.paused());
        assertEquals(1.25, failed.position(), 1e-12);
        driver.replace(input -> input.previous().position() + .5);
        driver.recover();
        assertEquals(1.75, driver.advance(22).position(), 1e-12);
    }

    @Test void absolutePauseAndOverflowKeepTheLastValidAnchor() {
        var d=Drivers.distance(4);
        d.setDistance(-1);
        d.pause();
        d.setDistance(9);
        assertEquals(-.25,d.snapshot().position());
        d.resume();
        d.setDistance(10);
        assertEquals(0,d.snapshot().position(),1e-12);
        d.setDistance(14);
        assertEquals(1,d.snapshot().delta(),1e-12);
        assertTrue(d.snapshot().continuous());
        d.seekCycles(3.5);
        assertFalse(d.snapshot().continuous());
        assertThrows(IllegalArgumentException.class,()->d.setDistance(Double.MAX_VALUE,Double.MIN_VALUE));
        assertEquals(3.5,d.snapshot().position());
        d.seekCycles(Double.MAX_VALUE);
        assertThrows(IllegalArgumentException.class,()->d.advanceBy(Double.MAX_VALUE));
        assertEquals(Double.MAX_VALUE,d.snapshot().position());
        var clock=Drivers.timeCyclesPerSecond(1);
        clock.advance(7);
        clock.pause();
        assertSame(clock.snapshot(),clock.predict(500));
        clock.advance(1L<<55);
        clock.resume();
        assertEquals(.4,clock.advance((1L<<55)+1).position(),1e-12);
        assertTrue(Drivers.progress(1).snapshot().finished());
        var rec=new AnimationDriver[1];
        rec[0]=Drivers.custom(in->rec[0].advance(in.tick()).position());
        assertTrue(rec[0].advance(3).failed());
        assertSame(rec[0].snapshot(),rec[0].advance(3));
    }

    @Test void unsupportedRateAndInvalidDataAreExplicit() {
        assertThrows(UnsupportedOperationException.class, () -> Drivers.manual().setRate(1));
        var driver = Drivers.manual();
        assertThrows(IllegalArgumentException.class, () -> driver.setData(Map.of("x", Double.NaN)));
        assertThrows(IllegalArgumentException.class, () -> driver.advance(-1));
        driver.close();
        assertThrows(IllegalStateException.class, () -> driver.advance(0));
    }

    @Test void customControlChangesPublishImmediatelyWithoutSampling() {
        var driver = Drivers.custom(input -> input.previous().position() + input.data().getOrDefault("step", 0d));
        var initial = driver.snapshot();
        driver.setData(Map.of("step", .25));
        var configured = driver.snapshot();
        assertTrue(configured.controlVersion() > initial.controlVersion());
        assertEquals(initial.sequence(), configured.sequence());
        assertEquals(initial.position(), configured.position(), 1e-12);

        driver.replace(input -> input.previous().position() + input.data().getOrDefault("step", 0d));
        var replaced = driver.snapshot();
        assertTrue(replaced.controlVersion() > configured.controlVersion());
        assertEquals(replaced.position(), configured.position(), 1e-12);
        assertEquals(.25, driver.advance(1).position(), 1e-12);
    }
}

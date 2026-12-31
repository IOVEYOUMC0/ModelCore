package lab.modelcore.api;

import java.util.Objects;

/**
 * Immutable timeline in world game ticks. The clock is independent of daylight.
 * Re-anchor at the same tick to change speed without changing the current pose.
 * The shader can loop a complete clip when its periods tile 24000 ticks.
 * A plain portrait can also hold the end of one pass. Re-anchor to a static pose
 * at completion, before the next client day. Subranges use {@link MenuPreview.Page#sample(long)}.
 */
public record MenuClock(double periodTicks,long tick,double phase,Rate rate,double from,double to,boolean loop) {
    /** Wire order. Paused uses the existing pose carrier for a plain portrait. */
    public enum Rate {
        NORMAL(1), QUARTER(.25), HALF(.5), DOUBLE(2), BACK_HALF(-.5), BACK(-1), BACK_DOUBLE(-2), PAUSED(0);
        private final double factor;
        Rate(double factor) { this.factor=factor; }
        public double factor() { return factor; }
    }

    public MenuClock {
        Objects.requireNonNull(rate);
        if(!Double.isFinite(periodTicks) || periodTicks<.001 || !(0<=from && from<to && to<=1)
            || !(phase>=from && phase<=to)) throw new IllegalArgumentException("Invalid clock period, phase or range");
    }
    public static MenuClock start(AnimationInfo clip,long now) {
        return new MenuClock(clip.seconds()*20,now,0,Rate.NORMAL,0,1,true);
    }
    public double at(long now) {
        if(tick==now || rate==Rate.PAUSED) return phase;
        double elapsed;
        try { elapsed=Math.subtractExact(now,tick); }
        catch(ArithmeticException overflow) { elapsed=(double)now-tick; }
        double delta=elapsed*rate.factor()/periodTicks;
        if(!loop) return Math.clamp(phase+delta,from,to);
        double span=to-from;
        double position=(phase-from+delta)%span;
        return from+(position<0?position+span:position);
    }
    public MenuClock rate(long now,Rate next) { return new MenuClock(periodTicks,now,at(now),next,from,to,loop); }
    public MenuClock seek(long now,double next) { return new MenuClock(periodTicks,now,next,rate,from,to,loop); }
    public MenuClock replay(long now) { return seek(now,rate.factor()<0?to:from); }

    /** Quantized period and complete clock wrap must agree with the compiled motion. */
    public boolean continuous(double seconds) {
        double periods=24000/periodTicks*rate.factor();
        return rate!=Rate.PAUSED && from==0 && to==1 && Math.abs(seconds*20-periodTicks)<1e-7
            && (loop?Math.abs(periods-Math.rint(periods))<1e-7:periodTicks/Math.abs(rate.factor())<23800);
    }
    /** Integral world tick when a finite pass began, relative to the 24000 tick cycle. */
    public int startTick() {
        if(loop || rate==Rate.PAUSED || from!=0 || to!=1)
            throw new IllegalStateException("A full moving single pass is required");
        double age=(rate.factor()<0?1-phase:phase)*periodTicks/Math.abs(rate.factor());
        return Math.floorMod(Math.floorMod(tick,24000L)-Math.round(age),24000);
    }
    /** Phase at the start of a client day, modulo one revolution. */
    public double intercept() {
        double delta=phase-Math.floorMod(tick,24000L)*rate.factor()/periodTicks;
        return delta-Math.floor(delta);
    }
}

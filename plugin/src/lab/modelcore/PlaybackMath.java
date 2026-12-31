package lab.modelcore;

import lab.modelcore.api.AnimationInfo;
import lab.modelcore.api.DisplayAnimation;

/** Pure logical clock shared by entity-backed and packet-driven carriers. */
final class PlaybackMath {
    private PlaybackMath() {}

    record State(double elapsedSeconds, double progress, boolean finished) {}

    private static DisplayAnimation.Playback mode(AnimationInfo animation,DisplayAnimation state) {
        return state.playback()==DisplayAnimation.Playback.DEFAULT ? animation.defaultPlayback() : state.playback();
    }

    private static double phase(double cycles,DisplayAnimation.Playback mode) {
        return switch(mode) {
            case LOOP, DEFAULT -> cycles - Math.floor(cycles);
            case ONCE -> cycles < 1 ? cycles : 0;
            case HOLD -> Math.clamp(cycles, 0, 1);
        };
    }

    /** Frequent pose-only reads don't need an elapsed/finished snapshot. */
    static double progress(AnimationInfo animation,DisplayAnimation state,long startedAt,long gameTime) {
        if(state.speed()==DisplayAnimation.Speed.PAUSED) return state.phase();
        if(animation.seconds()<=0) return 0;
        double elapsed=Math.max(0L,gameTime-startedAt)/20.0;
        return phase(elapsed*state.speed().factor()/animation.seconds(),mode(animation,state));
    }

    static State at(AnimationInfo animation, DisplayAnimation state, long startedAt, long gameTime) {
        double duration = animation.seconds();
        if (state.speed() == DisplayAnimation.Speed.PAUSED) {
            double phase = Math.clamp(state.phase(), 0, 1);
            return new State(duration * phase, phase, phase >= 1);
        }
        double elapsed = Math.max(0L, gameTime - startedAt) / 20.0;
        if (duration <= 0) return new State(elapsed, 0, false);
        double x = elapsed * state.speed().factor() / duration;
        var mode=mode(animation,state);
        return new State(elapsed,phase(x,mode),x>=1 &&
            (mode==DisplayAnimation.Playback.ONCE || mode==DisplayAnimation.Playback.HOLD));
    }

    record Carrier(WorldTag tag, long next) {}

    /** Keep a guard interval before the client's modular age wraps. Always rebase from logical time. */
    static Carrier carrier(AnimationInfo animation, DisplayAnimation choice, long start, long now) {
        var logical = at(animation, choice, start, now);
        var wire = ApiBridge.tag(choice, start);
        if (wire.speed() == WorldTag.PAUSED || animation.seconds() == 0)
            return new Carrier(wire, Long.MAX_VALUE);
        if (logical.finished())
            return new Carrier(WorldTag.paused(logical.progress(), wire.clip()), Long.MAX_VALUE);
        double ticks = animation.seconds() * 20 / wire.factor();
        var mode = choice.playback() == DisplayAnimation.Playback.DEFAULT ? animation.defaultPlayback() : choice.playback();
        boolean once = mode == DisplayAnimation.Playback.ONCE || mode == DisplayAnimation.Playback.HOLD;
        long end = once ? start + (long) Math.ceil(ticks) : Long.MAX_VALUE;
        long age = Math.max(0, now - start);
        if (!once && ticks <= WorldTag.DAY && Math.abs(WorldTag.DAY / ticks - Math.rint(WorldTag.DAY / ticks)) < 1e-9)
            return new Carrier(wire, Long.MAX_VALUE);
        // A clip too long for one wire window cannot be represented continuously. Use sparse phase tags.
        if (ticks >= WorldTag.DAY - 40 && age >= WorldTag.DAY - 40)
            return new Carrier(WorldTag.paused(logical.progress(), wire.clip()), Math.min(end, now + 20));
        long anchor = start;
        if (age >= WorldTag.DAY - 40) anchor = now - Math.round(logical.progress() * ticks);
        return new Carrier(ApiBridge.tag(choice, anchor), Math.min(end, anchor + WorldTag.DAY - 40));
    }
}

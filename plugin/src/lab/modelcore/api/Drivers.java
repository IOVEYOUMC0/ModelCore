package lab.modelcore.api;

import java.util.Map;

/** Factories for the built-in animation driver sources. */
public final class Drivers {
    private Drivers() {}

    public static AnimationDriver timeCyclesPerSecond(double cyclesPerSecond) {
        return new Impl(Kind.TIME, 0, cyclesPerSecond, null, 1);
    }
    public static AnimationDriver timeCyclesPerSecond(double initialPosition, double cyclesPerSecond) {
        return new Impl(Kind.TIME, initialPosition, cyclesPerSecond, null, 1);
    }
    public static AnimationDriver manual(double initialPosition) {
        return new Impl(Kind.MANUAL, initialPosition, 0, null, 1);
    }
    public static AnimationDriver manual() { return manual(0); }
    public static AnimationDriver progress() { return progress(0); }
    public static AnimationDriver progress(double initialProgress) {
        checkProgress(initialProgress);
        return new Impl(Kind.PROGRESS, initialProgress, 0, null, 1);
    }
    public static AnimationDriver distance(double unitsPerCycle) {
        checkPositive(unitsPerCycle, "unitsPerCycle");
        return new Impl(Kind.DISTANCE, 0, 0, null, unitsPerCycle);
    }
    public static AnimationDriver distance(double initialDistance, double unitsPerCycle) {
        checkPositive(unitsPerCycle, "unitsPerCycle");
        return new Impl(Kind.DISTANCE, initialDistance / unitsPerCycle, 0, null, unitsPerCycle);
    }
    public static AnimationDriver custom(AnimationDriver.Source source) {
        return custom(0, source);
    }
    public static AnimationDriver custom(double initialPosition, AnimationDriver.Source source) {
        if (source == null) throw new NullPointerException("source");
        return new Impl(Kind.CUSTOM, initialPosition, 0, source, 1);
    }

    static void checkFinite(double value, String name) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException(name + " must be finite");
    }
    static void checkProgress(double value) {
        if (!Double.isFinite(value) || value < 0 || value > 1)
            throw new IllegalArgumentException("progress must be between 0 and 1");
    }
    static void checkPositive(double value, String name) {
        if (!(value > 0) || !Double.isFinite(value)) throw new IllegalArgumentException(name + " must be positive");
    }
    static Map<String, Double> copyData(Map<String, Double> values) {
        if (values == null || values.isEmpty()) return Map.of();
        var copy = new java.util.LinkedHashMap<String, Double>();
        values.forEach((key, value) -> {
            if (key == null || key.isBlank() || value == null || !Double.isFinite(value))
                throw new IllegalArgumentException("data must contain finite values and non-blank keys");
            copy.put(key, value);
        });
        return Map.copyOf(copy);
    }

    private enum Kind { TIME, MANUAL, PROGRESS, DISTANCE, CUSTOM }

    /** One mutable state machine per source. Only immutable snapshots escape. */
    private static final class Impl implements AnimationDriver {
        private final Kind kind;
        private final double unitsPerCycle;
        private AnimationDriver.Source source;
        private Map<String, Double> data = Map.of();
        private long sequence, controlVersion, lastTick;
        private double position, rate, anchorPosition;
        private long anchorTick;
        private boolean initialized, paused, finished, closed, sampling, reanchor, discontinuity;
        private double bias;
        private String failure = "";
        private volatile Snapshot current;

        Impl(Kind kind, double position, double rate, AnimationDriver.Source source, double unitsPerCycle) {
            Drivers.checkFinite(position, "position");
            if (kind == Kind.TIME && !Double.isFinite(rate)) throw new IllegalArgumentException("rate must be finite");
            this.kind = kind;
            this.position = position;
            this.anchorPosition = position;
            this.rate = rate;
            this.source = source;
            this.unitsPerCycle = unitsPerCycle;
            finished = kind == Kind.PROGRESS && position == 1;
            current = snapshotOf(0, 0, false);
        }

        private Snapshot snapshotOf(long tick, double delta, boolean continuous) {
            return new Snapshot(sequence, controlVersion, tick, position, delta, continuous,
                paused, finished, kind == Kind.TIME, kind == Kind.TIME ? rate : 0, failure);
        }
        private void checkOpen() {
            if (closed) throw new IllegalStateException("Animation driver is closed");
            if (sampling) throw new IllegalStateException("A custom source cannot drive itself recursively");
        }
        private void checkRate(double value) { if (!Double.isFinite(value)) throw new IllegalArgumentException("rate must be finite"); }
        private void commit(long tick, double delta, boolean continuous) {
            if (!Double.isFinite(position)) throw new IllegalArgumentException("driver position overflow");
            current = snapshotOf(tick, delta, continuous);
        }
        @Override public boolean supports(Control control) {
            return switch(control) {
                case RATE -> kind==Kind.TIME;
                case DISTANCE -> kind==Kind.DISTANCE;
                case INPUT_DATA, REPLACE_SOURCE -> kind==Kind.CUSTOM;
            };
        }
        @Override public Snapshot snapshot() { return current; }
        @Override public Snapshot advance(long tick) {
            checkOpen();
            if (tick < lastTick || tick < 0) throw new IllegalArgumentException("logical tick moved backwards");
            if (initialized && tick == lastTick) return current;
            double delta = initialized ? (tick - lastTick) / 20.0 : 0;
            boolean continuous = false;
            double previousPosition = position;
            try {
                if (kind == Kind.TIME && !paused) {
                    position = anchorPosition + ((tick - anchorTick) / 20.0) * rate;
                    continuous = position != previousPosition;
                } else if (kind == Kind.CUSTOM && !paused) {
                    double value;
                    sampling=true;
                    try { value = source.sample(new Input(tick, delta, current, data)); }
                    finally { sampling=false; }
                    if(closed) return current;
                    checkFinite(value,"custom source result");
                    if(reanchor) {
                        double offset=previousPosition-value;
                        checkFinite(offset,"custom source offset");
                        bias=offset;
                        reanchor=false;
                        position=previousPosition;
                    } else position=value+bias;
                    continuous=initialized && !discontinuity && position!=previousPosition;
                }
                checkFinite(position,"animation position");
                if(continuous) checkFinite(position-previousPosition,"animation delta");
                discontinuity=false;
                lastTick = tick;
                if (!initialized) { initialized = true; anchorTick = tick; anchorPosition = position; }
                sequence++;
                commit(tick, continuous ? position-previousPosition : 0, continuous);
                return current;
            } catch (Exception | LinkageError error) {
                if(closed) return current;
                position = previousPosition;
                initialized=true;
                lastTick=tick;
                failure = error.getMessage() == null || error.getMessage().isBlank()
                    ? error.getClass().getName() : error.getMessage();
                discontinuity=true;
                paused = true;
                sequence++;
                commit(tick, 0, false);
                return current;
            }
        }
        @Override public Snapshot predict(long tick) {
            if (closed || paused || kind != Kind.TIME || tick <= lastTick) return current;
            double value = anchorPosition + ((tick - anchorTick) / 20.0) * rate;
            if(!Double.isFinite(value) || !Double.isFinite(value-position)) return current;
            return new Snapshot(sequence + 1, controlVersion, tick, value, value-position,
                value != position, false, finished, true, rate, failure);
        }
        @Override public void setRate(double value) {
            checkOpen(); checkRate(value);
            if (kind != Kind.TIME) throw new UnsupportedOperationException("Rate control is only available for time drivers");
            advance(lastTick);
            anchorPosition = position; anchorTick = lastTick; rate = value; controlVersion++;
            commit(lastTick, 0, false);
        }
        @Override public void pause() { checkOpen(); if (initialized) advance(lastTick); paused = true; controlVersion++; commit(lastTick,0,false); }
        @Override public void resume() {
            checkOpen();
            if(!paused) return;
            paused=false;
            if(kind==Kind.CUSTOM) reanchor=true;
            anchorPosition=position; anchorTick=lastTick; controlVersion++; commit(lastTick,0,false);
        }
        private void position(double value,boolean continuous,boolean end) {
            checkFinite(value,"position");
            double change=continuous?value-position:0;
            checkFinite(change,"animation delta");
            position=anchorPosition=value;
            anchorTick=lastTick;
            controlVersion++;
            finished=end;
            commit(lastTick,change,change!=0);
        }
        @Override public void seekCycles(double value) {
            checkOpen();
            if(kind==Kind.PROGRESS) checkProgress(value);
            position(value,false,kind==Kind.PROGRESS && value==1);
            bias=0;
            reanchor=kind==Kind.CUSTOM;
        }
        @Override public void setPosition(double value) {
            checkOpen(); checkFinite(value,"position");
            if(kind==Kind.PROGRESS) checkProgress(value);
            if(paused) {
                double offset=position-value;
                checkFinite(offset,"paused input offset");
                bias=offset;
                return;
            }
            double next=value+bias;
            if(kind==Kind.PROGRESS) checkProgress(next);
            position(next,true,kind==Kind.PROGRESS && next==1);
        }
        @Override public void advanceBy(double value) {
            checkOpen(); checkFinite(value,"cycles");
            if(paused) return;
            double next=position+value;
            if(kind==Kind.PROGRESS) checkProgress(next);
            position(next,true,kind==Kind.PROGRESS && next==1);
        }
        @Override public void setProgress(double value) {
            checkOpen(); checkProgress(value);
            if(paused) { bias=position-value; return; }
            position(Math.max(0,Math.min(1,value+bias)),false,value+bias>=1);
        }
        @Override public void setDistance(double distance,double units) {
            checkPositive(units,"unitsPerCycle");
            setPosition(distance/units);
        }
        @Override public void setDistance(double distance) {
            if(kind!=Kind.DISTANCE) throw new UnsupportedOperationException("Not a distance driver");
            setDistance(distance,unitsPerCycle);
        }
        @Override public void setData(Map<String, Double> values) {
            checkOpen();
            var copy=copyData(values);
            if(kind!=Kind.CUSTOM) throw new UnsupportedOperationException("Input data requires a custom source");
            data=copy;
            controlVersion++;
            // Publish the control mutation immediately.  A synchronization group
            // may refresh its immutable snapshot before the next logical tick.
            commit(lastTick,0,false);
        }
        @Override public void replace(AnimationDriver.Source next) {
            checkOpen(); if (kind != Kind.CUSTOM) throw new UnsupportedOperationException("Only custom drivers can replace their source");
            if (next == null) throw new NullPointerException("source");
            source=next; bias=0; reanchor=false; discontinuity=true; failure=""; paused=false; controlVersion++;
            // Replacement is observable immediately and starts from the last
            // valid pose.  The next advance is still the only source evaluation.
            anchorPosition=position; anchorTick=lastTick;
            commit(lastTick,0,false);
        }
        @Override public void recover() { checkOpen(); failure=""; paused=false; anchorPosition=position; anchorTick=lastTick; controlVersion++; commit(lastTick,0,false); }
        @Override public boolean closed() { return closed; }
        @Override public void close() {
            if(closed) return;
            closed=true; paused=true; controlVersion++;
            data=Map.of();
            source=null;
            commit(lastTick,0,false);
        }
    }
}

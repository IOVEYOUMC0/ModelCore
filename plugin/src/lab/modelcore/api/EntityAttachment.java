package lab.modelcore.api;

/** Feet-relative offset in blocks. Side and forward rotate with yaw. Pitch never rotates the offset.
 * A binding ends when its source is invalid, leaves the world or would need an unloaded destination chunk. */
public record EntityAttachment(double side, double up, double forward, boolean followPitch, int interpolationTicks) {
    public static final EntityAttachment FEET = new EntityAttachment(0, 0, 0, false, 1);
    public EntityAttachment {
        if (!Double.isFinite(side) || !Double.isFinite(up) || !Double.isFinite(forward)
                || interpolationTicks < 0 || interpolationTicks > 59)
            throw new IllegalArgumentException("Expected a finite attachment offset and 0..59 interpolation ticks");
    }
}

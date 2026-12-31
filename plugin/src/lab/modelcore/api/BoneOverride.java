package lab.modelcore.api;

import java.util.Objects;

/**
 * One local change. Null channels keep the authored value. ADD uses t + dt, q * dq and s * ds.
 * REPLACE sets just the supplied channels. Translation uses author pixels in the parent's axes.
 */
public record BoneOverride(Mode mode,Translation translation,Rotation rotation,Double scale) {
    public enum Mode { ADD, REPLACE }
    public record Translation(double x,double y,double z) {
        public Translation {
            if(!(Math.abs(x)<=256 && Math.abs(y)<=256 && Math.abs(z)<=256))
                throw new IllegalArgumentException("Local translation must be within 256 pixels per axis");
        }
    }
    /** Right-handed unit quaternion in xyzw order. Finite nonzero inputs are normalized. */
    public record Rotation(double x,double y,double z,double w) {
        public Rotation {
            double norm=Math.hypot(Math.hypot(x,y),Math.hypot(z,w));
            if(!(norm>1e-12 && Double.isFinite(norm))) throw new IllegalArgumentException("Invalid bone quaternion");
            x/=norm; y/=norm; z/=norm; w/=norm;
        }
    }
    public BoneOverride {
        Objects.requireNonNull(mode);
        if(translation==null && rotation==null && scale==null) throw new IllegalArgumentException("Missing bone channels");
        if(scale!=null && !(scale>=.0625 && scale<=16)) throw new IllegalArgumentException("Expected uniform scale 1/16..16");
    }
    public static BoneOverride rotate(double x,double y,double z,double w) {
        return new BoneOverride(Mode.ADD,null,new Rotation(x,y,z,w),null);
    }
    public static BoneOverride replaceRotation(double x,double y,double z,double w) {
        return new BoneOverride(Mode.REPLACE,null,new Rotation(x,y,z,w),null);
    }
}

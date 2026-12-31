package lab.modelcore.api;

import java.util.Objects;
import java.util.Optional;
import org.bukkit.entity.Player;

/**
 * A named slot on a Native display. Calls require the Paper primary thread.
 * Replacing or closing a slot expires the old handle. The ItemStack is copied.
 * A borrowed model returns to its original local transform at the parent's last
 * anchor on detach. A transferred model retires with the slot, including descendants.
 */
public interface ModelAttachment extends AutoCloseable {
    enum Ownership { BORROW, TRANSFER }
    enum Status { VISIBLE, HIDDEN, MISSING_POINT, RETIRED }
    /** Translation in local blocks, unit xyzw rotation, positive uniform scale.
     * Inheritance switches affect orientation and size, never the attachment point. */
    record Placement(double x,double y,double z,BoneOverride.Rotation rotation,double scale,
                     boolean inheritRotation,boolean inheritScale) {
        public static final Placement IDENTITY=new Placement(0,0,0,new BoneOverride.Rotation(0,0,0,1),1,true,true);
        public Placement {
            Objects.requireNonNull(rotation);
            if(!(Math.abs(x)<=64 && Math.abs(y)<=64 && Math.abs(z)<=64 && scale>=1./64 && scale<=16))
                throw new IllegalArgumentException("Invalid attachment placement");
        }
    }
    String slot();
    String node();
    boolean active();
    boolean visible();
    void visible(boolean value);
    /** Logical visibility for the current connection. Tracking and resource readiness
     * remain upper bounds. A replaced skeleton can lack this particular point. */
    Status status(Player viewer);
    Placement placement();
    void placement(Placement value);
    Optional<NativeDisplay> child();
    @Override void close();
}

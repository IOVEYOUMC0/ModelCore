package lab.modelcore.api;

import java.util.Objects;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

/**
 * A managed Native PARTS display. FOLLOW never hides the host. REPLACE hides it per eligible
 * connection and can remove its client-side attack/interaction target. Paper cannot tell which
 * plugins are hiding an already hidden host. REPLACE therefore requires an authoritative visibility
 * policy, independent of Player.canSee and the host tracker. Use FOLLOW if this is unavailable.
 * Migration is supported by packet transport only. Death visuals are opt-in, bounded to 100 ticks.
 */
public record BindingOptions(String key, Mode mode, EntityAttachment attachment, float scale,
                             boolean migrate, boolean persistent, ViewerPolicy policy, int deathTicks) {
    public enum Mode { FOLLOW, REPLACE }
    @FunctionalInterface public interface ViewerPolicy {
        /** Pure, synchronous decision on the owning thread. Include any third-party vanish/permission rules. */
        boolean eligible(Player viewer, LivingEntity host);
    }
    public BindingOptions {
        Objects.requireNonNull(mode);
        Objects.requireNonNull(attachment);
        if(key==null || !key.matches("[A-Za-z0-9_.:/-]{1,128}") || !Float.isFinite(scale) || scale<=0
                || deathTicks<0 || deathTicks>100)
            throw new IllegalArgumentException("Invalid binding key, scale or death duration");
    }
    public BindingOptions(String key,Mode mode,EntityAttachment attachment,float scale,boolean migrate,boolean persistent) {
        this(key,mode,attachment,scale,migrate,persistent,null,0);
    }
    public static BindingOptions follow(String key) {
        return new BindingOptions(key,Mode.FOLLOW,EntityAttachment.FEET,1,false,false);
    }
    public BindingOptions withPolicy(ViewerPolicy viewerPolicy) {
        return new BindingOptions(key,mode,attachment,scale,migrate,persistent,viewerPolicy,deathTicks);
    }
}

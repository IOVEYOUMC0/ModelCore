package lab.modelcore;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

/** Sample the original feet position before applying any attachment, never the rotated offset. */
final class HostMotion {
    private World world;
    private long time;
    private double x,y,z;
    private boolean reset;
    private AnimationHost last=AnimationHost.DEFAULT;

    void teleported() { reset=true; }
    AnimationHost last() { return last; }

    // Damageable.getMaxHealth reads the effective attribute value on both supported Paper lines.
    @SuppressWarnings("deprecation")
    AnimationHost read(Entity entity,Location feet) {
        RuntimeThreads.requireEntity(entity);
        World current=feet.getWorld();
        long now=current.getGameTime();
        double dx=feet.getX()-x, dy=feet.getY()-y, dz=feet.getZ()-z;
        double step=Math.hypot(dx,dz);
        boolean jump=reset || world!=current || now<=time || Math.hypot(step,dy)>=4;
        double rate=jump?0:20d/(now-time);
        world=current;
        x=feet.getX(); y=feet.getY(); z=feet.getZ(); time=now;
        reset=false;
        LivingEntity living=entity instanceof LivingEntity l?l:null;
        double headYaw=living==null?0:Math.IEEEremainder(feet.getYaw()-living.getBodyYaw(),360);
        return last=new AnimationHost(step*rate,dy*rate,living==null?20:living.getHealth(),
            living==null?20:living.getMaxHealth(),entity.isOnGround(),entity.isSneaking(),
            entity instanceof Player player && player.isSprinting(),living!=null && living.isSwimming(),
            entity.isInsideVehicle(),headYaw,feet.getPitch(),jump);
    }
}

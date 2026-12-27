package lab.modelcore;

import lab.modelcore.api.EntityAttachment;
import lab.modelcore.api.ModelDisplay;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

/** A source reference belongs to one lifetime, never to a replacement entity with the same UUID. */
final class EntityBinding {
    private final Entity source;
    private final EntityAttachment attachment;
    private final Location sent, scratch;
    final ModelDisplay display;

    EntityBinding(Entity source, EntityAttachment attachment, Location start, ModelDisplay display) {
        this.source = source;
        this.attachment = attachment;
        this.sent = start.clone();
        this.scratch = start.clone();
        this.display = display;
    }

    static Location position(Location at, EntityAttachment attachment) {
        if (!attachment.followPitch()) at.setPitch(0);
        double side = attachment.side(), forward = attachment.forward();
        if (side == 0 && forward == 0) return at.add(0, attachment.up(), 0);
        double yaw = Math.toRadians(at.getYaw());
        double s = Math.sin(yaw), c = Math.cos(yaw);
        return at.add(side*c - forward*s, attachment.up(), side*s + forward*c);
    }

    boolean update() {
        if (!display.isAlive() || !source.isValid() || source.getWorld() != sent.getWorld()) return false;
        var at = position(source.getLocation(scratch), attachment);
        if (at.getWorld() != sent.getWorld() || !PacketDisplays.loaded(at)) return false;
        if (sent.getX() == at.getX() && sent.getY() == at.getY() && sent.getZ() == at.getZ()
                && sent.getYaw() == at.getYaw() && sent.getPitch() == at.getPitch()) return true;
        if (!display.move(at, attachment.interpolationTicks())) return false;
        sent.setX(at.getX()); sent.setY(at.getY()); sent.setZ(at.getZ());
        sent.setYaw(at.getYaw()); sent.setPitch(at.getPitch());
        return true;
    }
}

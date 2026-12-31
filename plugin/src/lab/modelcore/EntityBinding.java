package lab.modelcore;

import java.util.function.Supplier;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.EntityAttachment;
import lab.modelcore.api.Locomotion;
import lab.modelcore.api.ModelDisplay;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

/** A source reference belongs to one lifetime, never to a replacement entity with the same UUID. */
final class EntityBinding {
    private final Entity source;
    private final EntityAttachment attachment;
    private final Location sent, scratch;
    private Controller controller;
    private HostMotion motionInput;
    private boolean ended;
    final ModelDisplay display;

    boolean follows(Entity host) { return !ended && source == host; }

    EntityBinding(Entity source, EntityAttachment attachment, Location start, ModelDisplay display) {
        this.source = source;
        this.attachment = attachment;
        this.sent = start.clone();
        this.scratch = start.clone();
        this.display = display;
        if(display instanceof NativeDisplays.Group group && group.runtime!=null) {
            motionInput=new HostMotion();
            group.host(motionInput.read(source,source.getLocation(scratch)));
        }
    }

    EntityBinding(Entity source, EntityAttachment attachment, Location start, ModelDisplay display,
                  Locomotion motion, Catalog.Model model, Supplier<Catalog> catalog) {
        this(source, attachment, start, display);
        controller = new Controller(motion, model, catalog, source.getLocation(scratch));
    }

    /** Validate both names before the first entity or virtual part is reserved. */
    static DisplayAnimation idle(Catalog.Model model, Locomotion motion) {
        ApiBridge.named(model, motion.walk());
        return DisplayAnimation.looping(ApiBridge.named(model, motion.idle()).animation());
    }

    private static final class Controller {
        private final Locomotion motion;
        private final Supplier<Catalog> catalog;
        private Catalog generation;
        private Catalog.Model model;
        private DisplayAnimation idle, walk;
        private double x, z;
        private boolean walking;
        private int slow;

        Controller(Locomotion motion, Catalog.Model model, Supplier<Catalog> catalog, Location host) {
            this.motion = motion;
            this.catalog = catalog;
            generation = catalog.get();
            int index = generation.find(model.id());
            if (index < 0 || generation.get(index) != model)
                throw new IllegalStateException("Model changed during attachment");
            bind(model);
            x = host.getX();
            z = host.getZ();
        }

        private void bind(Catalog.Model model) {
            this.model = model;
            idle = DisplayAnimation.looping(ApiBridge.named(model, motion.idle()).animation());
            walk = DisplayAnimation.looping(ApiBridge.named(model, motion.walk()).animation());
        }

        boolean update(ModelDisplay display, double hostX, double hostZ) {
            if (!model.id().equals(display.modelId())) return false;
            var current = catalog.get();
            if (generation != current) {
                int index = current.find(model.id());
                if (index < 0) return false;
                try { bind(current.get(index)); }
                catch (IllegalArgumentException missingOrAmbiguous) { return false; }
                generation = current;
            }
            double dx = hostX - x, dz = hostZ - z;
            x = hostX;
            z = hostZ;
            double step = Math.sqrt(dx*dx + dz*dz);
            if (step >= motion.teleportDistance()) {
                walking = false;
                slow = 0;
            } else if (step >= motion.startSpeed()) {
                walking = true;
                slow = 0;
            } else if (walking) {
                if (step > motion.stopSpeed()) slow = 0;
                else if (++slow >= motion.stopTicks()) walking = false;
            }

            // Keep movement history fresh during manual actions, but leave their clocks alone.
            var playing = display.animation();
            var desired = walking ? walk : idle;
            if (desired.equals(playing)) return true;
            var previous = walking ? idle : walk;
            if (!previous.equals(playing)) {
                if (playing.speed() == DisplayAnimation.Speed.PAUSED) return true;
                boolean once = playing.playback() == DisplayAnimation.Playback.ONCE
                    || playing.playback() == DisplayAnimation.Playback.DEFAULT
                    && playing.animation() < model.motions().size()
                    && model.motions().get(playing.animation()).mode().equals("once");
                if (!once || !display.finished()) return true;
            }
            display.play(desired);
            return true;
        }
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
        if(ended) return false;
        // RegionalRuntime drives the display and this follower on the same entity scheduler.
        RuntimeThreads.requireEntity(source);
        if (!display.isAlive() || !source.isValid() || source.getWorld() != sent.getWorld()) return false;
        return apply(source.getLocation(scratch));
    }

    void close() { ended=true; }

    void teleported(Entity entity) {
        if(entity==source && motionInput!=null) motionInput.teleported();
    }

    private boolean apply(Location host) {
        double x = host.getX(), z = host.getZ();
        if(motionInput!=null) ((NativeDisplays.Group)display).host(motionInput.read(source,host));
        var at = position(host, attachment);
        if (at.getWorld() != sent.getWorld() || !PacketDisplays.loaded(at)) return false;
        if (sent.getX() != at.getX() || sent.getY() != at.getY() || sent.getZ() != at.getZ()
                || sent.getYaw() != at.getYaw() || sent.getPitch() != at.getPitch()) {
            if (!display.move(at, attachment.interpolationTicks())) return false;
            sent.setX(at.getX()); sent.setY(at.getY()); sent.setZ(at.getZ());
            sent.setYaw(at.getYaw()); sent.setPitch(at.getPitch());
        }
        if (controller != null && !controller.update(display, x, z)) controller = null;
        return true;
    }
}

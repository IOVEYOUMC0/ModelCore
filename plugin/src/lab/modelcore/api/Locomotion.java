package lab.modelcore.api;

import java.util.Objects;

/**
 * Optional idle/walk controller for an entity attachment. Both names must resolve uniquely on the
 * selected physical model. Speeds are measured in horizontal blocks per server tick at the host,
 * independent of its yaw, pitch and the attachment offset.
 *
 * <p>The model starts in idle. A step at least {@code startSpeed} starts walking. Walking stops
 * after {@code stopTicks} consecutive steps at or below {@code stopSpeed}. A step at least
 * {@code teleportDistance} resets movement to idle immediately. Both clips loop at normal speed.
 *
 * <p>Pause suspends switching. A timed one-shot hands control back when finished. Other manual
 * choices, including hold, take precedence until one of the two configured clips is played with
 * {@link DisplayAnimation#looping(int)}. Switching models or losing either name on reload ends
 * automatic playback while position tracking continues for a surviving display.
 */
public record Locomotion(String idle, String walk, double startSpeed, double stopSpeed, int stopTicks,
                         double teleportDistance) {
    public Locomotion(String idle, String walk) {
        this(idle, walk, .03, .01, 3, 4);
    }

    public Locomotion {
        idle = Objects.requireNonNull(idle, "idle").strip();
        walk = Objects.requireNonNull(walk, "walk").strip();
        if (idle.isEmpty() || walk.isEmpty() || idle.equalsIgnoreCase(walk))
            throw new IllegalArgumentException("Expected two distinct animation names");
        if (!(stopSpeed >= 0 && startSpeed > stopSpeed && teleportDistance > startSpeed)
                || !Double.isFinite(teleportDistance) || stopTicks < 1)
            throw new IllegalArgumentException("Expected 0 <= stopSpeed < startSpeed < teleportDistance and positive stopTicks");
    }
}

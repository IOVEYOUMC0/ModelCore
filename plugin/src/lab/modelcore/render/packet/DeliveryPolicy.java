package lab.modelcore.render.packet;

import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;

/** Immutable packet policy. Read once, never during a player's visibility or pose calculation. */
public record DeliveryPolicy(int bundleSize, double distance, double vertical, double hysteresis) {
    public static final int DEFAULT_BUNDLE = 2048;
    public static final DeliveryPolicy DEFAULT = new DeliveryPolicy(DEFAULT_BUNDLE, 0, 0, 2);

    public DeliveryPolicy {
        if (bundleSize < 1 || bundleSize > 4096) throw new IllegalArgumentException("network.bundle-size must be 1..4096");
        check("max-distance", distance, 4096);
        check("max-vertical-distance", vertical, 4096);
        check("hysteresis", hysteresis, 64);
    }

    private static void check(String key, double value, int limit) {
        if (!(value >= 0 && value <= limit))
            throw new IllegalArgumentException("network." + key + " must be 0.." + limit);
    }

    public static DeliveryPolicy read(ConfigurationSection config) {
        if (config.contains("network.bundle-size") && !config.isInt("network.bundle-size"))
            throw new IllegalArgumentException("network.bundle-size must be an integer");
        return new DeliveryPolicy(config.getInt("network.bundle-size", DEFAULT_BUNDLE),
            number(config, "max-distance", 0), number(config, "max-vertical-distance", 0),
            number(config, "hysteresis", 2));
    }

    private static double number(ConfigurationSection config, String key, double fallback) {
        Object raw = config.get("network." + key);
        if (raw == null) return fallback;
        if (raw instanceof Number n) return n.doubleValue();
        throw new IllegalArgumentException("network." + key + " must be a number");
    }

    public boolean limited() { return distance > 0 || vertical > 0; }

    public boolean visible(Location origin, Location viewer, double distanceSquared, boolean resident) {
        double extra = resident ? hysteresis : 0;
        return (vertical == 0 || Math.abs(origin.getY() - viewer.getY()) <= vertical + extra)
            && (distance == 0 || distanceSquared <= (distance + extra) * (distance + extra));
    }
}

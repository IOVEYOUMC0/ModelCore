package lab.modelcore.api;

import java.util.Objects;

/**
 * A single Ray sprite. The GUI clock loops the selected clip independently of the world carrier.
 * Yaw is quantized to 64 directions, pitch to 10 degrees and scale to quarter octaves.
 */
public record PreviewOptions(String modelId, int animation, double yaw, double pitch, double scale, boolean spin,
                             String confirm, String cancel, String back) {
    public PreviewOptions(String modelId, int animation) {
        this(modelId, animation, 0, 10, 1, true, "确认", "取消", "返回");
    }

    public PreviewOptions {
        modelId = Objects.requireNonNull(modelId).strip();
        if (modelId.isEmpty() || animation < 0 || animation >= 16) throw new IllegalArgumentException("model or clip");
        if (!Double.isFinite(yaw) || !(pitch >= -70 && pitch <= 70) || !(scale >= .25 && scale <= Math.pow(2, 1.75)))
            throw new IllegalArgumentException("Invalid preview camera");
        for (String label : java.util.List.of(confirm, cancel, back))
            if (label.isBlank() || label.length() > 80 || label.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Invalid preview button");
    }

    public PreviewOptions select(String id, int clip) {
        return new PreviewOptions(id, clip, yaw, pitch, scale, spin, confirm, cancel, back);
    }

    public PreviewOptions camera(double yaw, double pitch, double scale, boolean spin) {
        return new PreviewOptions(modelId, animation, yaw, pitch, scale, spin, confirm, cancel, back);
    }

    public PreviewOptions buttons(String confirm, String cancel, String back) {
        return new PreviewOptions(modelId, animation, yaw, pitch, scale, spin, confirm, cancel, back);
    }
}

package lab.modelcore.api;

import java.util.Objects;

/**
 * Immutable settings for an inline Ray preview. Distances are GUI pixels, positive right and down.
 * The outer height rounds up to a tooltip line boundary. A blank animation selects the first action.
 * The client clock loops the clip. Pause shows its first pose and disables automatic rotation.
 */
public record ModelPreviewOptions(String modelId, String animation, int width, int height,
        double scale, int offsetX, int offsetY, DisplayAnimation.Speed speed, boolean paused,
        boolean autoRotate, double yaw, double pitch, int background, boolean borderless, int border,
        int modelSize) {
    public static final int TRANSPARENT = -1;

    /** Source-compatible constructor retaining the automatic-fit sizing behavior. */
    public ModelPreviewOptions(String modelId, String animation, int width, int height,
            double scale, int offsetX, int offsetY, DisplayAnimation.Speed speed, boolean paused,
            boolean autoRotate, double yaw, double pitch, int background, boolean borderless, int border) {
        this(modelId, animation, width, height, scale, offsetX, offsetY, speed, paused,
            autoRotate, yaw, pitch, background, borderless, border, 0);
    }

    public ModelPreviewOptions {
        modelId = Objects.requireNonNull(modelId).strip();
        animation = Objects.requireNonNull(animation).strip();
        Objects.requireNonNull(speed);
        if (modelId.isEmpty()) throw new IllegalArgumentException("Missing model ID");
        if (width < 24 || width > 160 || height < 24 || height > 158)
            throw new IllegalArgumentException("Canvas must fit 24..160 by 24..158 GUI pixels");
        if (2L * Math.abs((long) offsetX) + 18 > width || 2L * Math.abs((long) offsetY) + 18 > height)
            throw new IllegalArgumentException("Offset leaves less than 18 pixels for the model");
        if (modelSize < 0 || modelSize != 0 && (modelSize < 18
                || 2L * Math.abs((long) offsetX) + modelSize > width
                || 2L * Math.abs((long) offsetY) + modelSize > canvasHeight(height)))
            throw new IllegalArgumentException("Explicit model size must fit inside the canvas");
        if (!(scale >= .5 && scale <= 2) || !(pitch >= -70 && pitch <= 70) || !Double.isFinite(yaw))
            throw new IllegalArgumentException("Expected finite yaw, pitch -70..70 and scale 0.5..2");
        if (background < TRANSPARENT || background > 0xffffff || border < 0 || border > 0xffffff)
            throw new IllegalArgumentException("Expected RGB colours");
        if (speed == DisplayAnimation.Speed.PAUSED) paused = true;
    }

    public static Builder builder(String modelId) { return new Builder(modelId); }

    private static int canvasHeight(int height) { return Math.ceilDiv(height + 2, 10) * 10 - 2; }

    /** Non-item tooltips omit two pixels of trailing line spacing. */
    public int rows() { return (height + 11) / 10; }
    public int canvasHeight() { return rows() * 10 - 2; }

    public static final class Builder {
        private final String id;
        private String clip = "";
        private int width = 96, height = 88, x, y, background = TRANSPARENT, border = 0x72628f;
        private int size;
        private double zoom = 1, yaw, pitch = 10;
        private boolean paused, spin = true, borderless = true;
        private DisplayAnimation.Speed speed = DisplayAnimation.Speed.NORMAL;

        private Builder(String id) { this.id = id; }
        public Builder canvas(int width, int height) { this.width = width; this.height = height; return this; }
        public Builder offset(int x, int y) { this.x = x; this.y = y; return this; }
        public Builder animation(String name) { clip = name; return this; }
        public Builder scale(double factor) { zoom = factor; return this; }
        /** Sets the model's square layout size independently of canvas dimensions and offset. */
        public Builder modelSize(int pixels) { size = pixels; return this; }
        public Builder yaw(double degrees) { yaw = degrees; return this; }
        public Builder pitch(double degrees) { pitch = degrees; return this; }
        public Builder speed(DisplayAnimation.Speed speed) { this.speed = Objects.requireNonNull(speed); return this; }
        public Builder speed(double factor) {
            for (var value : DisplayAnimation.Speed.values()) if (value.factor() == factor) return speed(value);
            throw new IllegalArgumentException("Unsupported client playback speed " + factor);
        }
        public Builder paused(boolean value) { paused = value; return this; }
        public Builder autoRotate(boolean value) { spin = value; return this; }
        public Builder background(int rgb) { background = rgb; return this; }
        public Builder transparent() { return background(TRANSPARENT); }
        public Builder border(int rgb) { border = rgb; borderless = false; return this; }
        public Builder borderless(boolean value) { borderless = value; return this; }
        public ModelPreviewOptions build() {
            return new ModelPreviewOptions(id, clip, width, height, zoom, x, y, speed, paused,
                spin, yaw, pitch, background, borderless, border, size);
        }
    }
}

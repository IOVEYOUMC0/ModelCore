package lab.modelcore.api;

/**
 * A short-lived, private world preview on the owning Paper thread.
 * Replacing a preview retires the old handle. A stale close never affects its replacement.
 * Changing mode preserves the action, location, and progress for matching compiled clips.
 */
public interface PrivatePreview extends AutoCloseable {
    RenderPlan plan();
    boolean active();
    double progress();
    @Override void close();
}

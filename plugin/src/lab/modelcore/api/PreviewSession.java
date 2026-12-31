package lab.modelcore.api;

/** One isolated preview on the player's thread. Its access policy is fixed for its lifetime. */
public interface PreviewSession extends AutoCloseable {
    boolean isOpen();
    PreviewOptions options();

    /** Change model, clip, camera or labels. A denied selection leaves the current page unchanged. */
    boolean update(PreviewOptions options);

    /** Close this session if still current. Repeated calls are harmless. */
    @Override void close();
}

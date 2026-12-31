package lab.modelcore.api;

/** One plugin enable cycle and one living host lifetime. All methods require the Paper main thread. */
public interface ModelBinding extends AutoCloseable {
    String key();
    boolean active();
    /** The current display changes on replace. Its visibility and location belong to this binding. */
    NativeDisplay display();
    void pause();
    void resume();
    /** Stage a fresh model under the ordinary quota. Failure preserves the previous display. */
    void replace(String model);
    /** Unbind and remove the persistent declaration. Calling close repeatedly is safe. */
    @Override void close();
}

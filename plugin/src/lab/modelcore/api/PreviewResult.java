package lab.modelcore.api;

/** The final canonical selection. Only CONFIRMED expresses consent. Escape selects CANCELLED. */
public record PreviewResult(PreviewOptions options, Reason reason) {
    public enum Reason {
        CONFIRMED, CANCELLED, BACK, CLOSED, REPLACED, ACCESS_DENIED, PACK_UNAVAILABLE, DISCONNECTED, RELOADED
    }
}

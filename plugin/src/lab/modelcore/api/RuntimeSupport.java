package lab.modelcore.api;

import java.util.Objects;

/** Read-only model/transport preflight. No allocation of displays or packet IDs.
 * A model-level result cannot reserve capacity or guarantee a given player's pack
 * state. Check the requested node and representation before installing a layer. */
public record RuntimeSupport(Status status,String backend,String detail) {
    public enum Status {
        SUPPORTED, APPROXIMATE, REQUIRES_NATIVE, MISSING_RESOURCE, UNSUPPORTED, NOT_READY, RETIRED
    }
    public RuntimeSupport {
        Objects.requireNonNull(status);
        Objects.requireNonNull(backend);
        Objects.requireNonNull(detail);
    }
    /** True only for exact support. Approximate rendering requires an explicit decision. */
    public boolean supported() { return status==Status.SUPPORTED; }
    public static RuntimeSupport unsupported(String reason) {
        return new RuntimeSupport(Status.UNSUPPORTED,"",reason);
    }
}

package lab.modelcore.api;

import java.util.Objects;

/** Immutable capability result for one display and one synchronization binding. */
public record BindingSupport(boolean supported, String backend, String reason,
                             String clip, double clipSeconds, boolean exact,
                             double phaseStep) {
    public BindingSupport {
        Objects.requireNonNull(backend, "backend");
        Objects.requireNonNull(reason, "reason");
        if (clipSeconds < 0 || !Double.isFinite(clipSeconds) ||
            phaseStep < 0 || !Double.isFinite(phaseStep))
            throw new IllegalArgumentException("Invalid binding support result");
    }

    public static BindingSupport unsupported(String backend, String reason) {
        return new BindingSupport(false, backend, reason, null, 0, false, 0);
    }
}

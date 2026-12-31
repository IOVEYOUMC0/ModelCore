package lab.modelcore.api;

import java.util.Objects;

/** One display and its immutable synchronization mapping for {@link SyncGroup#bindAll}. */
public record BindingRequest(ModelDisplay display, Binding binding) {
    public BindingRequest {
        Objects.requireNonNull(display, "display");
        Objects.requireNonNull(binding, "binding");
    }
}

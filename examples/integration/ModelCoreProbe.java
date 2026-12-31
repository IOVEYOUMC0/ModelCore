package example;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Set;
import lab.modelcore.api.ModelCoreService;

/**
 * Include this class in the caller, outside the adapter that references new symbols.
 * Load the adapter only after supports(...) succeeds. Safe on early API 2 runtimes.
 */
public final class ModelCoreProbe {
    private ModelCoreProbe() {}

    public static boolean supports(ModelCoreService service, int minimumRevision, String... features) {
        if (service == null || service.apiVersion() != 2) return false;
        var lookup = MethodHandles.publicLookup();
        try {
            var revision = lookup.findVirtual(ModelCoreService.class, "apiRevision", MethodType.methodType(int.class));
            if ((int) revision.invokeExact(service) < minimumRevision) return false;
            var query = lookup.findVirtual(ModelCoreService.class, "features", MethodType.methodType(Set.class));
            Set<?> available = (Set<?>) query.invokeExact(service);
            for (String id : features)
                if (available.stream().noneMatch(f -> f instanceof Enum<?> value && value.name().equals(id)))
                    return false;
            return true;
        } catch (NoSuchMethodException | IllegalAccessException missing) {
            return false;
        } catch (RuntimeException | Error cause) {
            throw cause;
        } catch (Throwable cause) {
            throw new IllegalStateException("ModelCore service probe failed", cause);
        }
    }
}

package lab.modelcore.api;

import java.util.*;
import org.bukkit.plugin.Plugin;

/**
 * A plugin's contribution to an operator-managed pack. Registration and mutation use the
 * Paper primary thread. Registration never publishes by itself. Request one combined build
 * after registering all sources, or let an operator run the pack build command.
 */
public interface ModelResources extends AutoCloseable {
    enum Kind { JAR, DIRECTORY }
    enum Phase { PENDING, VALIDATING, COMPILING, PUBLISHED, FAILED, RETIRED }

    /** Root relative to the owning JAR or to the owning plugin's data folder. */
    record Source(String namespace, Kind kind, String root, String version, Set<String> dependencies,
                  boolean replace) {
        public Source {
            Objects.requireNonNull(kind);
            checkNamespace(namespace);
            dependencies=Set.copyOf(dependencies);
            dependencies.forEach(Source::checkNamespace);
            if(dependencies.contains(namespace)) throw new IllegalArgumentException("Source depends on itself: "+namespace);
            if(root.isBlank() || root.length()>200 || root.contains("\\") || root.contains(":")
                    || Arrays.stream(root.split("/",-1)).anyMatch(s->s.isBlank() || s.equals(".") || s.equals("..")))
                throw new IllegalArgumentException("Expected a relative resource directory");
            if(version.isBlank() || version.length()>128) throw new IllegalArgumentException("Invalid resource version");
        }
        private static void checkNamespace(String name) {
            if(!name.matches("[a-z0-9_-]{1,32}") || name.contains("__") || name.endsWith("_"))
                throw new IllegalArgumentException("Invalid namespace: "+name);
        }
        public static Source jar(String namespace,String root,String version) {
            return new Source(namespace,Kind.JAR,root,version,Set.of(),false);
        }
        public static Source directory(String namespace,String root,String version) {
            return new Source(namespace,Kind.DIRECTORY,root,version,Set.of(),false);
        }
        public Source replacing() { return new Source(namespace,kind,root,version,dependencies,true); }
        public Source requires(String... names) { return new Source(namespace,kind,root,version,Set.of(names),replace); }
        public String key(String local) {
            if(!local.matches("[a-z0-9_.-]+") || local.contains("..") || local.endsWith(".")
                    || namespace.length()+2+local.length()>64)
                throw new IllegalArgumentException("Invalid or oversized model key "+namespace+":"+local);
            return namespace+":"+local;
        }
    }

    /** Active resource version is the published ZIP hash, independent of any player's receipt. */
    record State(Phase phase, String resourceVersion, Set<String> models, String diagnostic) {
        public State {
            models=Set.copyOf(models);
            Objects.requireNonNull(phase);
            Objects.requireNonNull(resourceVersion);
            Objects.requireNonNull(diagnostic);
        }
    }
    Plugin owner();
    Source source();
    State state();
    /** Coalesces requests across plugins before the next available conversion. */
    void requestBuild();
    /** Published UTF-8 JSON or YAML under scenes/ or materials/. */
    Optional<String> document(String path);
    /** Retire this registration only. A later pack build removes unreferenced assets. */
    @Override void close();
}

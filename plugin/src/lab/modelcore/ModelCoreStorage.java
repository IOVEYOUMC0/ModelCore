package lab.modelcore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import org.bukkit.plugin.Plugin;

/** Filesystem locations shared by startup, reload and the conversion pipeline. */
final class ModelCoreStorage {
    private ModelCoreStorage() {}

    static Path data(Plugin plugin) {
        return plugin.getDataFolder().toPath().toAbsolutePath().normalize();
    }

    static Path activeCatalog(Plugin plugin) {
        Path data = data(plugin);
        String output = plugin.getConfig().getString("converter.output-directory", "generated");
        if (plugin.getConfig().getBoolean("converter.enabled", false) && output != null && !output.isBlank()) {
            Path generated = resolve(data, output);
            if (generated != null && data.equals(generated.getParent()) && !Files.isSymbolicLink(generated)
                && Files.isRegularFile(generated.resolve("models.tsv"))) {
                return generated.resolve("models.tsv");
            }
        }
        return manualFolder(data).resolve("models.tsv");
    }

    /** Select one complete manual deployment. Never pair a new TSV with an old shader module. */
    static Path manualFolder(Path data) {
        var catalog=data.resolve("catalog");
        if(Files.isRegularFile(catalog.resolve("models.tsv"))) return catalog;
        if(Files.isRegularFile(data.resolve("models.tsv"))) return data;
        if(Files.isRegularFile(catalog.resolve("ModelCore-module.zip"))) return catalog;
        return Files.isRegularFile(data.resolve("ModelCore-module.zip")) || !Files.isDirectory(catalog)?data:catalog;
    }

    static void checkDirectory(Path data,Path directory) throws IOException {
        if(!directory.normalize().startsWith(data) || !directory.equals(directory.normalize()))
            throw new IOException("Invalid ModelCore directory "+directory);
        for(Path part=directory;!part.equals(data);part=part.getParent()) {
            if(!Files.exists(part,LinkOption.NOFOLLOW_LINKS)) continue;
            var attributes=Files.readAttributes(part,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther())
                throw new IOException("Expected a local directory, found "+part);
        }
    }

    static void directory(Path data,Path directory) throws IOException {
        checkDirectory(data,directory);
        Files.createDirectories(directory);
    }

    static Path published(Plugin plugin) {
        return resolve(data(plugin), plugin.getConfig().getString("converter.output-directory", "generated"));
    }

    static Path project(Plugin plugin) {
        return project(data(plugin),plugin.getConfig().getString("converter.project-root",""));
    }

    static Path project(Path data,String setting) {
        return setting.isBlank()?data:resolve(data,setting);
    }

    static Path cache(Plugin plugin) {
        return resolve(data(plugin),plugin.getConfig().getString("converter.cache-directory",".model-cache"));
    }

    static boolean separate(Path data,Path root,Path output,Path cache) {
        if(root==null || output==null || !data.equals(output.getParent()) || root.startsWith(output)) return false;
        if(cache!=null && (cache.startsWith(output) || output.startsWith(cache) || root.startsWith(cache))) return false;
        // A legacy project may have its own .model-cache alongside its inputs.
        // Keep that working without allowing publication over the source tree.
        Path project=data.resolve("project");
        if(output.equals(project) || cache!=null && cache.startsWith(project) && !root.equals(project)) return false;
        for(String name:new String[]{"settings","catalog","messages","blueprints","pack","models","fashion","templates",
                "config.yml","models.tsv","ModelCore-module.zip","templates.yml"}) {
            var reserved=data.resolve(name);
            if(output.equals(reserved) || cache!=null && cache.startsWith(reserved)) return false;
        }
        for(String source:new String[]{"blueprints","models","pack","fashion","templates","templates.yml"}) {
            Path input=root.resolve(source);
            if(input.startsWith(output) || output.startsWith(input)
                || cache!=null && (cache.startsWith(input) || input.startsWith(cache))) return false;
        }
        return true;
    }

    static Path resolve(Path base, String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            Path path = Path.of(raw.strip());
            path = path.isAbsolute() ? path : base.resolve(path);
            return path.toAbsolutePath().normalize();
        } catch (RuntimeException error) {
            return null;
        }
    }

    static boolean needsValidation(Plugin plugin) {
        Path folder = published(plugin);
        if (!plugin.getConfig().getBoolean("converter.enabled") || folder == null
                || !data(plugin).equals(folder.getParent())) return false;
        // An external pack manager still needs the validated motion tracks and capabilities.
        return Files.exists(folder.resolve("build.json")) || Files.exists(folder.resolve("models.tsv"));
    }

    static boolean defer(Path file) {
        try {
            return Files.isRegularFile(file) && Files.size(file) > 65536;
        } catch (java.io.IOException e) {
            return true;
        }
    }
}

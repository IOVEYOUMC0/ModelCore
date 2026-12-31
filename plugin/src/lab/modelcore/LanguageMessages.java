package lab.modelcore;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.plugin.Plugin;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Small CraftEngine-style translation store for plugin-facing messages.
 *
 * <p>Translations are keyed by dotted paths in {@code plugins/ModelCore/messages/*.yml}.
 * A reload atomically swaps the immutable map, so rendering threads never observe a
 * partially read file. Values support {@code <arg:name>} and {@code {name}} placeholders.
 * Missing keys fall back to the built-in Simplified Chinese file and finally to the key.
 */
final class LanguageMessages {
    private static final Pattern LOCALE = Pattern.compile("[a-z]{2,8}(?:_[a-z]{2,8})?");
    private static final Pattern ARG = Pattern.compile("(?:<arg:|\\{)([a-zA-Z0-9_.-]{1,64})(?:>|\\})");
    private final Plugin plugin;
    private volatile Bundle bundle = new Bundle("zh_cn", Map.of());

    /** Built-in fallback for command objects used before a runtime bundle exists. */
    static String builtin(String key) {
        Objects.requireNonNull(key, "key");
        try (InputStream input = LanguageMessages.class.getClassLoader().getResourceAsStream("messages/zh_cn.yml")) {
            if (input == null) return key;
            var values = read(new InputStreamReader(input, StandardCharsets.UTF_8));
            return values.getOrDefault(key, key);
        } catch (IOException | RuntimeException ignored) {
            return key;
        }
    }

    LanguageMessages(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    synchronized void reload() throws IOException {
        String locale = plugin.getConfig().getString("language.locale", "zh_cn");
        if (locale == null) locale = "zh_cn";
        locale = normalize(locale);
        String directory = plugin.getConfig().getString("language.directory", "messages");
        if (directory == null || directory.isBlank() || directory.contains("..")
                || Path.of(directory).isAbsolute() || directory.indexOf('\0') >= 0)
            throw new IOException("language.directory must be a relative directory");
        Path folder = plugin.getDataFolder().toPath().resolve(directory).normalize();
        if (!folder.startsWith(plugin.getDataFolder().toPath().normalize()))
            throw new IOException("language.directory leaves the plugin data folder");
        rejectSymlinkPath(plugin.getDataFolder().toPath().normalize(), folder);
        Files.createDirectories(folder);
        Path selected = folder.resolve(locale + ".yml");
        if (Files.isSymbolicLink(selected))
            throw new IOException("language file must not be a symbolic link");
        copyDefaultIfMissing(selected, locale);
        Map<String, String> result = new LinkedHashMap<>();
        // Always retain the bundled Chinese defaults as a safe fallback.
        result.putAll(readResource("messages/zh_cn.yml"));
        if (!locale.equals("zh_cn")) {
            String language = locale.split("_", 2)[0];
            if (!language.equals(locale)) result.putAll(readResource("messages/" + language + ".yml"));
            result.putAll(readResource("messages/" + locale + ".yml"));
        }
        if (Files.isRegularFile(selected, java.nio.file.LinkOption.NOFOLLOW_LINKS)) result.putAll(readFile(selected));
        bundle = new Bundle(locale, Map.copyOf(result));
    }

    String locale() { return bundle.locale(); }

    String get(String key, Object... arguments) {
        Objects.requireNonNull(key, "key");
        String value = bundle.values().getOrDefault(key, key);
        if (arguments == null || arguments.length == 0) return value;
        var values = new LinkedHashMap<String, Object>();
        for (int i = 0; i < arguments.length; i++) values.put(String.valueOf(i), arguments[i]);
        return format(value, values);
    }

    String get(String key, Map<String, ?> arguments) {
        Objects.requireNonNull(key, "key");
        return format(bundle.values().getOrDefault(key, key), arguments == null ? Map.of() : arguments);
    }

    static String format(String text, Map<String, ?> arguments) {
        Matcher matcher = ARG.matcher(text);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            Object value = arguments.get(matcher.group(1));
            matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? matcher.group() : String.valueOf(value)));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private void copyDefaultIfMissing(Path target, String locale) throws IOException {
        if (Files.exists(target)) return;
        String resource = "messages/" + locale + ".yml";
        try (InputStream input = plugin.getResource(resource)) {
            if (input != null) Files.copy(input, target);
        }
    }

    private static void rejectSymlinkPath(Path base, Path target) throws IOException {
        Path current = base;
        Path relative = base.relativize(target);
        for (Path part : relative) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current))
                throw new IOException("language.directory must not contain symbolic links");
        }
    }

    private Map<String, String> readResource(String name) throws IOException {
        try (InputStream input = plugin.getResource(name)) {
            return input == null ? Map.of() : read(new InputStreamReader(input, StandardCharsets.UTF_8));
        }
    }

    private static Map<String, String> readFile(Path path) throws IOException {
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            return read(reader);
        }
    }

    private static Map<String, String> read(java.io.Reader reader) throws IOException {
        Object document;
        try {
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(16);
            options.setCodePointLimit(1 << 20);
            document = new Yaml(new SafeConstructor(options)).load(reader);
        } catch (RuntimeException error) {
            throw new IOException("Invalid language YAML: " + error.getMessage(), error);
        }
        if (document == null) return Map.of();
        if (!(document instanceof Map<?, ?> root)) throw new IOException("Language YAML root must be a mapping");
        var values = new LinkedHashMap<String, String>();
        flatten(root, "", values);
        return values;
    }

    private static void flatten(Map<?, ?> source, String prefix, Map<String, String> target) throws IOException {
        for (var entry : source.entrySet()) {
            if (!(entry.getKey() instanceof String key) || key.isBlank())
                throw new IOException("Language keys must be non-empty strings");
            String path = prefix.isEmpty() ? key : prefix + "." + key;
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> nested) flatten(nested, path, target);
            else if (value instanceof String || value instanceof Number || value instanceof Boolean)
                target.put(path, String.valueOf(value));
            else throw new IOException("Language value must be scalar: " + path);
        }
    }

    private static String normalize(String raw) throws IOException {
        String value = raw.strip().toLowerCase(Locale.ROOT).replace('-', '_');
        if (!LOCALE.matcher(value).matches()) throw new IOException("language.locale must be like zh_cn or en");
        return value;
    }

    private record Bundle(String locale, Map<String, String> values) {}
}

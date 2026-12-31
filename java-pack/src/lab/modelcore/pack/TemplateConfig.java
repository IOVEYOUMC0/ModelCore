package lab.modelcore.pack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Safe, bounded YAML definitions shared by pack builds and the server template loader. */
public final class TemplateConfig {
    public record Model(String id, String animation, int width, int height, int size, int x, int y,
            double scale, double speed, boolean paused, boolean autoRotate, double yaw, double pitch,
            int background, boolean borderless, int border) {}
    public record Layer(String image, int x, int y, double scale) {}
    public record Definition(String id, Model model, List<Layer> background, List<Layer> foreground) {
        public Definition {
            background = List.copyOf(background);
            foreground = List.copyOf(foreground);
        }
    }

    private static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,48}");
    private static final Pattern IMAGE = Pattern.compile("[a-z0-9_-]+(?:/[a-z0-9_-]+)*");
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([a-zA-Z0-9_.-]{1,64})}");
    private static final List<Double> SPEEDS = List.of(.25, .5, .75, 1d, 1.5, 2d, 3d, 0d);
    private final Map<String, Object> definitions;

    private final Map<String,Object> directories;
    private final Map<String,Object> roles;
    private final Map<String,Map<String,Object>> inlineRoles;

    private TemplateConfig(Map<String,Object> definitions) throws IOException {
        this(definitions,Map.of(),Map.of());
    }
    private TemplateConfig(Map<String,Object> definitions,Map<String,Object> directories,
                           Map<String,Object> roles) throws IOException {
        this.directories=new LinkedHashMap<>(directories);
        this.roles=new LinkedHashMap<>(roles);
        this.definitions = Map.copyOf(definitions);
        for (String id : definitions.keySet()) validateId(id);
        var inline=new LinkedHashMap<String,Map<String,Object>>();
        for(String id:ids()) {
            var row=map(resolveRaw(id,new java.util.HashSet<>()),id);
            if(!row.containsKey("role")) continue;
            var model=resolve(id,Map.of()).model().id();
            var fields=new LinkedHashMap<String,Object>();
            for(String key:List.of("role","slots","actions","regions","parameters"))
                if(row.containsKey(key)) fields.put(key,row.get(key));
            inline.put(model,mergeMaps(inline.getOrDefault(model,Map.of()),fields));
        }
        this.inlineRoles=Map.copyOf(inline);
    }

    public static TemplateConfig load(Path file) throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return new TemplateConfig(Map.of());
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || Files.size(file) > (1L << 20)) throw new IOException("templates.yml must be a regular file up to 1 MiB");
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(16);
        options.setCodePointLimit(1 << 20);
        Object document;
        try (var reader = Files.newBufferedReader(file, java.nio.charset.StandardCharsets.UTF_8)) {
            document = new Yaml(new SafeConstructor(options)).load(reader);
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid templates.yml: " + invalid.getMessage(), invalid);
        }
        if (document == null) return new TemplateConfig(Map.of());
        Map<String, Object> root = map(document, "document");
        Map<String, Object> rows = map(root.getOrDefault("templates", Map.of()), "templates");
        if (rows.size() > 256) throw new IOException("At most 256 templates are allowed");
        var definitions = new LinkedHashMap<String, Object>();
        for (var entry : rows.entrySet()) {
            String id = entry.getKey();
            validateId(id);
            definitions.put(id, entry.getValue());
        }
        var defaults=map(root.getOrDefault("role-defaults",Map.of()),"role-defaults");
        var roles=map(root.getOrDefault("roles",Map.of()),"roles");
        if(defaults.size()>512 || roles.size()>1024) throw new IOException("Too many role mappings");
        for(String prefix:defaults.keySet()) if(!prefix.endsWith("/") || prefix.startsWith("/")
                || prefix.contains("..") || prefix.contains("\\"))
            throw new IOException("Expected a project-relative directory ending in /: "+prefix);
        return new TemplateConfig(definitions,defaults,roles);
    }

    /** Apply directory defaults from broadest to most specific, then the matching
     * preview template and finally the per-model override. No path is opened here. */
    public Map<String,Object> role(String model,String source) throws IOException {
        Map<String,Object> result=new LinkedHashMap<>();
        for(var prefix:directories.keySet().stream().filter(source::startsWith).sorted().toList())
            result=mergeMaps(result,map(directories.get(prefix),prefix));
        if(inlineRoles.containsKey(model)) result=mergeMaps(result,inlineRoles.get(model));
        if(roles.containsKey(model)) result=mergeMaps(result,map(roles.get(model),model));
        return result;
    }

    public List<String> ids() { return definitions.keySet().stream().sorted().toList(); }

    List<Definition> forPack() throws IOException {
        var result = new ArrayList<Definition>();
        for (String id : ids()) {
            result.add(resolve(id, Map.of()));
        }
        return List.copyOf(result);
    }

    public Definition resolve(String id, Map<String, String> variables) throws IOException {
        if (id == null || !definitions.containsKey(id)) throw new IOException("Unknown preview template");
        Map<String, Object> raw = map(resolveRaw(id, new java.util.HashSet<>()), id);
        validateVariableLocations(raw, "");
        var values = new HashMap<String, String>();
        Map<String, Object> defaults = map(raw.getOrDefault("variables", Map.of()), "variables");
        for (var entry : defaults.entrySet()) {
            if (!(entry.getValue() instanceof String || entry.getValue() instanceof Number
                    || entry.getValue() instanceof Boolean))
                throw new IOException("Template variable defaults must be scalar");
            values.put(entry.getKey(), String.valueOf(entry.getValue()));
        }
        if (variables != null) for (var entry : variables.entrySet()) {
            if (entry.getKey() == null || !entry.getKey().matches("[a-zA-Z0-9_.-]{1,64}")
                    || entry.getValue() == null || entry.getValue().length() > 128)
                throw new IOException("Invalid template variable");
            values.put(entry.getKey(), entry.getValue());
        }
        Object expanded = substitute(resolveRaw(id, new java.util.HashSet<>()), values);
        Map<String, Object> root = map(expanded, id);
        Map<String, Object> canvas = map(root.getOrDefault("canvas", Map.of()), "canvas");
        Map<String, Object> model = map(root.getOrDefault("model", Map.of()), "model");
        int width = integer(canvas, "width", 96), height = integer(canvas, "height", 88);
        String modelId = string(model.get("id"), "");
        if (modelId.isBlank()) throw new IOException("Template model.id is required");
        double speed = decimal(model, "speed", 1);
        if (!SPEEDS.contains(speed)) throw new IOException("speed must be .25, .5, .75, 1, 1.5, 2, 3 or 0");
        var settings = new Model(modelId, string(model.get("animation"), ""),
            width, height, integer(model, "size", 48), integer(model, "x", 0), integer(model, "y", 0),
            decimal(model, "scale", 1), speed, bool(model, "paused", false),
            bool(model, "auto-rotate", true), decimal(model, "yaw", 0), decimal(model, "pitch", 10),
            color(model, "background", -1), bool(model, "borderless", true), color(model, "border", 0x72628f));
        var backgrounds = layers(root.get("background"), "background");
        var foregrounds = layers(root.get("foreground"), "foreground");
        if (backgrounds.size() + foregrounds.size() > 32) throw new IOException("At most 32 image layers are allowed per template");
        return new Definition(id, settings, backgrounds, foregrounds);
    }

    private Object resolveRaw(String id, java.util.Set<String> visited) throws IOException {
        if (!visited.add(id)) throw new IOException("Template inheritance cycle at " + id);
        Map<String, Object> row = map(definitions.get(id), "template " + id);
        Object parentName = row.get("extends");
        Map<String, Object> result = new LinkedHashMap<>();
        if (parentName != null) {
            if (!(parentName instanceof String parent) || !definitions.containsKey(parent))
                throw new IOException("Unknown parent for template " + id);
            result.putAll(map(resolveRaw(parent, visited), "template " + parent));
        }
        for (var entry : row.entrySet()) {
            if (entry.getKey().equals("extends")) continue;
            Object previous = result.get(entry.getKey());
            if (previous instanceof Map<?, ?> left && entry.getValue() instanceof Map<?, ?> right) {
                result.put(entry.getKey(), mergeMaps(map(left, "template " + id),
                    map(right, "template " + id)));
            } else result.put(entry.getKey(), entry.getValue());
        }
        result.remove("extends");
        visited.remove(id);
        return result;
    }

    private static Map<String, Object> mergeMaps(Map<String, Object> left, Map<String, Object> right)
            throws IOException {
        var merged = new LinkedHashMap<String, Object>(left);
        for (var entry : right.entrySet()) {
            Object previous = merged.get(entry.getKey());
            if (previous instanceof Map<?, ?> oldMap && entry.getValue() instanceof Map<?, ?> newMap)
                merged.put(entry.getKey(), mergeMaps(map(oldMap, "template map"), map(newMap, "template map")));
            else merged.put(entry.getKey(), entry.getValue());
        }
        return merged;
    }

    private static Object substitute(Object value, Map<String, String> variables) throws IOException {
        if (value instanceof String string) {
            Matcher matcher = VARIABLE.matcher(string);
            var result = new StringBuffer();
            while (matcher.find()) {
                String replacement = variables.get(matcher.group(1));
                if (replacement == null) throw new IOException("Missing template variable " + matcher.group(1));
                matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
            }
            matcher.appendTail(result);
            if (result.indexOf("$" + "{") >= 0) throw new IOException("Invalid template variable expression");
            return result.toString();
        }
        if (value instanceof Map<?, ?> raw) {
            var result = new LinkedHashMap<String, Object>();
            for (var entry : raw.entrySet())
                result.put(String.valueOf(entry.getKey()), substitute(entry.getValue(), variables));
            return result;
        }
        if (value instanceof List<?> rows) {
            var result = new ArrayList<>();
            for (Object row : rows) result.add(substitute(row, variables));
            return result;
        }
        return value;
    }

    private static void validateVariableLocations(Object value, String path) throws IOException {
        if (value instanceof String text) {
            if (VARIABLE.matcher(text).find() && !path.startsWith("model."))
                throw new IOException("Template variables are only supported in model fields");
            return;
        }
        if (value instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) continue;
                String child = path.isEmpty() ? key : path + "." + key;
                validateVariableLocations(entry.getValue(), child);
            }
        } else if (value instanceof List<?> list) {
            for (Object item : list) validateVariableLocations(item, path);
        }
    }

    private static List<Layer> layers(Object value, String name) throws IOException {
        if (value == null) return List.of();
        if (!(value instanceof List<?> rows)) throw new IOException(name + " must be a list");
        var result = new ArrayList<Layer>();
        for (Object item : rows) {
            Map<String, Object> row = map(item, name + " layer");
            String image = string(row.get("image"), "");
            if (!IMAGE.matcher(image).matches()) throw new IOException("Invalid image ID in " + name);
            double scale = decimal(row, "scale", 1);
            if (!List.of(.5, .75, 1d, 1.25, 1.5, 1.75, 2d).contains(scale))
                throw new IOException("Image scale must be .5, .75, 1, 1.25, 1.5, 1.75 or 2");
            result.add(new Layer(image, integer(row, "x", 0), integer(row, "y", 0), scale));
        }
        return List.copyOf(result);
    }

    private static Map<String, Object> map(Object value, String name) throws IOException {
        if (!(value instanceof Map<?, ?> raw)) throw new IOException(name + " must be a mapping");
        var result = new LinkedHashMap<String, Object>();
        for (var entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) throw new IOException(name + " keys must be strings");
            result.put(key, entry.getValue());
        }
        return result;
    }

    private static void validateId(String id) throws IOException {
        if (!ID.matcher(id).matches()) throw new IOException("Invalid template ID: " + id);
    }

    private static String string(Object value, String fallback) throws IOException {
        if (value == null) return fallback;
        if (!(value instanceof String string) || string.length() > 128) throw new IOException("Expected a short string");
        return string;
    }

    private static int integer(Map<String, Object> row, String key, int fallback) throws IOException {
        Object value = row.get(key);
        if (value == null) return fallback;
        if (value instanceof Number number) {
            if (!Double.isFinite(number.doubleValue()) || number.doubleValue() != number.intValue())
                throw new IOException(key + " must be an integer");
            return number.intValue();
        }
        if (value instanceof String text) {
            try { return Integer.parseInt(text.strip()); }
            catch (NumberFormatException ignored) { }
        }
        throw new IOException(key + " must be an integer");
    }

    private static double decimal(Map<String, Object> row, String key, double fallback) throws IOException {
        Object value = row.get(key);
        if (value == null) return fallback;
        if (value instanceof Number number && Double.isFinite(number.doubleValue())) return number.doubleValue();
        if (value instanceof String text) {
            try {
                double parsed = Double.parseDouble(text.strip());
                if (Double.isFinite(parsed)) return parsed;
            } catch (NumberFormatException ignored) { }
        }
        throw new IOException(key + " must be finite");
    }

    private static boolean bool(Map<String, Object> row, String key, boolean fallback) throws IOException {
        Object value = row.get(key);
        if (value == null) return fallback;
        if (value instanceof Boolean result) return result;
        if (value instanceof String text) {
            if (text.equalsIgnoreCase("true")) return true;
            if (text.equalsIgnoreCase("false")) return false;
        }
        throw new IOException(key + " must be true or false");
    }

    private static int color(Map<String, Object> row, String key, int fallback) throws IOException {
        Object value = row.get(key);
        if (value == null) return fallback;
        if (value instanceof Number number) {
            double numberValue = number.doubleValue();
            if (!Double.isFinite(numberValue) || numberValue != Math.rint(numberValue)
                    || numberValue < 0 || numberValue > 0xffffff)
                throw new IOException(key + " must be an RGB colour or transparent");
            return (int) numberValue;
        }
        if (value instanceof String string) {
            String hex = string.startsWith("#") ? string.substring(1) : string;
            try {
                if (hex.length() == 6) return Integer.parseInt(hex, 16);
            } catch (NumberFormatException ignored) { }
        }
        if (value.equals("transparent")) return -1;
        throw new IOException(key + " must be an RGB colour or transparent");
    }
}

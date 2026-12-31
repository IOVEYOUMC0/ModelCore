package lab.modelcore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import lab.modelcore.render.motion.MotionSettings;
import lab.modelcore.render.packet.DeliveryPolicy;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.LoaderOptions;

/** Read a complete candidate before publishing any switch. Never consult Bukkit's merged
 * defaults to determine which layout an existing installation uses. */
record PluginSettings(RuntimeModules modules, Map<String,Object> values,RenderProfiles profiles) {
    private static final List<String> FILES=List.of("rendering","pack","craftengine");
    private static final Set<String> DECIMALS=Set.of("network.max-distance","network.max-vertical-distance",
        "network.hysteresis","api.max-culling-extent","native-motion.distance","native-motion.hysteresis",
        "native-motion.updates-per-second","native-motion.adaptive-error-mrad");

    PluginSettings { values=Map.copyOf(values); }

    static PluginSettings install(Path data) throws IOException {
        var root=RuntimeModules.mapping(data.resolve("config.yml"));
        if(split(root)) {
            ModelCoreStorage.directory(data,data.resolve("settings"));
            for(var name:FILES) {
                String resource="settings/"+name+".yml";
                var target=data.resolve(resource);
                if(Files.exists(target,LinkOption.NOFOLLOW_LINKS)) continue;
                try(var input=resource(resource)) { Files.copy(input,target); }
            }
        }
        var settings=read(data,root);
        if(split(root)) {
            ModelCoreStorage.directory(data,data.resolve("catalog"));
            var project=ModelCoreStorage.project(data,(String)settings.values.get("converter.project-root"));
            if(project.startsWith(data)) ModelCoreStorage.directory(data,project.resolve("blueprints"));
        }
        return settings;
    }

    static PluginSettings load(Path data) throws IOException {
        return read(data,RuntimeModules.mapping(data.resolve("config.yml")));
    }

    private static boolean split(Map<?,?> root) {
        if(!root.containsKey("layout-version") || Integer.valueOf(1).equals(root.get("layout-version"))) return false;
        if(!Integer.valueOf(2).equals(root.get("layout-version")))
            throw new IllegalArgumentException("Unsupported config.yml layout-version, expected 1 or 2");
        return true;
    }

    private static java.io.InputStream resource(String name) throws IOException {
        var input=PluginSettings.class.getClassLoader().getResourceAsStream(name);
        if(input==null) throw new IOException("Missing bundled "+name);
        return input;
    }

    private static Map<?,?> defaults(String name) throws IOException {
        try(var input=resource(name)) {
            return new Yaml(new SafeConstructor(new LoaderOptions())).load(input);
        }
    }

    private static PluginSettings read(Path data,Map<?,?> root) throws IOException {
        boolean split=split(root);
        RuntimeModules.parse(root);
        var schema=new LinkedHashMap<String,Object>();
        var values=new LinkedHashMap<String,Object>();
        var profiles=RenderProfiles.EMPTY;
        var main=defaults("config.yml");
        flatten(main,"",schema,null,true);
        if(split) {
            if(!(root.get("modules") instanceof Map<?,?> switches) || switches.isEmpty())
                throw new IllegalArgumentException("Expected modules in config.yml");
            ModelCoreStorage.checkDirectory(data,data.resolve("settings"));
            values.putAll(schema);
        }
        for(var name:FILES) {
            String file="settings/"+name+".yml";
            var expected=defaults(file);
            var section=new LinkedHashMap<String,Object>();
            flatten(expected,"",section,null,true);
            schema.putAll(section);
            if(!split) continue;
            var mapping=new LinkedHashMap<>(RuntimeModules.mapping(data.resolve(file)));
            if(name.equals("rendering") && mapping.containsKey("render-profiles"))
                profiles=RenderProfiles.read(mapping.remove("render-profiles"));
            if(!mapping.keySet().equals(expected.keySet()))
                throw new IllegalArgumentException(file+" must contain "+expected.keySet());
            values.putAll(section);
            flatten(mapping,"",values,section,true);
        }
        if(root.containsKey("render-profiles")) {
            var copy=new LinkedHashMap<>(root);
            profiles=RenderProfiles.read(copy.remove("render-profiles"));
            root=copy;
        }
        flatten(root,"",values,schema,split);
        var candidate=new YamlConfiguration();
        values.forEach(candidate::set);
        var modules=RuntimeModules.read(candidate);
        DeliveryPolicy.read(candidate);
        RenderPreferences.Settings.read(values);
        if(split) validate(data,candidate);
        else values.put("layout-version",1); // Mask the v2 default in JavaPlugin.getConfig().
        return new PluginSettings(modules,values,profiles);
    }

    private static void flatten(Map<?,?> input,String prefix,Map<String,Object> output,
                                Map<String,Object> schema,boolean strict) {
        for(var entry:input.entrySet()) {
            if(!(entry.getKey() instanceof String key) || key.isBlank() || key.contains("."))
                throw new IllegalArgumentException("Expected a nested YAML key under "+prefix);
            String path=prefix+key;
            var value=entry.getValue();
            if(schema==null) {
                if(value instanceof Map<?,?> child) flatten(child,path+".",output,null,true);
                else output.put(path,value);
                continue;
            }
            var sample=schema.get(path);
            if(sample==null) {
                if(schema.keySet().stream().noneMatch(k->k.startsWith(path+"."))) {
                    if(strict || path.startsWith("network.")) throw new IllegalArgumentException("Unknown setting "+path);
                    continue; // Existing single-file installations can have extra legacy fields.
                }
                if(!(value instanceof Map<?,?> child)) throw new IllegalArgumentException(path+" must be a mapping");
                flatten(child,path+".",output,schema,strict);
            } else {
                boolean valid=DECIMALS.contains(path)?value instanceof Number n && Double.isFinite(n.doubleValue())
                    :sample.getClass().isInstance(value);
                if(!valid && !strict && path.equals("converter.target") && value instanceof Number) {
                    value=value.toString();
                    valid=true;
                }
                if(!valid) throw new IllegalArgumentException("Invalid YAML type for "+path);
                output.put(path,value);
            }
        }
    }

    private static void validate(Path data,ConfigurationSection c) throws IOException {
        String transport=c.getString("display-transport","").strip().toLowerCase(Locale.ROOT);
        if(!Set.of("auto","packet","bukkit").contains(transport))
            throw new IllegalArgumentException("display-transport must be auto, packet or bukkit");
        String profile=c.getString("converter.profile","").strip().toLowerCase(Locale.ROOT).replace('_','-');
        if(!Set.of("mixed","native-only").contains(profile))
            throw new IllegalArgumentException("converter.profile must be mixed or native-only");
        var root=ModelCoreStorage.project(data,c.getString("converter.project-root",""));
        String cacheSetting=c.getString("converter.cache-directory","");
        var cache=ModelCoreStorage.resolve(data,cacheSetting);
        var output=ModelCoreStorage.resolve(data,c.getString("converter.output-directory",""));
        String language=c.getString("language.directory","");
        var messages=ModelCoreStorage.resolve(data,language);
        if(messages==null || Path.of(language).isAbsolute() || language.contains("..") || !messages.startsWith(data)
                || messages.equals(data) || !cacheSetting.isBlank() && cache==null
                || !ModelCoreStorage.separate(data,root,output,cache) || messages.startsWith(output)
                || output.startsWith(messages) || cache!=null && (cache.startsWith(messages) || messages.startsWith(cache)))
            throw new IllegalArgumentException("Invalid or overlapping converter and language directories");
        if(!root.equals(data) && (root.startsWith(messages) || messages.startsWith(root)
                || root.startsWith(data.resolve("settings")) || root.startsWith(data.resolve("catalog"))))
            throw new IllegalArgumentException("Keep the project separate from settings, messages and catalog");
        ModelCoreStorage.checkDirectory(data,output);
        ModelCoreStorage.checkDirectory(data,messages);
        if(root.startsWith(data)) ModelCoreStorage.checkDirectory(data,root);
        if(cache!=null && cache.startsWith(data)) ModelCoreStorage.checkDirectory(data,cache);
        for(String key:List.of("api.max-displays-per-plugin","api.max-displays-total","native-motion.max-entities-total"))
            if(c.getInt(key)<1) throw new IllegalArgumentException(key+" must be positive");
        if(c.getDouble("api.max-culling-extent")<0)
            throw new IllegalArgumentException("api.max-culling-extent must be non-negative");
        MotionSettings.read(c);
    }

    void apply(ConfigurationSection target) { values.forEach(target::set); }

    String pending(PluginSettings next) {
        var keys=new TreeSet<>(values.keySet());
        keys.addAll(next.values.keySet());
        for(var key:RuntimeModules.Key.values()) keys.remove(key.path);
        keys.remove("network.render-mode");
        keys.remove("network.player-render-mode");
        keys.removeIf(key->Objects.equals(values.get(key),next.values.get(key)));
        return String.join(", ",keys);
    }
}

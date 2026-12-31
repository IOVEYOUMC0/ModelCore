package lab.modelcore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import lab.modelcore.api.ModelCoreService.Feature;
import org.bukkit.configuration.ConfigurationSection;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** One validated switch set. No configuration access on the render or sampling paths. */
record RuntimeModules(Set<Key> enabled) {
    enum Key {
        PREVIEW("preview"), CATALOG("catalog"), WORLD("world-displays"), ITEMS("items"), TEMPLATES("templates"),
        API("api"), SYNC("animation-sync"), POINTS("bone-points"), MOUNTS("attachments"),
        CHANNELS("channel-mixing"), LOOKS("viewer-appearance"), SPRINGS("bone-springs"),
        CONVERTER("converter.enabled"), PROVIDER("craftengine.model-provider"),
        ELEMENTS("craftengine.furniture-elements"), SHADERS("craftengine.shader-workflow"),
        PACKETS("craftengine.packets");

        final String path;
        Key(String path) { this.path=path.contains(".")?path:"modules."+path; }
        boolean startupOnly() { return this==PROVIDER || this==ELEMENTS || this==SHADERS; }
    }

    static final RuntimeModules DEFAULTS=new RuntimeModules(EnumSet.complementOf(EnumSet.of(Key.CONVERTER)));

    RuntimeModules { enabled=Set.copyOf(enabled); }

    boolean on(Key key) { return enabled.contains(key); }
    void require(Key key) {
        if(!on(key)) throw new UnsupportedOperationException("ModelCore module disabled: "+key.path);
    }
    boolean sync() { return on(Key.API) && on(Key.SYNC) && !RuntimeThreads.REGIONS; }
    boolean supports(Feature feature) {
        return switch(feature) {
            case ISOLATED_PREVIEW -> on(Key.PREVIEW);
            case GUI_SLOT -> on(Key.PREVIEW) && on(Key.ITEMS);
            case MODEL_DISPLAY, ENTITY_ATTACHMENT, ENTITY_BINDING, ENTITY_REPLACEMENT, PERSISTENT_BINDING -> on(Key.WORLD);
            case ANIMATION_SYNC -> sync();
            case PART_INTERACTIONS -> on(Key.WORLD) && on(Key.API) && !RuntimeThreads.REGIONS;
            case MENU_PREVIEW -> on(Key.PREVIEW) && on(Key.API) && !RuntimeThreads.REGIONS;
            case MODEL_ROLES -> on(Key.TEMPLATES) && on(Key.API);
            case BONE_POINTS -> on(Key.POINTS);
            case DYNAMIC_ATTACHMENTS -> on(Key.MOUNTS);
            case CHANNEL_MASKS -> on(Key.CHANNELS);
            case VIEWER_APPEARANCE -> on(Key.LOOKS);
            case BONE_SPRINGS -> on(Key.SPRINGS);
            case HOSTED_MODELS -> on(Key.PROVIDER) || on(Key.ELEMENTS);
            default -> true;
        };
    }

    static RuntimeModules load(Path file) throws IOException {
        return parse(mapping(file));
    }

    static Map<?,?> mapping(Path file) throws IOException {
        // Do not use loadConfiguration(File). It logs parse errors and returns an empty
        // configuration, which could silently reactivate previously disabled services.
        if(!Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS) || Files.size(file)>1_048_576)
            throw new IOException("Expected a regular YAML file up to 1 MiB: "+file);
        var options=new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(32);
        options.setCodePointLimit(1_048_576);
        try(var reader=Files.newBufferedReader(file)) {
            Object root=new Yaml(new SafeConstructor(options)).load(reader);
            if(!(root instanceof Map<?,?> map) || map.isEmpty())
                throw new IOException("Expected a non-empty mapping in "+file);
            return map;
        } catch(org.yaml.snakeyaml.error.YAMLException invalid) {
            throw new IOException("Invalid "+file.getFileName()+": "+invalid.getMessage(),invalid);
        }
    }
    static RuntimeModules read(ConfigurationSection config) {
        var values=new java.util.HashMap<String,Object>();
        for(String section:java.util.List.of("modules","craftengine","converter")) {
            if(!config.contains(section)) continue;
            var group=config.getConfigurationSection(section);
            if(group==null) throw new IllegalArgumentException(section+" must be a YAML mapping");
            values.put(section,group.getValues(false));
        }
        return parse(values);
    }
    static RuntimeModules parse(Map<?,?> config) {
        for(var key:config.keySet()) if(key instanceof String path &&
            (path.startsWith("modules.") || path.startsWith("converter.") || path.startsWith("craftengine.")))
            throw new IllegalArgumentException("Use nested YAML for "+path);
        for(String section:java.util.List.of("modules","craftengine","converter"))
            if(config.containsKey(section) && !(config.get(section) instanceof Map))
                throw new IllegalArgumentException(section+" must be a YAML mapping");
        if(config.get("modules") instanceof Map<?,?> modules) for(Object child:modules.keySet()) {
            boolean known=false;
            for(var key:Key.values()) if(key.path.equals("modules."+child)) { known=true; break; }
            if(!known) throw new IllegalArgumentException("Unknown switch modules."+child);
        }
        var enabled=EnumSet.noneOf(Key.class);
        for(var key:Key.values()) {
            int dot=key.path.indexOf('.');
            var group=(Map<?,?>)config.get(key.path.substring(0,dot));
            String name=key.path.substring(dot+1);
            if(group==null || !group.containsKey(name)) {
                if(DEFAULTS.on(key)) enabled.add(key);
            } else {
                if(!(group.get(name) instanceof Boolean on))
                    throw new IllegalArgumentException(key.path+" must be true or false");
                if(on) enabled.add(key);
            }
        }
        return new RuntimeModules(enabled);
    }

    String changes(RuntimeModules next,boolean startupOnly) {
        var out=new StringJoiner(", ");
        for(var key:Key.values()) if((!startupOnly || key.startupOnly()) && on(key)!=next.on(key))
            out.add(key.path+"="+next.on(key));
        return out.toString();
    }
    String disabled() {
        var out=new StringJoiner(", ");
        for(var key:Key.values()) if(!on(key)) out.add(key.path);
        return out.length()==0?"—":out.toString();
    }
}

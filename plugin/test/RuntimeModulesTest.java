package lab.modelcore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import lab.modelcore.RuntimeModules.Key;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class RuntimeModulesTest {
    @TempDir Path dir;
    private RuntimeModules parse(String value) throws Exception {
        return RuntimeModules.load(Files.writeString(dir.resolve("config.yml"),value));
    }
    @Test void bundledAndLegacySwitchesHaveMatchingDefaults() throws Exception {
        var defaults=RuntimeModules.DEFAULTS;
        assertEquals(defaults,RuntimeModules.load(Path.of("plugin/src/config.yml")));
        assertEquals(defaults,RuntimeModules.read(new YamlConfiguration()));
        assertEquals(defaults,parse("display-transport: auto\n"));
        assertFalse(defaults.on(Key.CONVERTER));
        for(var key:Key.values()) {
            var yaml=new YamlConfiguration();
            yaml.set(key.path,!defaults.on(key));
            var next=parse(yaml.saveToString());
            assertEquals(next,RuntimeModules.read(yaml));
            assertEquals(key.path+"="+!defaults.on(key),defaults.changes(next,false));
            assertEquals(key==Key.SHADERS || key==Key.ELEMENTS || key==Key.PROVIDER,
                !defaults.changes(next,true).isEmpty());
        }
    }
    @Test void malformedReloadNeverSilentlyEnablesDisabledFeatures() {
        for(var value:List.of("", "# partial file", "modules: false", "modules: [", "modules:\n  item: false",
                "modules:\n  api: false\n  api: true", "modules:\n  api: null", "modules:\n  api: 'true'",
                "converter:\n  enabled: 1", "craftengine:\n  shader-workflow: disable", "craftengine: null",
                "modules.api: false", "modules:\n  api: false\nmodules:\n  items: true"))
            assertThrows(Exception.class,()->parse(value),value);
    }
}

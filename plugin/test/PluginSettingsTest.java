package lab.modelcore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import lab.modelcore.RuntimeModules.Key;
import lab.modelcore.render.packet.DeliveryPolicy;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class PluginSettingsTest {
    @TempDir Path data;
    private Path file(String name) { return data.resolve(name); }
    private PluginSettings install() throws IOException {
        Files.copy(Path.of("plugin/src/config.yml"),file("config.yml"));
        return PluginSettings.install(data);
    }
    @Test void renderPreferencesAreOptionalAndInvalidModesAreRejectedBeforeActivation() throws Exception {
        var initial=install();
        var path=file("settings/rendering.yml");
        String bundled=Files.readString(path);
        String legacy=bundled.replaceAll("(?m)^  (player-)?render-mode:.*\\R","");
        assertNotEquals(legacy,bundled);
        Files.writeString(path,legacy);
        assertEquals(initial,PluginSettings.load(data));
        Files.writeString(path,bundled.replace("render-mode: quality","render-mode: compatibility")
            .replace("player-render-mode: true","player-render-mode: false"));
        var config=PluginSettings.load(data);
        var policy=RenderPreferences.Settings.read(config.values());
        assertFalse(policy.allowPlayer());
        assertEquals(lab.modelcore.api.RenderPlan.Mode.COMPATIBILITY,policy.mode());
        assertEquals("",initial.pending(config));
        Files.writeString(path,bundled.replace("render-mode: quality","render-mode: autosense"));
        assertThrows(IllegalArgumentException.class,()->PluginSettings.load(data));
    }
    @Test void splitInstallKeepsRootOverridesAndNeverOverwritesCustomSettings() throws Exception {
        var original=install();
        assertEquals(RuntimeModules.DEFAULTS,original.modules());
        assertEquals(original,PluginSettings.load(data));
        assertTrue(Files.isDirectory(file("project/blueprints")));
        assertTrue(Files.isDirectory(file("catalog")));
        var pack=file("settings/pack.yml");
        var custom=Files.readString(pack).replace("jobs: 2","jobs: 4");
        Files.writeString(pack,custom);
        var config=file("config.yml");
        Files.writeString(config,Files.readString(config).replace("enabled: false","enabled: true\n  jobs: 3")
            +"\nnetwork:\n  max-distance: 50.5\ncraftengine:\n  packets: false\n");
        var next=PluginSettings.install(data);
        assertEquals(custom,Files.readString(pack));
        assertEquals("converter.jobs, network.max-distance",original.pending(next));
        assertTrue(next.modules().on(Key.CONVERTER));
        assertFalse(next.modules().on(Key.PACKETS));
        assertEquals("",original.modules().changes(next.modules(),true));
        var c=new YamlConfiguration();
        next.apply(c);
        assertEquals(3,c.getInt("converter.jobs"));
        assertEquals("project",c.getString("converter.project-root"));
        assertEquals("cache/models",c.getString("converter.cache-directory"));
        assertEquals(new DeliveryPolicy(2048,50.5,0,2),DeliveryPolicy.read(c));
        assertEquals(next.modules(),RuntimeModules.read(c));
        var ce=file("settings/craftengine.yml");
        Files.writeString(ce,Files.readString(ce).replace("model-provider: true","model-provider: false"));
        assertEquals("craftengine.model-provider=false",next.modules().changes(PluginSettings.load(data).modules(),true));
        Files.delete(ce);
        assertThrows(IOException.class,()->PluginSettings.load(data));
        assertFalse(Files.exists(ce));
        assertTrue(RuntimeModules.read(c).on(Key.PROVIDER));
    }

    @Test void legacyInstallDoesNotImportNewPathsOrCreateFiles() throws Exception {
        String existing="converter:\n  enabled: true\n  target: 26.3\nmodules:\n  items: false\nold-field: legacy\n";
        Files.writeString(file("config.yml"),existing);
        var settings=PluginSettings.install(data);
        assertFalse(Files.exists(file("settings")));
        assertFalse(Files.exists(file("project")));
        assertFalse(settings.modules().on(Key.ITEMS));
        assertTrue(settings.modules().on(Key.CONVERTER));
        assertFalse(settings.values().containsKey("converter.project-root"));
        assertEquals(existing,Files.readString(file("config.yml")));
        assertEquals(settings,PluginSettings.load(data));
    }

    @Test void profilesAreOptionalAndValidatedAsOneConfiguration() throws Exception {
        var original=install();
        var rendering=file("settings/rendering.yml");
        String yaml=Files.readString(rendering)+"\nrender-profiles:\n";
        Files.writeString(rendering,yaml+"  short: {models: [post_fox], max-distance: 8.5}\n");
        var selected=PluginSettings.load(data);
        assertEquals(8.5,selected.profiles().resolve(DeliveryPolicy.DEFAULT,"post_fox.native","").distance());
        assertEquals("",original.pending(selected));
        for(var row:List.of("x: {hysteresis: -1}","x: {max-distance: .nan}","x: {max-distance: '4'}",
                "x: {max-vertical-distance: 4097}","x: {radius: 2}","x: {models: abc}",
                "x: {models: [a]}\n  y: {models: [a]}")) {
            Files.writeString(rendering,yaml+"  "+row+"\n");
            assertThrows(IllegalArgumentException.class,()->PluginSettings.load(data),row);
        }
    }

    @Test void invalidFilesCannotPartiallyChangeModulesOrPublishOverInputs() throws Exception {
        var previous=install();
        var config=file("config.yml");
        var clean=Files.readString(config);
        for(String text:List.of("layout-version: 3\n","layout-version: 2\n","modules: false\n",
                clean+"\nnetwork:\n  bundle-size: 1.5\n",clean+"\nnetwork:\n  max-distance: .nan\n",
                clean+"\nnetwork:\n  max-distance: 7\n  max-distance: 8\n",
                clean+"\nnetwork:\n  bundle: 128\n",clean+"\napi: false\n",clean+"\nnetwork: {max-distance: '4'}\n",
                clean+"\nnative-motion:\n  distance: 4\n  hysteresis: 1\n",
                clean.replace("directory: messages","directory: generated/text"))) {
            Files.writeString(config,text);
            assertThrows(Exception.class,()->PluginSettings.load(data),text);
        }
        Files.writeString(config,clean);
        var pack=file("settings/pack.yml");
        var valid=Files.readString(pack);
        for(String folder:List.of("catalog","settings","messages","project","blueprints","cache","../external","nested/dir")) {
            Files.writeString(pack,valid.replace("output-directory: generated","output-directory: "+folder));
            assertThrows(IllegalArgumentException.class,()->PluginSettings.load(data),folder);
        }
        Files.writeString(pack,valid+"\nmodules:\n  world-displays: false");
        assertThrows(IllegalArgumentException.class,()->PluginSettings.load(data));
        Files.writeString(pack,valid);
        assertEquals(previous,PluginSettings.load(data));
    }
    @Test void manualCatalogAndShaderModuleMustShareOneFolder() throws Exception {
        assertEquals(data,ModelCoreStorage.manualFolder(data));
        install();
        var old=Files.createFile(file("models.tsv"));
        Files.createFile(file("ModelCore-module.zip"));
        Files.createFile(file("catalog/ModelCore-module.zip"));
        assertEquals(data,ModelCoreStorage.manualFolder(data));
        Files.createFile(file("catalog/models.tsv"));
        Files.delete(file("catalog/ModelCore-module.zip"));
        assertEquals(file("catalog"),ModelCoreStorage.manualFolder(data));
        assertTrue(Files.exists(old));
    }

    @Test void aRedirectedStagingOrPublishedDirectoryCannotBeSwappedOrCleaned() throws Exception {
        try(var fs=com.google.common.jimfs.Jimfs.newFileSystem(com.google.common.jimfs.Configuration.unix())) {
            var data=Files.createDirectory(fs.getPath("/project"));
            var target=Files.createDirectory(fs.getPath("/original"));
            var sentinel=Files.writeString(target.resolve("models.tsv"),"keep");
            Files.writeString(target.resolve(ArtifactStore.PACK),"keep");
            var redirect=Files.createSymbolicLink(data.resolve("redirect"),target);
            var stage=Files.createDirectory(data.resolve("stage"));
            Files.writeString(stage.resolve("a"),"keep");
            assertThrows(IOException.class,()->ArtifactStore.install(stage,redirect,()->fail("unexpected publication")));
            assertThrows(IOException.class,()->ArtifactStore.install(redirect,data.resolve("published"),()->fail("unexpected publication")));
            Files.createSymbolicLink(stage.resolve("b"),target);
            ArtifactStore.deleteTree(stage,data);
            assertTrue(Files.isRegularFile(stage.resolve("a")));
            assertEquals("keep",Files.readString(sentinel));
        }
    }
}

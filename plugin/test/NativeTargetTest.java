package lab.modelcore;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.List;
import lab.modelcore.pack.PackBuilder;
import lab.modelcore.pack.PackTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.checks.TestWorkspace.V3;
import static org.junit.jupiter.api.Assertions.*;

class NativeTargetTest {
    @TempDir Path root;

    @Test void packagedApiAndPluginUseTheSelectedBaseline() throws Exception {
        boolean java21="1.21.11".equals(System.getProperty("modelcore.paperBaseline"));
        try(var jar=new java.util.jar.JarFile(System.getProperty("modelcore.jar"))) {
            for(String path:List.of("lab/modelcore/ModelCore.class","lab/modelcore/api/NativeSampler.class")) {
                try(var bytes=new java.io.DataInputStream(jar.getInputStream(jar.getJarEntry(path)))) {
                    assertEquals(0xcafebabe,bytes.readInt());
                    bytes.readUnsignedShort();
                    assertEquals(java21?65:69,bytes.readUnsignedShort(),path);
                }
            }
            try(var bytes=jar.getInputStream(jar.getJarEntry("plugin.yml"))) {
                var descriptor=new String(bytes.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                assertTrue(descriptor.lines().anyMatch(line->line.equals(java21?"api-version: '1.21.5'":"api-version: '26.1'")));
                var yaml=new org.bukkit.configuration.file.YamlConfiguration();
                yaml.options().pathSeparator('/');
                yaml.loadFromString(descriptor);
                assertTrue(yaml.getBoolean("permissions/"+ModelCorePermissions.ITEM+"/default"));
                for(String node:List.of(ModelCorePermissions.ITEM_GET,ModelCorePermissions.ITEM_GIVE))
                    assertEquals("op",yaml.getString("permissions/"+node+"/default"));
            }
            if(java21) assertEquals("mojang",jar.getManifest().getMainAttributes().getValue("paperweight-mappings-namespace"));
        }
    }

    @Test void serverMustMatchTheConfiguredTargetAndLoadedArchive() throws Exception {
        var models=Files.createDirectory(root.resolve("models"));
        Files.copy(V3.resolve("examples/manta.bbmodel"),models.resolve("one.bbmodel"));
        Files.writeString(models.resolve("one.ui.json"),"""
                {"backend":"native","native_motion":true,"animation":"idle"}
                """);
        for(var release:PackTarget.values()) {
            String name=release.client();
            var target=ConverterService.target(name,name);
            var wrong=target==PackTarget.MC_26_3?PackTarget.MC_26_2:PackTarget.MC_26_3;
            assertThrows(IllegalArgumentException.class,()->ConverterService.target(name,wrong.client()));
            Path output=root.resolve(name);
            PackBuilder.build(root,output,new PackBuilder.Options(1,900,Duration.ofMinutes(1),256L<<20,
                    root.resolve("cache"),PackBuilder.Profile.NATIVE_ONLY,target),null);
            assertThrows(IOException.class,()->ArtifactStore.validate(output,wrong));
            var build=ArtifactStore.validate(output,target);
            assertEquals(name,build.module().client());
            assertTrue(build.module().nativeOnly());
            var assets=lab.modelcore.composer.Module.class.getDeclaredField("assets");
            assets.setAccessible(true);
            assertTrue(((java.util.Map<?,?>)assets.get(build.module())).isEmpty(),
                    "a validated Native-only build must not retain decoded ZIP payloads");
            var service=new ModelCoreServiceImpl(build,null,null,null);
            assertTrue(service.shaderModule().isEmpty());
            var renderer=lab.modelcore.api.ModelDisplay.Renderer.NATIVE;
            assertEquals("one",service.worldModel("ONE",renderer).orElseThrow().id());
            assertTrue(service.worldModel("one",lab.modelcore.api.ModelDisplay.Renderer.RAY).isEmpty());
            assertTrue(service.worldModel("one",lab.modelcore.api.ModelDisplay.Renderer.MESH).isEmpty());
            var sampler=service.nativeSampler("one").orElseThrow();
            service.close();
            assertEquals(name.startsWith("1.21.")?"fixed":"none",sampler.itemDisplayContext());
            assertEquals(10,sampler.parts().size());
        }
        assertThrows(IllegalArgumentException.class,()->ConverterService.target("1.21.4","1.21.4"));
    }
}

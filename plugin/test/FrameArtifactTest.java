package lab.modelcore;

import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.zip.ZipFile;
import lab.modelcore.api.ModelImage;
import lab.modelcore.composer.Json;
import lab.modelcore.pack.NativeFrames;
import lab.modelcore.pack.PackBuilder;
import net.kyori.adventure.text.ObjectComponent;
import net.kyori.adventure.text.object.SpriteObjectContents;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.checks.TestWorkspace.V3;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class FrameArtifactTest {
    @TempDir Path root;
    private Path prepare(String file) throws Exception {
        Files.createDirectory(root.resolve("examples"));
        Files.copy(V3.resolve(file),root.resolve(file));
        return Files.createDirectory(root.resolve("pack")).resolve("gallery.json");
    }
    private ArtifactStore.Build build(String name) throws Exception {
        var dir=root.resolve(name);
        PackBuilder.build(root,dir,new PackBuilder.Options(1,900,Duration.ofMinutes(1),256L<<20,root.resolve("cache")),null);
        return ArtifactStore.validate(dir);
    }
    @Test void hotReloadIdentityIncludesFrameModeAndIndexedAssets() throws Exception {
        String file="examples/manta.bbmodel";
        var source=prepare(file);
        var options=map("file",file,"id","fish","name","Fish","animation","idle",
            "backend","native","native_motion",true,"native_frames",10);
        Files.writeString(source,json(List.of(options)));
        var slow=build("slow");
        var frames=slow.frames().get("fish");
        assertEquals(10,frames.fps());
        assertEquals(20,frames.frameCount(0));
        assertTrue(slow.details().get("fish").capabilities().contains("native_frames"));
        var hot=build("hot");
        assertEquals(slow.rigVersions(),hot.rigVersions());
        assertTrue(slow.sameArtifacts(hot));
        try(var zip=new ZipFile(root.resolve("slow").resolve(PackBuilder.MODULE).toFile())) {
            assertNotNull(zip.getEntry("assets/modelcore/items/"+NativeFrames.path("fish",0)+".json"));
        }
        options.put("native_frames",20);
        Files.writeString(source,json(List.of(options)));
        var fast=build("fast");
        assertNotEquals(slow.rigVersions(),fast.rigVersions());
        assertFalse(slow.sameArtifacts(fast));
        assertEquals(40,fast.frames().get("fish").frameCount(0));
        options.remove("native_frames");
        Files.writeString(source,json(List.of(options)));
        var normal=build("normal");
        assertTrue(normal.frames().isEmpty());
        assertNotEquals(normal.rigVersions(),fast.rigVersions());

        // A changed server track can leave both resource ZIPs byte-identical.
        Path report=root.resolve("normal").resolve(PackBuilder.REPORT);
        var models=list(Json.parse(Files.readString(report)));
        var tracks=rows(sub(obj(models.getFirst()),"native_motion"),"tracks");
        byte[] data=Base64.getDecoder().decode((String) tracks.getFirst());
        var buffer=java.nio.ByteBuffer.wrap(data);
        buffer.putFloat(8,buffer.getFloat(8)+.001f);
        tracks.set(0,Base64.getEncoder().encodeToString(data));
        Files.writeString(report,Json.write(models));
        Path receipt=report.resolveSibling(PackBuilder.RECEIPT);
        var hashes=obj(Json.parse(Files.readString(receipt)));
        hashes.put(PackBuilder.REPORT,ArtifactStore.hash(report,"SHA-256"));
        Files.writeString(receipt,Json.write(hashes));
        var changed=ArtifactStore.validate(report.getParent());
        assertEquals(normal.pack(),changed.pack());
        assertNotEquals(normal.rigVersions(),changed.rigVersions());
        assertFalse(normal.sameArtifacts(changed));
    }

    @Test void identicalRayModelsCanResolveBothPreviewAndCraftEngineSprites() throws Exception {
        String file="examples/lantern.bbmodel";
        var source=prepare(file);
        Files.writeString(source,json(List.of(
            map("file",file,"id","a","name","A","animation","idle"),
            map("file",file,"id","b","name","B","animation","idle"))));
        var build=build("images");
        var api=new ModelCoreServiceImpl(build,null,null,null);
        assertEquals(2,api.modelsWith("text_image").size());
        assertEquals(2,api.modelsWith("model_tooltip").size());
        var options=lab.modelcore.api.ModelPreviewOptions.builder("a").build();
        var fallback=net.kyori.adventure.text.Component.text("static");
        var version=api.resourceVersion().orElseThrow();
        for (var target:lab.modelcore.pack.PackTarget.values()) {
            var result=api.tooltip(options,target.client(),version,fallback);
            if (target.client().equals("26.3")) assertTrue(result.rendered());
            else assertEquals(lab.modelcore.api.ModelTooltip.Status.UNSUPPORTED_CLIENT,result.status());
        }
        assertEquals(lab.modelcore.api.ModelTooltip.Status.PACK_NOT_LOADED,
            api.tooltip(options,"26.3","expired",fallback).status());
        for(String id:List.of("a","b")) assertEquals("modelcore:item/"+id+".png",api.image(id).orElseThrow().file());
        for(String name:List.of(PackBuilder.PACK,PackBuilder.MODULE)) {
            try(var zip=new ZipFile(root.resolve("images").resolve(name).toFile())) {
                for(int i=0;i<2;i++) {
                    var model=build.catalog().get(i);
                    var image=new ModelImage(ApiBridge.info(model));
                    var component=(ObjectComponent)image.component();
                    var sprite=((SpriteObjectContents)component.contents()).sprite();
                    assertEquals(model.sprite(),sprite);
                    assertEquals("modelcore:item/"+model.id()+".png",image.file());
                    assertTrue(image.craftEngineDefinition().contains("file: "+image.file()));
                    var entry=zip.getEntry("assets/"+sprite.namespace()+"/textures/"+sprite.value()+".png");
                    assertNotNull(entry);
                    assertEquals(zip.getEntry("assets/modelcore/textures/item/a.png").getCrc(),entry.getCrc());
                }
            }
        }
    }
}

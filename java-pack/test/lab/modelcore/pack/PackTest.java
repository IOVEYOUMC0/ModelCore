package lab.modelcore.pack;

import lab.modelcore.composer.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipFile;

import static lab.modelcore.compiler.Data.*;

public final class PackTest {
    public static void main(String[] args) throws Exception {
        try(var workspace=new lab.modelcore.checks.TestWorkspace("java-pack-test-")) {
            check(workspace.path());
        }
    }
    private static void check(Path work) throws Exception {
        Path project=lab.modelcore.checks.TestWorkspace.v3Project(work);
        Path cache=work.resolve("cache");
        var options=new PackBuilder.Options(2,900,Duration.ofSeconds(90),256L<<20,cache);
        var cold=PackBuilder.build(project,work.resolve("cold"),options,null);
        var warm=PackBuilder.build(project,work.resolve("warm"),
            new PackBuilder.Options(1,900,Duration.ofSeconds(90),256L<<20,cache),null);
        require(Files.mismatch(work.resolve("cold/build.json"),work.resolve("warm/build.json"))==-1,"receipt changed");
        require(cold.models().size()==3 && cold.outfits()==2 && cold.cacheHits()==0,"cold build");
        require(warm.cacheHits()==3,"warm cache");
        for(String name:PackBuilder.ARTIFACTS)
            require(Arrays.equals(Files.readAllBytes(work.resolve("cold").resolve(name)),
                    Files.readAllBytes(work.resolve("warm").resolve(name))),"cache equivalence "+name);
        try { PackBuilder.verify(work.resolve("cold")); } catch(RuntimeException error) { throw new AssertionError(error); }
        Path missingReceipt=work.resolve("missing-receipt");
        Files.createDirectories(missingReceipt);
        for(String name:List.of(PackBuilder.PACK,PackBuilder.CATALOG,PackBuilder.REPORT,PackBuilder.MODULE))
            Files.copy(work.resolve("cold").resolve(name),missingReceipt.resolve(name));
        try { PackBuilder.verify(missingReceipt); throw new AssertionError("missing receipt accepted"); }
        catch(Exception expected) { }
        Path staleReceipt=work.resolve("stale-receipt");
        Files.createDirectories(staleReceipt);
        try(var stream=Files.list(work.resolve("cold"))) {
            for(Path file:stream.toList()) Files.copy(file,staleReceipt.resolve(file.getFileName()),StandardCopyOption.REPLACE_EXISTING);
        }
        Files.writeString(staleReceipt.resolve(PackBuilder.CATALOG),"# stale\n",StandardOpenOption.APPEND);
        try { PackBuilder.verify(staleReceipt); throw new AssertionError("stale receipt accepted"); }
        catch(Exception expected) { }
        Path unexpected=work.resolve("unexpected-file");
        Files.createDirectories(unexpected);
        try(var stream=Files.list(work.resolve("cold"))) {
            for(Path file:stream.toList()) Files.copy(file,unexpected.resolve(file.getFileName()),StandardCopyOption.REPLACE_EXISTING);
        }
        Files.writeString(unexpected.resolve("debug.log"),"unexpected");
        try { PackBuilder.verify(unexpected); throw new AssertionError("unexpected file accepted"); }
        catch(Exception expected) { }
        try (ZipFile file=new ZipFile(work.resolve("cold").resolve(PackBuilder.PACK).toFile())) {
            require(file.getEntry("assets/modelcore/modelcore.json")!=null,"manifest");
            require(file.getEntry("assets/minecraft/shaders/core/item.vsh")!=null,"composed shader");
        }
        var expired=new PackBuilder.Options(1,900,Duration.ofNanos(1),64L<<20,null);
        try {
            PackBuilder.build(project,work.resolve("expired"),expired,null);
            throw new AssertionError("expired build accepted");
        } catch(CancellationException expected) { }
        Path incremental=work.resolve("incremental-project");
        Files.createDirectories(incremental.resolve("pack"));
        Files.createDirectories(incremental.resolve("examples"));
        Files.copy(project.resolve("examples/lantern.bbmodel"),incremental.resolve("examples/a.bbmodel"));
        Files.copy(project.resolve("examples/lantern.bbmodel"),incremental.resolve("examples/b.bbmodel"));
        Files.writeString(incremental.resolve("pack/gallery.json"),
                "[{\"file\":\"examples/a.bbmodel\",\"id\":\"a\",\"name\":\"A\",\"animation\":\"idle\"},"
                        +"{\"file\":\"examples/b.bbmodel\",\"id\":\"b\",\"name\":\"B\",\"animation\":\"idle\"}]",
                StandardCharsets.UTF_8);
        var incrementalOptions=new PackBuilder.Options(2,900,Duration.ofSeconds(90),256L<<20,
                work.resolve("incremental-cache"));
        PackBuilder.build(incremental,work.resolve("incremental-first"),incrementalOptions,null);
        Path incrementalPack=work.resolve("incremental-first").resolve(PackBuilder.PACK);
        try (ZipFile file=new ZipFile(incrementalPack.toFile())) {
            require(file.getEntry("assets/modelcore/textures/item/a.png")!=null,"dedup canonical texture");
            var sprite=file.getEntry("assets/modelcore/textures/item/b.png");
            require(sprite!=null && sprite.getCrc()==file.getEntry("assets/modelcore/textures/item/a.png").getCrc(),
                    "GUI sprites must resolve directly even when item references share the canonical texture");
            var bModel=obj(Json.parse(new String(file.getInputStream(
                    file.getEntry("assets/modelcore/models/item/b.json")).readAllBytes(),StandardCharsets.UTF_8)));
            require("modelcore:item/a".equals(sub(bModel,"textures").get("d")),"dedup texture reference");
        }
        PackBuilder.verify(work.resolve("incremental-first"));
        Files.writeString(incremental.resolve("examples/a.bbmodel"),"\n",StandardOpenOption.APPEND);
        var changed=PackBuilder.build(incremental,work.resolve("incremental-second"),incrementalOptions,null);
        require(changed.cacheHits()==1,"only the changed model must be rebuilt");
        Path nativeProject=work.resolve("native-project");
        Files.createDirectories(nativeProject.resolve("pack"));
        Files.createDirectories(nativeProject.resolve("examples"));
        Files.copy(project.resolve("examples/lantern.bbmodel"),nativeProject.resolve("examples/lantern.bbmodel"));
        Files.writeString(nativeProject.resolve("pack/gallery.json"),
                "[{\"file\":\"examples/lantern.bbmodel\",\"id\":\"lantern\",\"name\":\"Lantern\",\"animation\":\"static\",\"backend\":\"native\"}]",
                StandardCharsets.UTF_8);
        var nativeResult=PackBuilder.buildNativeOnly(nativeProject,work.resolve("native.zip"),options,null);
        require(nativeResult.models().equals(List.of("lantern")),"native selection");
        try(ZipFile file=new ZipFile(work.resolve("native.zip").toFile())) {
            require(file.getEntry("assets/modelcore/textures/item/lantern.png")!=null,"native sprite");
            require(file.getEntry("assets/minecraft/shaders/core/item.vsh")==null,"native must not ship core shaders");
            var model=obj(Json.parse(new String(file.getInputStream(
                    file.getEntry("assets/modelcore/models/item/lantern.json")).readAllBytes(),StandardCharsets.UTF_8)));
            require(rows(model,"elements").size()==38,"native vanilla elements");
        }
        var nativeFull=PackBuilder.build(nativeProject,work.resolve("native-full-directory"),options,null);
        require(nativeFull.models().equals(List.of("lantern")),"native full build");
        var nativeRows=list(Json.parse(Files.readString(work.resolve("native-full-directory").resolve(
                PackBuilder.REPORT))));
        require("native".equals(obj(nativeRows.getFirst()).get("backend")),"native report");
        Files.writeString(nativeProject.resolve("pack/gallery.json"),
                "[{\"file\":\"examples/lantern.bbmodel\",\"id\":\"lantern\",\"name\":\"Lantern\",\"animation\":\"static\",\"backend\":\"mesh\"}]",
                StandardCharsets.UTF_8);
        var mesh=PackBuilder.build(nativeProject,work.resolve("mesh-directory"),options,null);
        require(mesh.models().equals(List.of("lantern")),"mesh full build");
        var meshRow=obj(((List<?>)Json.parse(Files.readString(work.resolve("mesh-directory").resolve(
                PackBuilder.REPORT)))).getFirst());
        require("mesh".equals(meshRow.get("backend")) && get(meshRow,"raster_faces",0)>0,"mesh report");
        try(ZipFile file=new ZipFile(work.resolve("mesh-directory").resolve(PackBuilder.PACK).toFile())) {
            var module=obj(Json.parse(new String(file.getInputStream(
                    file.getEntry("assets/modelcore/modelcore.json")).readAllBytes(),StandardCharsets.UTF_8)));
            require(Boolean.TRUE.equals(module.get("mesh")),"mesh module declaration");
        }
        System.out.println("Java pack: cold/warm deterministic, incremental cache, timeout and Native/Mesh checks passed");
    }
}

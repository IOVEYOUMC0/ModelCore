package lab.modelcore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import lab.modelcore.api.ModelDetails.Bounds;
import lab.modelcore.composer.Json;
import lab.modelcore.pack.PackBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.checks.TestWorkspace.V3;
import static org.junit.jupiter.api.Assertions.*;

class ModelAnalysisTest {
    @TempDir Path root;

    private Path build(String settings) throws IOException {
        var models = Files.createDirectory(root.resolve("models"));
        Files.copy(V3.resolve("examples/manta.bbmodel"), models.resolve("one.bbmodel"));
        Files.writeString(models.resolve("one.ui.json"), settings);
        Path dir = root.resolve("artifacts");
        PackBuilder.build(root, dir, new PackBuilder.Options(1, 900, Duration.ofMinutes(1),
            256L << 20, root.resolve("cache")), null);
        return dir;
    }

    @Test void pageOwnershipSurvivesDualOutputAndStandaloneChecks() throws Exception {
        var models=Files.createDirectory(root.resolve("models"));
        Files.copy(V3.resolve("examples/manta.bbmodel"),models.resolve("one.bbmodel"));
        Files.writeString(models.resolve("one.ui.json"),"""
            {"native_variant":"motion","clip_page_size":1}
            """);
        Files.writeString(models.resolve("one.animation.json"),"""
            {"animations":{"first":{"animation_length":1,"bones":{"body":{"position":[0,1,0]}}},
                "second":{"animation_length":1,"bones":{"body":{"position":[0,2,0]}}}}}
            """);
        var options=new PackBuilder.Options(1,900,Duration.ofMinutes(1),256L<<20,root.resolve("cache"));
        var output=root.resolve("artifacts");
        PackBuilder.build(root,output,options,null);
        var service=new ModelCoreServiceImpl(ArtifactStore.validate(output),null,null,null);
        var ray=service.actions("one");
        var nativePages=service.actions("one.native");
        assertEquals(List.of("one","one.p2"),ray.stream().map(a->a.modelId()).toList());
        assertEquals(List.of("one.native","one.p2.native"),nativePages.stream().map(a->a.modelId()).toList());
        assertEquals(List.of("first","second"),ray.stream().map(a->a.clip().name()).toList());
        assertTrue(ray.stream().allMatch(a->a.clip().index()==0));
        assertEquals(1,service.actions("one.p2").size());
        var stats=service.inspect("one.p2").orElseThrow().imports().orElseThrow();
        assertEquals(2,stats.sourceClips());
        assertEquals(2,stats.bound());
        assertEquals(1,stats.bindingRate().orElseThrow());
        assertFalse(service.supportsFolia());
        var preview=root.resolve("check");
        PackBuilder.build(root,preview,options,null,null,"one.p2",false);
        ArtifactStore.validate(preview,options.target(),new lab.modelcore.compiler.Budget(Duration.ofMinutes(1),256L<<20),true);
        assertThrows(IOException.class,()->ArtifactStore.validate(preview));
    }

    @Test void dualBackendSnapshotsRetainBoundsAndCountsAcrossReload() throws Exception {
        var dir = build("""
            {"animation":"idle","native_variant":"motion"}
            """);
        var build = ArtifactStore.validate(dir);
        Files.move(dir, root.resolve("unavailable"));
        var api = new ModelCoreServiceImpl(build, null, null, null);
        var ray = api.inspect(" ONE ").orElseThrow();
        var rig = api.inspect("one.native").orElseThrow();
        assertSame(api.model("one").orElseThrow(), ray.model());
        assertSame(api.details("one").orElseThrow(), ray.details());
        assertEquals("models/one.bbmodel", ray.sourceFile());
        assertEquals(ray.sourceFile(), rig.sourceFile());
        assertEquals("ray", ray.details().backend());
        assertEquals("native", rig.details().backend());
        assertEquals(34, ray.cubes());
        assertEquals(ray.cubes(), rig.cubes());
        assertEquals(0, ray.triangles());
        assertEquals(rig.cubes(), rig.primitives());
        assertEquals(ray.bones(), rig.bones());
        assertTrue(ray.textureWidth() > 0 && ray.textureHeight() > 0);
        assertTrue(ray.samples() > 0 && rig.samples() > 0);
        assertEquals(ray.maxError().orElseThrow() / ray.unitsPerAuthorPixel(), ray.maxErrorAuthorPixels().orElseThrow());
        assertEquals(rig.maxError().orElseThrow(), rig.maxErrorAuthorPixels().orElseThrow());
        assertTrue(rig.maxErrorAuthorPixels().orElseThrow() <= .05);
        assertEquals(1, ray.displayCount());
        assertEquals(api.nativeSampler("one").orElseThrow().parts().size(), rig.displayCount());
        assertEquals(10, rig.groups());
        assertSame(ray.details().animationBounds().getFirst(), ray.bounds(ray.model().animationIndex("idle")));
        assertThrows(IllegalArgumentException.class, () -> rig.bounds(-1));
        assertThrows(IllegalArgumentException.class, () -> ray.bounds(1));
        assertTrue(api.inspect("missing").isEmpty());
        api.publish(ModelCoreServiceImpl.snapshot(ArtifactStore.Build.local(build.catalog()), null, null, null));
        assertTrue(api.inspect("one").isEmpty());
        api.close();
        assertThrows(IllegalStateException.class, () -> api.inspect("one"));
        assertEquals(ray.model().heightBlocks(), ray.bounds().height(), .0011);
    }

    @Test void previewChecksTheModuleBudgetWithoutRetainingItsPayloadOrRig() throws Exception {
        var dir=build("{\"animation\":\"idle\",\"native_variant\":\"motion\"}");
        var target=lab.modelcore.pack.PackTarget.MC_26_3;
        var budget=new lab.modelcore.compiler.Budget(Duration.ofSeconds(30),64L<<20);
        var preview=ArtifactStore.validate(dir,target,budget,true);
        assertNull(preview.module());
        assertTrue(preview.rigs().isEmpty());
        var full=ArtifactStore.validate(dir,target,budget,false);
        assertNotNull(full.module());
        assertEquals(full.analyses(),preview.analyses());
        assertEquals(0,budget.reserved());
        long report=(1L<<20)+10*Files.size(dir.resolve(PackBuilder.REPORT));
        try(var held=budget.reserve(budget.bytes-report-1)) {
            for(boolean check:List.of(false,true)) {
                var failure=assertThrows(IllegalArgumentException.class,()->ArtifactStore.validate(dir,target,budget,check));
                assertTrue(failure.getMessage().contains("exceeds budget"));
                assertEquals(held.bytes(),budget.reserved());
            }
        }
        assertEquals(0,budget.reserved());
    }

    private static void updateReport(Path dir, List<Object> rows) throws IOException {
        var report = dir.resolve(PackBuilder.REPORT);
        Files.writeString(report, Json.write(rows));
        var receipt = dir.resolve(PackBuilder.RECEIPT);
        var hashes = Json.object(Json.parse(Files.readString(receipt)), "receipt");
        hashes.put(PackBuilder.REPORT, ArtifactStore.hash(report, "SHA-256"));
        Files.writeString(receipt, Json.write(hashes));
    }

    @Test void staticNativeHasOneDisplayAndDiagnosticsAreBounded() throws Exception {
        var dir = build("""
            {"animation":"static","backend":"native"}
            """);
        var rows = Json.list(Json.parse(Files.readString(dir.resolve(PackBuilder.REPORT))), "report");
        Map<String,Object> row = Json.object(rows.getFirst(), "one");
        row.put("warnings", List.of("a\nb", "😀".repeat(170), "third", "hidden"));
        row.put("file", "models/../other.bbmodel");
        updateReport(dir, rows);
        var m = ArtifactStore.validate(dir).analyses().get("one");
        assertTrue(m.cubes() > 1);
        assertEquals(1, m.groups());
        assertEquals(1, m.displayCount());
        assertEquals("", m.sourceFile());
        assertEquals(4, m.warningCount());
        assertEquals(List.of("a b", "😀".repeat(160), "third"), m.warnings());
        assertThrows(UnsupportedOperationException.class, () -> m.warnings().clear());
        for (var bad : List.of(-1, 1.5, 4294967297L, "1")) {
            row.put("bones", bad);
            updateReport(dir, rows);
            assertThrows(IOException.class, () -> ArtifactStore.validate(dir));
        }
    }

    @Test void boundsUseDisplayOriginAndRejectInvalidFits() {
        var b = new Bounds(-2, -1, 2, 3, 3, 5);
        assertEquals(5, b.width());
        assertEquals(4, b.height());
        assertEquals(3, b.depth());
        assertEquals(new Bounds(9, 1.5, -4, 11.5, 3.5, -2.5),
            b.scaled(b.scaleForHeight(2)).translated(10, 2, -5));
        assertThrows(IllegalArgumentException.class, () -> b.scaled(Double.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> b.translated(1, Double.NaN, 2));
        assertThrows(IllegalArgumentException.class, () -> new Bounds(0, 2, 0, 1, 2, 1).scaleForHeight(1));
        for (double invalid : new double[] { -1, 0, Double.NaN, Double.POSITIVE_INFINITY }) {
            assertThrows(IllegalArgumentException.class, () -> b.scaleForHeight(invalid));
            assertThrows(IllegalArgumentException.class, () -> b.scaled(invalid));
        }
    }
}

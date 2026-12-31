package lab.modelcore.cli;

import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lab.modelcore.composer.Json;
import org.junit.jupiter.api.Test;
import static lab.modelcore.checks.TestWorkspace.V3;
import static org.junit.jupiter.api.Assertions.*;

class CliTest {
    @Test void explicitTargetFlowsThroughBuildAndCheck(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        var models=Files.createDirectory(root.resolve("models"));
        Files.copy(V3.resolve("examples/lantern.bbmodel"),models.resolve("lamp.bbmodel"));
        Files.writeString(models.resolve("lamp.ui.json"),"{\"backend\":\"native\",\"animation\":\"static\"}");
        String out=root.resolve("out").toString();
        assertEquals(0,Main.run(new String[]{"build","--profile","native-only","--target","26.4.1",
                "--project",root.toString(),"--output",out}));
        assertEquals(0,Main.run(new String[]{"check","--output",out,"--target","26.4.1"}));
        assertThrows(java.io.IOException.class,()->Main.run(new String[]{"check","--output",out,"--target","26.2"}));
        assertThrows(java.io.IOException.class,()->Main.run(new String[]{"check","--output",out,"--target","26.4"}));
        String legacy=root.resolve("old").toString();
        assertEquals(0,Main.run(new String[]{"build","--profile","native-only","--target","1.21.5",
                "--project",root.toString(),"--output",legacy}));
        assertEquals(0,Main.run(new String[]{"check","--output",legacy}));
        assertEquals(0,Main.run(new String[]{"native","--target","1.21.10","--project",root.toString(),
                "--output",root.resolve("standalone.zip").toString()}));
        assertThrows(IllegalArgumentException.class,()->Main.run(new String[]{"native","--target","26.2.0"}));
    }

    @Test void rejectsOverflowBeforeBuilding() {
        assertThrows(ArithmeticException.class, () ->
            Main.run(new String[]{"build","--memory-mb",Long.toString(Long.MAX_VALUE)}));
        assertThrows(IllegalArgumentException.class, () -> Main.run(new String[]{"build","--jobs","17"}));
    }

    @Test void executableJar() throws Exception {
        assertEquals(lab.modelcore.pack.PackBuilder.VERSION, jar("version"));
    }

    @Test void sourceQueriesUseExecutableJarWithoutBuilding(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        Path models = Files.createDirectories(root.resolve("blueprints/sea pets"));
        Files.copy(V3.resolve("examples/manta.bbmodel"), models.resolve("one.bbmodel"));
        Path settings = models.resolve("one.ui.json");
        Files.writeString(settings, """
            {"name":"A \\"fish\\"","animation":"idle","native_variant":"motion"}
            """);
        String dir = root.toString();
        var scan = Json.object(Json.parse(jar("scan", "--project", dir)), "scan");
        var rows = Json.list(scan.get("models"), "models");
        assertEquals(2, rows.size());
        var ray = Json.object(rows.getFirst(), "ray");
        assertEquals("one", ray.get("id"));
        assertEquals("A \"fish\"", ray.get("name"));
        assertEquals("blueprints/sea pets/one.bbmodel", ray.get("file"));
        assertEquals("ray", ray.get("backend"));
        var rig = Json.object(rows.getLast(), "native");
        assertEquals("one.native", rig.get("id"));
        assertEquals("native", rig.get("backend"));
        assertEquals(true, rig.get("nativeMotion"));
        var clips = Json.object(Json.parse(jar("clips", "--project", dir, "--model", "one")), "clips");
        assertTrue(Json.list(clips.get("clips"), "clips").contains("idle"));
        var nodes = Json.object(Json.parse(jar("nodes", "--project", dir, "--model", "ONE")), "nodes");
        assertTrue(Json.list(nodes.get("nodes"), "nodes").contains("bone:body"));
        var pose = Json.object(Json.parse(jar("pose", "--project", dir, "--model", "one",
            "--node", "bone:body", "--clip", "idle", "--seconds", "0.5")), "pose");
        assertEquals("idle", pose.get("clip"));
        assertEquals("bone:body", pose.get("node"));
        assertEquals(false, pose.get("locator"));
        assertEquals(true, pose.get("visible"));
        assertEquals(.5, ((Number) pose.get("seconds")).doubleValue());
        assertEquals("author_pixel", pose.get("unit"));
        var matrix = Json.list(pose.get("matrix"), "matrix");
        assertEquals(12, matrix.size());
        assertEquals(List.of(pose.get("x"), pose.get("y"), pose.get("z")),
            List.of(matrix.get(3), matrix.get(7), matrix.get(11)));
        Files.writeString(settings, """
            {"animation":"idle","backend":"native","native_motion":true}
            """);
        var start = Json.object(Json.parse(jar("pose", "--project", dir, "--model", "one", "--node", "body",
            "--profile", "native-only", "--target", "26.2")), "start");
        assertEquals("26.2", start.get("target"));
        assertEquals("idle", start.get("clip"));
        assertEquals(0, ((Number) start.get("seconds")).doubleValue());
        assertNotEquals(start.get("matrix"), matrix);
        try (var entries = Files.list(root)) {
            assertEquals(List.of(models.getParent()), entries.toList());
        }
    }

    @Test void manifestRoleReportIsAdvisoryAndPreservesSource(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        var file=root.resolve("manta.bbmodel");
        Files.copy(V3.resolve("examples/manta.bbmodel"),file);
        Files.writeString(root.resolve("models.json"),"""
            [{"model_id":"sample:manta","key":"manta","file":"manta.bbmodel"}]
            """);
        var policy=Files.writeString(root.resolve("policy.json"),"""
            {"allow":["sample:manta"]}
            """);
        var template=Files.writeString(root.resolve("mapping.yml"),"""
            roles:
              manta:
                role: example:fish
                slots:
                  center: {point: "bone:body", required: true}
                actions:
                  resting: {clips: [idle]}
            """);
        var target=root.resolve("export");
        var report=Json.object(Json.parse(jar("import","--format","manifest","--project",root.toString(),
            "--output",target.toString(),"--policy",policy.toString(),"--roles",template.toString())),"report");
        var checks=Json.object(report.get("preflight"),"preflight");
        assertEquals(1,checks.get("ready"),checks::toString);
        assertFalse(Files.exists(target.resolve("templates.yml")));
        assertEquals(-1,Files.mismatch(file,target.resolve("blueprints/model-manta/model.bbmodel")));
        assertEquals(-1,Files.mismatch(file,V3.resolve("examples/manta.bbmodel")));
    }

    @Test void sourceQueriesRejectMissingOrIrrelevantArguments() {
        for (String[] args : List.of(new String[]{"nodes"}, new String[]{"pose", "--model", "one"},
                new String[]{"pose", "--node", "body"}, new String[]{"nodes", "--clip", "idle"},
                new String[]{"build", "--node", "body"}, new String[]{"scan", "--model", "one"},
                new String[]{"scan", "--output", "out"}))
            assertThrows(IllegalArgumentException.class, () -> Main.run(args), String.join(" ", args));
        for (String bad : List.of("-1", "NaN", "Infinity")) {
            var failure = assertThrows(IllegalArgumentException.class, () -> Main.run(new String[]{
                "pose", "--model", "post_fox", "--node", "bone:body", "--seconds", bad}));
            assertTrue(failure.getMessage().contains("--seconds"));
        }
    }

    private static String jar(String... args) throws Exception {
        String exe=System.getProperty("os.name").startsWith("Windows")?"java.exe":"java";
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin",exe).toString(),
            "-jar", System.getProperty("modelcore.jar")));
        command.addAll(List.of(args));
        var process=new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(30,TimeUnit.SECONDS));
            var output=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).strip();
            assertEquals(0,process.exitValue(),output);
            return output;
        } finally { process.destroyForcibly(); }
    }
}

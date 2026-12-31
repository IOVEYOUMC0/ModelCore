package lab.modelcore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import lab.modelcore.api.PackState;
import org.bukkit.event.player.PlayerResourcePackStatusEvent.Status;
import java.util.zip.ZipOutputStream;
import static lab.modelcore.checks.TestWorkspace.V3;

/** Filesystem and hashing checks for generated artifact publication. */
public final class ConverterTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of("build"), "converter-check-");
        Path published = root.resolve("generated");
        try {
            checkFlight(root);
            checkDisableDuringBuild(root);
            checkJavaBuild(root);
            checkShortDuration(root);
            checkNativeOnlyProfile(root);
            checkNativeVariant(root);
            Path first = root.resolve(".converter-first");
            artifacts(first, "first");
            ArtifactStore.install(first, published, () -> {});
            check(Files.readString(published.resolve("models.tsv")).equals("first"), "first install");

            PackPublisher.Published one = PackPublisher.hash(published.resolve("ModelCore.zip"));
            PackPublisher.Published two = PackPublisher.hash(published.resolve("ModelCore.zip"));
            check(one.hash().matches("[0-9a-f]{40}") && one.equals(two),
                "stable resource-pack hash");

            var request = PackPublisher.prepare(one, "https://example.org/models.zip", "Test", false);
            var next = PackPublisher.prepare(one, "https://example.org/models.zip", "Test", false);
            check(PackPublisher.unchanged(request,next),"unchanged pack retains loaded state");
            check(!PackPublisher.unchanged(request,PackPublisher.prepare(one,"https://example.org/v2.zip","Test",false)),
                "new pack URL");
            check(!PackPublisher.unchanged(request,PackPublisher.prepare(one,"","Test",false)),"external confirmation");
            check(!request.request().replace() && !request.id().equals(next.id()), "stack, fresh deployment id");
            check(PackPublisher.transition(next, PackState.SENT, request.id(), Status.SUCCESSFULLY_LOADED) == PackState.SENT,
                "late success ignored");
            check(PackPublisher.transition(next, PackState.SENT, next.id(), Status.ACCEPTED) == PackState.DOWNLOADING,
                "download started");
            check(PackPublisher.transition(next, PackState.DOWNLOADED, next.id(), Status.SUCCESSFULLY_LOADED) == PackState.LOADED,
                "success opens gate");
            check(PackPublisher.transition(next, PackState.DECLINED, next.id(), Status.SUCCESSFULLY_LOADED) == PackState.DECLINED,
                "decline terminal");
            check(PackPublisher.transition(next, PackState.DOWNLOADED, next.id(), Status.FAILED_RELOAD) == PackState.FAILED,
                "reload failure terminal");

            Path second = root.resolve(".converter-second");
            artifacts(second, "second");
            try {
                ArtifactStore.install(second, published, () -> { throw new IllegalStateException("registration"); });
                check(false, "accepted failed runtime");
            } catch (IllegalStateException expected) { ++checks; }
            check(Files.readString(published.resolve("models.tsv")).equals("first"), "rollback restored old catalog");
            Path backup = ArtifactStore.install(second, published, () -> {});
            check(Files.readString(backup.resolve("models.tsv")).equals("first"), "backup survives commit");
            check(Files.readString(published.resolve("models.tsv")).equals("second"), "replacement install");
            check(Files.notExists(second), "staging was moved");

            Path invalid = root.resolve(".converter-invalid");
            Files.createDirectories(invalid);
            Files.writeString(invalid.resolve("models.tsv"), "bad", StandardCharsets.UTF_8);
            try {
                ArtifactStore.validate(invalid);
                check(false, "accepted an incomplete converter result");
            } catch (java.io.IOException expected) {
                ++checks;
            }
            check(Files.readString(published.resolve("models.tsv")).equals("second"), "failed install keeps current pack");
            try {
                Catalog.strict(invalid.resolve("models.tsv"));
                check(false, "fallback catalog accepted");
            } catch (java.io.IOException expected) { ++checks; }
            Path corrupt = root.resolve("corrupt.zip");
            byte[] bytes = Files.readAllBytes(published.resolve(ArtifactStore.PACK));
            for (int i = 0; i < bytes.length - 16; i++) {
                if (bytes[i] == 80 && bytes[i+1] == 75 && bytes[i+2] == 1 && bytes[i+3] == 2) {
                    bytes[i+16] ^= 1;
                    break;
                }
            }
            Files.write(corrupt, bytes);
            try (var zip = new java.util.zip.ZipFile(corrupt.toFile())) {
                ArtifactStore.verify(zip);
                check(false, "bad CRC accepted");
            } catch (java.io.IOException expected) { ++checks; }
            Path abc = root.resolve("abc");
            Files.write(abc, new byte[65537]);
            check(ModelCoreStorage.defer(abc), "large startup catalog deferred");
            Files.writeString(abc, "abc");
            check(!ModelCoreStorage.defer(abc), "small startup catalog");
            check(PackPublisher.hash(abc).hash().equals("a9993e364706816aba3e25717850c26c9cd0d89d"), "SHA-1 vector");
            ArtifactStore.deleteTree(invalid, root);
            check(Files.notExists(invalid), "failed staging cleanup");
        } finally {
            ArtifactStore.deleteTree(root, root.getParent());
        }
        System.out.println("Converter pipeline: " + checks + " checks");
    }

    private static void checkDisableDuringBuild(Path root) throws Exception {
        Path stage=Files.createDirectory(root.resolve(".converter-active"));
        var ready=new java.util.concurrent.CountDownLatch(1);
        var finished=new java.util.concurrent.CountDownLatch(1);
        var queue=new java.util.concurrent.LinkedBlockingQueue<Runnable>();
        var converter=new ConverterService(root,queue::add);
        converter.submit(stage,()->{
            try {
                Files.writeString(stage.resolve("partial"),"staging");
                ready.countDown();
                Thread.sleep(30000);
                throw new AssertionError("Worker was not interrupted");
            } finally { finished.countDown(); }
        },r->{ throw new AssertionError("Callback after disable"); });
        check(ready.await(5,java.util.concurrent.TimeUnit.SECONDS),"worker started");
        converter.close();
        check(finished.await(5,java.util.concurrent.TimeUnit.SECONDS),"worker interrupted");
        for(int i=0;i<200 && Files.exists(stage);i++) Thread.sleep(10);
        check(queue.isEmpty() && Files.notExists(stage),"active stage cleaned");
    }

    private static void checkFlight(Path root) throws Exception {
        var queue = new java.util.concurrent.LinkedBlockingQueue<Runnable>();
        var converter = new ConverterService(root, queue::add);
        var called = new java.util.concurrent.atomic.AtomicInteger();
        var catalog = Catalog.load(root.resolve("missing"), ignored -> {});
        var build = ArtifactStore.Build.local(catalog);
        Runnable reject = () -> converter.submit(null, () -> build, r -> check(r.error() != null, "overlapping request"));
        try {
            converter.submit(null, () -> build, r -> {
                check(r.build() == build, "delivered validated result");
                reject.run();
                called.incrementAndGet();
            });
            Runnable pending = queue.poll(5, java.util.concurrent.TimeUnit.SECONDS);
            check(pending != null && called.get() == 0, "callback pending");
            reject.run();
            pending.run();
            check(called.get() == 1, "callback delivered once");
            Path stage = Files.createDirectory(root.resolve(".converter-pending"));
            converter.submit(stage, () -> build, r -> called.incrementAndGet());
            pending = queue.poll(5, java.util.concurrent.TimeUnit.SECONDS);
            converter.close();
            pending.run();
            for (int i = 0; i < 100 && Files.exists(stage); i++) Thread.sleep(10);
            check(called.get() == 1 && Files.notExists(stage), "disable cancels callback and removes staging");
        } finally { converter.close(); }
    }

    private static void checkNativeVariant(Path root) throws Exception {
        Path project=Files.createDirectory(root.resolve("variants"));
        Files.createDirectory(project.resolve("pack"));
        Files.createDirectory(project.resolve("examples"));
        Files.copy(V3.resolve("examples/manta.bbmodel"),project.resolve("examples/manta.bbmodel"));
        Files.writeString(project.resolve("pack/gallery.json"),"""
            [{"file":"examples/manta.bbmodel","id":"fish","name":"Fish","animation":"idle","native_variant":"motion"},
             {"file":"examples/manta.bbmodel","id":"rest","name":"Rest","animation":"static","native_variant":"static"}]
            """);
        var options=new lab.modelcore.pack.PackBuilder.Options(1,900,java.time.Duration.ofSeconds(60),256L<<20,root.resolve("cache"));
        String version=null;
        for(String name:java.util.List.of("cold","hot")) {
            Path out=project.resolve(name);
            lab.modelcore.pack.PackBuilder.build(project,out,options,null);
            var build=ArtifactStore.validate(out);
            var api=new ModelCoreServiceImpl(build,null,null,null);
            check(api.modelForBackend("fish","ray").orElseThrow().id().equals("fish"),"Ray is still primary");
            check(api.modelForBackend("FISH","native").orElseThrow().id().equals("fish.native"),"explicit Native variant");
            check(api.modelForBackend("fish","mesh").isEmpty(),"no implicit backend");
            check(api.modelForBackend("rest","native").orElseThrow().id().equals("rest.native")
                && api.nativeSampler("rest").isEmpty(),"static Native variant has no rig");
            var sample=api.nativeSampler("fish").orElseThrow();
            check(sample.parts().size()==10 && sample.parts().getFirst().itemModel().equals(
                "modelcore:native_motion/fish.native/0"),"virtual parts");
            if(version!=null) check(version.equals(sample.version()),"rig identity independent of cache");
            version=sample.version();
            api.close();
            float[] v=new float[10];
            sample.sample(0,0,.25,v);
            check(v[7]==1 && v[8]==1 && v[9]==1 && Float.isFinite(v[0]),"snapshot outlives service");
        }
    }

    private static void checkShortDuration(Path root) throws Exception {
        Path project=Files.createDirectory(root.resolve("short-duration"));
        Files.createDirectory(project.resolve("pack"));
        Files.createDirectory(project.resolve("examples"));
        Files.copy(V3.resolve("examples/manta.bbmodel"),project.resolve("examples/manta.bbmodel"));
        for (String backend : new String[]{"ray","native"}) {
            Path gallery=project.resolve("pack/gallery.json");
            Files.writeString(gallery,"[{\"file\":\"examples/manta.bbmodel\",\"id\":\"manta\",\"name\":\"Manta\",\"animation\":\"idle\",\"duration\":0.35,\"backend\":\""+backend+"\""+
                (backend.equals("native")?",\"native_motion\":true":"")+"}]",StandardCharsets.UTF_8);
            Path output=project.resolve(backend);
            var options=new lab.modelcore.pack.PackBuilder.Options(1,900,java.time.Duration.ofSeconds(90),256L<<20,root.resolve("short-cache-"+backend));
            lab.modelcore.pack.PackBuilder.build(project,output,options,null);
            String tsv=Files.readString(output.resolve("models.tsv"));
            check(tsv.contains("0.349956255"),backend+" keeps round-trippable playback seconds");
            var build=ArtifactStore.validate(output);
            check(build.catalog().get(0).motions().get(0).seconds() > .34995625 &&
                build.catalog().get(0).motions().get(0).seconds() < .34995626,
                backend+" strict artifact validation");
        }
    }

    private static void checkNativeOnlyProfile(Path root) throws Exception {
        Path project=Files.createDirectory(root.resolve("native-only-profile"));
        Files.createDirectory(project.resolve("pack"));
        Files.createDirectory(project.resolve("examples"));
        Files.copy(V3.resolve("examples/lantern.bbmodel"),project.resolve("examples/lantern.bbmodel"));
        Files.writeString(project.resolve("pack/gallery.json"),
            "[{\"file\":\"examples/lantern.bbmodel\",\"id\":\"lantern\",\"name\":\"Lantern\",\"animation\":\"static\",\"backend\":\"native\"}]",
            StandardCharsets.UTF_8);
        Path output=project.resolve("generated");
        var options=new lab.modelcore.pack.PackBuilder.Options(1,900,java.time.Duration.ofSeconds(90),256L<<20,
            root.resolve("native-only-cache"),lab.modelcore.pack.PackBuilder.Profile.NATIVE_ONLY);
        lab.modelcore.pack.PackBuilder.build(project,output,options,null);
        var build=ArtifactStore.validate(output);
        check(build.module()!=null && build.details().get("lantern").backend().equals("native"),
            "native-only profile remains a valid plugin artifact");
        var api=new ModelCoreServiceImpl(build,null,null,null);
        check(api.shaderModule().isEmpty(),"native-only profile does not expose a shader module");
        api.close();
        try (var zip=new java.util.zip.ZipFile(output.resolve("ModelCore.zip").toFile())) {
            check(zip.stream().noneMatch(e -> e.getName().contains("shaders/")),
                "native-only package excludes shader resources");
        }
    }

    private static ArtifactStore.Build buildAndValidate(Path root, Path project, Path staging,
                                                         lab.modelcore.pack.PackBuilder.Progress progress) throws Exception {
        var result = lab.modelcore.pack.PackBuilder.build(project,
                staging, new lab.modelcore.pack.PackBuilder.Options(1, 900,
                        java.time.Duration.ofSeconds(90), 256L << 20, null), progress);
        check(result.models().size() == 3 && result.outfits() == 2, "embedded Java builder");
        Path fixture = staging;
        Path invalid = Files.createDirectory(root.resolve(".mixed-generation"));
        var valid = ArtifactStore.validate(fixture);
        valid.checkUnchanged(fixture);
        check(valid.details().size() == valid.catalog().size(), "real Java receipt and archive");
        for (String name : ArtifactStore.ARTIFACTS)
            Files.copy(fixture.resolve(name), invalid.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.copy(fixture.resolve("build.json"), invalid.resolve("build.json"));
        Files.writeString(invalid.resolve("models.tsv"), "# stale", java.nio.file.StandardOpenOption.APPEND);
        try {
            ArtifactStore.validate(invalid);
            check(false, "mixed generations accepted");
        } catch (java.io.IOException expected) { ++checks; }
        return valid;
    }

    private static void checkJavaBuild(Path root) throws Exception {
        Path project = lab.modelcore.checks.TestWorkspace.v3Project(root);
        record Step(int completed, int total, String model) {}
        var events = new java.util.concurrent.LinkedBlockingQueue<Object>();
        var converter = new ConverterService(root, events::add);
        Path staging = root.resolve(".converter-java");
        var delivered = new java.util.concurrent.atomic.AtomicReference<ConverterService.Result>();
        try {
            converter.submit(staging, () -> {
                try {
                    return buildAndValidate(root, project, staging, (count, total, name) -> events.add(new Step(count, total, name)));
                } catch (AssertionError failure) {
                    // ExecutorService stores assertions in the submitted Future. Surface them to the test thread.
                    events.add(failure);
                    throw failure;
                }
            }, delivered::set);
            // Keep the original deadline across the entire build, validation and dispatch.
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
            var models = new java.util.HashSet<String>();
            while (true) {
                Object event = events.poll(deadline - System.nanoTime(), java.util.concurrent.TimeUnit.NANOSECONDS);
                if (event instanceof AssertionError failure) throw failure;
                if (event instanceof Step step) {
                    if (step.total() != 3 || step.completed() != models.size() + 1 || !models.add(step.model()))
                        throw new AssertionError("Unexpected Java build progress " + step);
                    continue;
                }
                check(event instanceof Runnable, "Java build callback scheduled after " + models);
                ((Runnable) event).run();
                break;
            }
            var result = delivered.get();
            check(result != null && result.error() == null && result.build().details().size() == 3,
                    "Java builder result passed strict artifact validation: " + (result == null ? "no callback" : result.error()));
            check(models.equals(java.util.Set.of("courier","manta","lantern")), "all three V3 fixtures completed");
        } finally {
            converter.close();
        }
    }

    private static void artifacts(Path directory, String marker) throws Exception {
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("models.tsv"), marker, StandardCharsets.UTF_8);
        Files.writeString(directory.resolve("models-report.json"), "[]", StandardCharsets.UTF_8);
        for (String name : new String[]{"ModelCore.zip", "ModelCore-module.zip"}) {
            try (ZipOutputStream archive = new ZipOutputStream(Files.newOutputStream(directory.resolve(name)))) {
                archive.putNextEntry(new ZipEntry("marker.txt"));
                archive.write(marker.getBytes(StandardCharsets.UTF_8));
                archive.closeEntry();
            }
        }
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        ++checks;
    }
}

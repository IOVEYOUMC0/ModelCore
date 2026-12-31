package lab.modelcore.pack;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import lab.modelcore.compiler.*;
import lab.modelcore.composer.Json;
import java.util.zip.ZipFile;
import static lab.modelcore.checks.TestWorkspace.V3;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheTest {
    @TempDir Path root;
    private Path sample;
    private Path sample() throws java.io.IOException {
        if(sample==null) sample=lab.modelcore.checks.TestWorkspace.v3Project(root);
        return sample;
    }
    final Budget budget=new Budget(Duration.ofSeconds(30),128L<<20);

    @Test void dependencies() throws Exception {
        var in=new Inputs(root,budget);
        var model=map("backend","ray","molang",map("a",1));
        var keys=new HashSet<String>();
        keys.add(ModelCache.key(in,model,900));
        for(var name:List.of("model.bbmodel","skin.png","skin.png.mcmeta","model.animation.json","attachment.bbmodel")) {
            var file=root.resolve(name);
            in.bytes(file);
            keys.add(ModelCache.key(in,model,900));
            in.bytes(Files.writeString(file,"test"));
            keys.add(ModelCache.key(in,model,900));
        }
        keys.add(ModelCache.key(in,model,901));
        model.put("backend","mesh");
        keys.add(ModelCache.key(in,model,900));
        model.put("molang",map("a",2));
        keys.add(ModelCache.key(in,model,900));
        assertEquals(14,keys.size());
        assertEquals(ModelCache.key(in,model,900),ModelCache.key(in,new TreeMap<>(model),900));
    }

    @Test void corruptAndConcurrent() throws Exception {
        var cache=new ModelCache(root,budget);
        var img=new BufferedImage(8,8,BufferedImage.TYPE_INT_ARGB);
        var p=new Product(img,map(),map(),map("size",List.of(8,8)));
        var png=PackBuilder.png(img);
        String key="a".repeat(64);
        try(var pool=Executors.newFixedThreadPool(3)) {
            var futures=new ArrayList<Future<?>>();
            for(int i=0;i<8;i++) futures.add(pool.submit(()->{
                cache.write(key,p,png);
                return null;
            }));
            for(var f:futures) f.get();
        }
        assertArrayEquals(png,cache.read(key).png());
        Path dir=root.resolve("modelcore-v5"),file=dir.resolve(key+".zip");
        Files.writeString(file,"bad");
        assertNull(cache.read(key));
        cache.write(key,p,png);
        assertNotNull(cache.read(key));
        cache.write("b".repeat(64),p,png);
        cache.prune(ModelCache.CAPACITY,1);
        try(var files=Files.list(dir)) { assertEquals(1,files.filter(f->f.toString().endsWith(".zip")).count()); }
        cache.prune(1,10);
        cache.write(key,p,png);
        Files.setLastModifiedTime(file,FileTime.fromMillis(1));
        cache.clean();
        assertFalse(Files.exists(file));
        try(var files=Files.list(dir)) { assertTrue(files.noneMatch(f->f.toString().endsWith(".tmp"))); }
    }

    @Test void palettePngIsLossless() throws Exception {
        var image=new BufferedImage(32,24,BufferedImage.TYPE_INT_ARGB);
        int[] colors={0x00000000,0xFFFFAA22,0xCC113355,0xFFFFFFFF};
        for(int y=0;y<image.getHeight();y++) for(int x=0;x<image.getWidth();x++)
            image.setRGB(x,y,colors[(x/4+y/3)%colors.length]);
        byte[] encoded=PackBuilder.png(image);
        assertEquals(3,encoded[25] & 0xFF,"indexed PNG color type");
        var decoded=ImageIO.read(new java.io.ByteArrayInputStream(encoded));
        assertEquals(image.getWidth(),decoded.getWidth());
        assertEquals(image.getHeight(),decoded.getHeight());
        for(int y=0;y<image.getHeight();y++) for(int x=0;x<image.getWidth();x++)
            assertEquals(image.getRGB(x,y),decoded.getRGB(x,y),"pixel "+x+","+y);
    }

    @Test void paletteBoundaryKeepsTransparentRgbAndSubimageStride() throws Exception {
        for(int type:List.of(BufferedImage.TYPE_INT_ARGB,BufferedImage.TYPE_4BYTE_ABGR,BufferedImage.TYPE_INT_RGB))
            for(int count:List.of(256,257)) {
                var source=new BufferedImage(103,72,type).getSubimage(2,3,97,65);
                for(int y=0;y<65;y++) for(int x=0;x<97;x++) {
                    int k=(y*97+x)%count;
                    source.setRGB(x,y,((k%3==0?0:k%3==1?127:255)<<24)|0x123000|k);
                }
                var encoded=PackBuilder.png(source);
                assertEquals(count==256,encoded[25]==3,"indexed only when lossless");
                var read=ImageIO.read(new java.io.ByteArrayInputStream(encoded));
                assertArrayEquals(source.getRGB(0,0,97,65,null,0,97),read.getRGB(0,0,97,65,null,0,97));
            }
    }

    @Test void damagedAnimationIsAMissEvenWithValidCacheChecksum() throws Exception {
        var cache=new ModelCache(root,budget);
        String key="9".repeat(64);
        var png=PackBuilder.png(new BufferedImage(8,16,BufferedImage.TYPE_INT_ARGB));
        var product=new Product(null,map(),map(),map("size",List.of(8,16),"animated_textures",List.of("d")));
        for(String json:List.of("","{}","{\"animation\":{\"frames\":[0,2]}}","{\"animation\":{\"height\":3}}")) {
            cache.write(key,product,Map.of("d",new PackBuilder.Sprite(png,json.isEmpty()?null:
                json.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
            assertNull(cache.read(key));
            assertEquals(0,budget.reserved());
        }
        var meta="{\"animation\":{\"frames\":[0,1]}}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        cache.write(key,product,Map.of("d",new PackBuilder.Sprite(png,meta)));
        assertArrayEquals(meta,cache.read(key).sprites().get("d").meta());
        assertEquals(0,budget.reserved());
    }

    @Test void fullArchiveAndComposerRecovery() throws Exception {
        var events=new ArrayList<String>();
        var listener=new PackBuilder.Progress() {
            public void update(int done,int total,String id) {}
            public void diagnostic(String text) { events.add(text); }
        };
        var options=new PackBuilder.Options(2,900,Duration.ofSeconds(90),256L<<20,root);
        var cold=root.resolve("cold");
        PackBuilder.build(sample(),cold,options,listener);
        assertTrue(events.isEmpty());
        for(String file:List.of(PackBuilder.MODULE,PackBuilder.PACK)) {
            try(var zip=new ZipFile(cold.resolve(file).toFile())) {
                for(var asset:TooltipFont.files().entrySet()) {
                    var entry=zip.getEntry(asset.getKey());
                    assertNotNull(entry,asset.getKey());
                    try(var in=zip.getInputStream(entry)) { assertArrayEquals(asset.getValue(),in.readAllBytes()); }
                }
            }
        }
        var hot=root.resolve("hot");
        PackBuilder.build(sample(),hot,options,listener);
        assertEquals(2,events.stream().filter(e->e.startsWith("wardrobe")).count());
        assertTrue(events.containsAll(List.of("module cache hit","composer cache hit","pack cache hit")));
        var cache=root.resolve("modelcore-v5");
        int damaged=0;
        try(var files=Files.list(cache)) {
            for(var file:files.toList()) {
                if(file.toString().endsWith(".bin")) {
                    Files.writeString(file,"truncated");
                    damaged++;
                } else if(file.toString().endsWith(".zip")) {
                    boolean composer;
                    try(var zip=new java.util.zip.ZipFile(file.toFile())) { composer=zip.getEntry("pack.mcmeta")!=null; }
                    if(composer) { Files.writeString(file,"corrupt"); damaged++; }
                }
            }
        }
        assertEquals(3,damaged);
        events.clear();
        var recovered=root.resolve("recovered");
        PackBuilder.build(sample(),recovered,options,listener);
        assertEquals(2,events.size());
        for(String name:PackBuilder.ARTIFACTS) {
            assertEquals(-1,Files.mismatch(cold.resolve(name),hot.resolve(name)));
            assertEquals(-1,Files.mismatch(cold.resolve(name),recovered.resolve(name)));
        }
        events.clear();
        var changed=new PackBuilder.Options(1,901,Duration.ofSeconds(90),256L<<20,root);
        PackBuilder.build(sample(),root.resolve("changed"),changed,listener);
        assertEquals(2,events.size());
        assertTrue(events.stream().allMatch(e->e.startsWith("wardrobe")));
    }

    @Test void archiveConcurrencyAndEviction() throws Exception {
        var cache=new ModelCache(root,budget);
        var input=Files.writeString(root.resolve("input"),"a".repeat(120000));
        String key="b".repeat(64);
        try(var pool=Executors.newFixedThreadPool(4)) {
            var futures=new ArrayList<Future<?>>();
            for(int i=0;i<8;i++) {
                Path out=root.resolve("out"+i);
                futures.add(pool.submit(()->{
                    cache.store(key,input);
                    assertTrue(cache.restore(key,out));
                    assertEquals(-1,Files.mismatch(input,out));
                    return null;
                }));
            }
            for(var f:futures) f.get();
        }
        cache.prune(1000,512);
        assertFalse(cache.restore(key,root.resolve("expired")));
        assertEquals(0,budget.reserved());
    }

    @Test void nativeProgressAndOutputRace() throws Exception {
        Files.createDirectory(root.resolve("pack"));
        Files.createDirectory(root.resolve("examples"));
        Files.copy(V3.resolve("examples/lantern.bbmodel"),root.resolve("examples/lantern.bbmodel"));
        var rows=new ArrayList<Object>();
        for(String name:List.of("one","two")) rows.add(map("file","examples/lantern.bbmodel","name",name,
            "id",name,"animation","static","backend","native"));
        Files.writeString(root.resolve("pack/gallery.json"),json(rows));
        var progress=new ArrayList<Integer>();
        var output=root.resolve("native.zip");
        assertThrows(FileAlreadyExistsException.class,()->PackBuilder.buildNativeOnly(root,output,
            PackBuilder.Options.defaults(),(done,total,id)->{
                assertEquals(2,total);
                progress.add(done);
                if(done==total) try { Files.writeString(output,"concurrent writer"); }
                catch(java.io.IOException error) { fail(error); }
            }));
        assertEquals(List.of(1,2),progress);
        assertEquals("concurrent writer",Files.readString(output));
        try(var files=Files.list(root)) { assertTrue(files.noneMatch(p->p.toString().endsWith(".tmp"))); }
    }

    @Test void dualBackendSharesSourceAndKeepsStableNames() throws Exception {
        Files.createDirectory(root.resolve("pack"));
        Files.createDirectory(root.resolve("examples"));
        String source="examples/manta.bbmodel";
        Files.copy(V3.resolve(source),root.resolve(source));
        var gallery=root.resolve("pack/gallery.json");
        var entry=map("file",source,"name","Manta","id","fish","native_variant","motion","animation","idle");
        Files.writeString(gallery,json(List.of(entry)));
        var opt=new PackBuilder.Options(2,900,Duration.ofSeconds(60),256L<<20,root.resolve("cache"));
        Path cold=root.resolve("cold"),hot=root.resolve("hot"),nativeZip=root.resolve("native.zip");
        assertEquals(List.of("fish","fish.native"),PackBuilder.build(root,cold,opt,null).models());
        assertEquals(2,PackBuilder.build(root,hot,opt,null).cacheHits());
        for(String file:PackBuilder.ARTIFACTS) assertEquals(-1,Files.mismatch(cold.resolve(file),hot.resolve(file)));
        var report=list(Json.parse(Files.readString(cold.resolve(PackBuilder.REPORT))));
        assertEquals("ray",obj(report.get(0)).get("backend"));
        assertEquals("fish.native",obj(report.get(0)).get("native_variant"));
        assertEquals(10,NativeRig.read(obj(report.get(1))).groups());
        assertEquals(List.of("fish.native"),PackBuilder.buildNativeOnly(root,nativeZip,opt,null).models());
        try(var zip=new ZipFile(nativeZip.toFile())) {
            assertNull(zip.getEntry("assets/modelcore/items/fish.json"));
            assertNotNull(zip.getEntry("assets/modelcore/items/native_motion/fish.native/0.json"));
            assertTrue(zip.stream().noneMatch(e->e.getName().contains("shaders/")));
        }
        Files.writeString(gallery,json(List.of(entry,map("id","fish.native","file",source,"name","collision"))));
        assertThrows(IllegalArgumentException.class,()->PackBuilder.catalog(root));
    }

    @Test void groupedNativeItemsMatchBindGeometryAndCache() throws Exception {
        Files.createDirectory(root.resolve("pack"));
        Files.createDirectory(root.resolve("examples"));
        String source="examples/manta.bbmodel";
        Files.copy(V3.resolve(source),root.resolve(source));
        var model=map("file",source,"name","Ray","id","manta","backend","native",
            "native_motion",true,"animation","idle","world",map("origin",List.of(2,-4,3),"scale",1.25));
        Files.writeString(root.resolve("pack/gallery.json"),json(List.of(model)));
        var options=new PackBuilder.Options(2,900,Duration.ofSeconds(60),256L<<20,root.resolve("cache"));
        Path cold=root.resolve("cold"),hot=root.resolve("hot"),vanilla=root.resolve("vanilla.zip");
        assertEquals(0,PackBuilder.build(root,cold,options,null).cacheHits());
        assertEquals(1,PackBuilder.build(root,hot,options,null).cacheHits());
        try(var files=Files.list(cold)) {
            for(var file:files.toList()) assertEquals(-1,Files.mismatch(file,hot.resolve(file.getFileName())));
        }
        PackBuilder.buildNativeOnly(root,vanilla,options,null);
        var report=obj(list(Json.parse(Files.readString(cold.resolve(PackBuilder.REPORT)))).getFirst());
        NativeRig rig=NativeRig.read(report);
        assertEquals(10,rig.groups());
        assertTrue(flag(sub(report,"capabilities"),"native_motion",false));
        assertTrue(flag(sub(report,"capabilities"),"vanilla_world",false));
        assertFalse(flag(sub(report,"capabilities"),"gui",true));
        try(var pack=new ZipFile(cold.resolve(PackBuilder.PACK).toFile());
            var nativeZip=new ZipFile(vanilla.toFile())) {
            assertTrue(nativeZip.stream().noneMatch(e->e.getName().contains("shaders/")));
            for(var item:nativeZip.stream().toList()) {
                if(item.getName().equals("pack.mcmeta")) continue;
                try(var full=pack.getInputStream(pack.getEntry(item.getName()));var pure=nativeZip.getInputStream(item)) {
                    assertArrayEquals(full.readAllBytes(),pure.readAllBytes(),item.getName());
                }
            }
            var base=asset(nativeZip,"models/item/manta");
            var transform=sub(asset(nativeZip,"items/manta"),"model").get("transformation");
            var elements=rows(base,"elements");
            assertEquals(34,elements.size());
            for(int i=0;i<rig.groups();i++) {
                String path=NativeRig.path("manta",i);
                var part=asset(nativeZip,"models/item/"+path);
                assertEquals(rig.cubes(i).stream().map(elements::get).toList(),rows(part,"elements"));
                assertEquals(base.get("textures"),part.get("textures"));
                var item=sub(asset(nativeZip,"items/"+path),"model");
                assertEquals("modelcore:item/"+path,item.get("model"));
                assertEquals(transform,item.get("transformation"));
            }
        }
    }

    @Test void nativeSpriteAlphaCapabilityFollowsTextureChanges() throws Exception {
        Path models=Files.createDirectory(root.resolve("models"));
        Files.writeString(models.resolve("strip.geo.json"),"""
            {"format_version":"1.12.0","minecraft:geometry":[{
              "description":{"identifier":"geometry.strip","texture_width":16,"texture_height":16},
              "bones":[{"name":"root","pivot":[0,0,0],"cubes":[{"origin":[0,0,0],"size":[2,2,2],"uv":[0,0]}]}]
            }]}
            """);
        Files.writeString(models.resolve("strip.ui.json"),json(map("backend","native","animation","static")));
        var image=new BufferedImage(16,16,BufferedImage.TYPE_INT_ARGB);
        var options=new PackBuilder.Options(1,900,Duration.ofSeconds(30),128L<<20,root.resolve("cache"));
        for(int alpha:List.of(255,128,0)) {
            for(int y=0;y<16;y++) for(int x=0;x<16;x++) image.setRGB(x,y,(alpha<<24)|0x33aabb);
            ImageIO.write(image,"png",models.resolve("strip.png").toFile());
            var out=root.resolve("alpha-"+alpha);
            assertEquals(0,PackBuilder.build(root,out,options,null).cacheHits());
            var report=obj(list(Json.parse(Files.readString(out.resolve(PackBuilder.REPORT)))).getFirst());
            var caps=sub(report,"capabilities");
            assertEquals(alpha==128,caps.get("translucent_texture"));
            assertEquals(true,caps.get("vanilla_world"));
            assertEquals(false,caps.get("native_motion"));
        }
    }

    private static Map<String,Object> asset(ZipFile zip,String path) throws Exception {
        try(var in=zip.getInputStream(zip.getEntry("assets/modelcore/"+path+".json"))) {
            return obj(Json.parse(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)));
        }
    }

    private static void joined(Thread thread) throws InterruptedException {
        if(!thread.join(Duration.ofSeconds(10)))
            fail("Still alive: "+thread+" "+Arrays.toString(thread.getStackTrace()));
    }

    /** A build owns its probe. Different executors intentionally reuse the same worker names. */
    private static class Gate implements PackBuilder.WorkerProbe {
        final List<Thread> workers=new CopyOnWriteArrayList<>();
        final List<Budget> budgets=new CopyOnWriteArrayList<>();
        final CountDownLatch entered, release=new CountDownLatch(1);
        final int jobs;
        Gate(int jobs) { this.jobs=jobs; entered=new CountDownLatch(jobs); }
        @Override public void created(Thread worker) { workers.add(worker); }
        @Override public void update(int done,int total,String id) {}
        @Override public void entered(Budget budget) {
            budgets.add(budget);
            try(var work=budget.reserve(4096)) {
                entered.countDown();
                if(!release.await(15,TimeUnit.SECONDS)) throw new AssertionError("Worker gate timed out");
            } catch(InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("Worker interrupted");
            }
        }
        void ready() throws InterruptedException {
            assertTrue(entered.await(10,TimeUnit.SECONDS),"Workers did not enter");
            assertEquals(jobs,workers.size());
            assertTrue(workers.stream().allMatch(Thread::isAlive));
            assertTrue(budgets.getFirst().reserved()>=4096L*jobs);
        }
        void drained() throws InterruptedException {
            assertFalse(workers.isEmpty(),"No workers were observed");
            for(var worker:workers) joined(worker);
            for(var budget:budgets) {
                assertEquals(0,budget.workerReserved());
                assertEquals(0,budget.reserved());
            }
        }
    }

    private final class Run implements AutoCloseable {
        final Path stage;
        final Gate gate;
        final Thread builder;
        final FutureTask<PackBuilder.Result> task;
        boolean interruptRestored;

        Run(String output, Gate gate,Duration timeout,Path cache) throws java.io.IOException {
            Path project=sample();
            this.stage=root.resolve(output);
            this.gate=gate;
            var options=new PackBuilder.Options(gate.jobs,900,timeout,256L<<20,cache);
            task=new FutureTask<>(()->{
                try { return PackBuilder.build(project,stage,options,gate); }
                finally { interruptRestored=Thread.currentThread().isInterrupted(); }
            });
            builder=Thread.ofPlatform().daemon().name("ModelCore build test").start(task);
        }

        Throwable failed() throws Exception {
            joined(builder);
            var failure=assertThrows(ExecutionException.class,task::get);
            try(var files=Files.list(stage)) { assertTrue(files.findAny().isEmpty(),"Incomplete output"); }
            return failure.getCause();
        }

        @Override public void close() throws InterruptedException {
            gate.release.countDown();
            if(builder.isAlive()) builder.interrupt();
            joined(builder);
            gate.drained();
        }
    }

    @Test void cancelDuringBuild() throws Exception {
        for(int i=0;i<30;i++) {
            try(var run=new Run("cancel-"+i,new Gate(1+i%2),Duration.ofSeconds(30),null)) {
                run.gate.ready();
                run.builder.interrupt();
                assertInstanceOf(CancellationException.class,run.failed());
                assertTrue(run.interruptRestored);
            }
        }
    }

    @Test void cancelAfterProgressReleasesAlreadyRetainedProducts() throws Exception {
        var gate=new Gate(2) {
            @Override public void update(int done,int total,String id) { Thread.currentThread().interrupt(); }
        };
        gate.release.countDown();
        try(var run=new Run("progress",gate,Duration.ofSeconds(30),null)) {
            assertInstanceOf(CancellationException.class,run.failed());
            assertTrue(run.interruptRestored);
        }
    }

    @Test void concurrentBuildCancellationKeepsPeerCacheAndPublishedFiles() throws Exception {
        var cache=root.resolve("cache");
        var options=new PackBuilder.Options(2,900,Duration.ofSeconds(90),256L<<20,cache);
        var previous=root.resolve("published");
        var first=PackBuilder.build(sample(),previous,options,null);
        try(var other=new Run("successful",new Gate(2),options.timeout(),cache)) {
            other.gate.ready();
            try(var run=new Run("cancelled",new Gate(2),options.timeout(),cache)) {
                run.gate.ready();
                assertEquals(other.gate.workers.getFirst().getName(),run.gate.workers.getFirst().getName());
                run.builder.interrupt();
                assertInstanceOf(CancellationException.class,run.failed());
            }
            assertTrue(other.gate.workers.stream().allMatch(Thread::isAlive));
            other.gate.release.countDown();
            var built=other.task.get(30,TimeUnit.SECONDS);
            assertEquals(first.models(),built.models());
            assertEquals(first.models().size(),built.cacheHits());
            for(var name:PackBuilder.ARTIFACTS) assertEquals(-1,Files.mismatch(previous.resolve(name),other.stage.resolve(name)));
            PackBuilder.verify(previous,options.target());
            PackBuilder.verify(other.stage,options.target());
        }
    }

    @Test void workerFailureReachesCallerAndReleasesPool() throws Exception {
        var failure=new IllegalStateException("Injected worker failure");
        var gate=new Gate(1) {
            @Override public void entered(Budget budget) { super.entered(budget); throw failure; }
        };
        try(var run=new Run("failure",gate,Duration.ofSeconds(30),null)) {
            gate.ready();
            gate.release.countDown();
            assertSame(failure,run.failed());
            assertFalse(run.interruptRestored);
        }
    }

    @Test void timeoutWhileWaitingForWorkersReleasesReservations() throws Exception {
        try(var run=new Run("timeout",new Gate(2),Duration.ofSeconds(2),null)) {
            run.gate.ready();
            var cancelled=assertInstanceOf(CancellationException.class,run.failed());
            assertEquals("Build timed out",cancelled.getMessage());
            assertFalse(run.interruptRestored);
        }
    }
}

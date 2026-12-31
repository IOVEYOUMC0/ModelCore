package lab.modelcore.pack;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import lab.modelcore.checks.TestWorkspace;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.Inputs;
import lab.modelcore.compiler.ModelReader;
import lab.modelcore.compiler.NativeBank;
import lab.modelcore.compiler.NativeModel;
import lab.modelcore.compiler.NativeRig;
import lab.modelcore.compiler.Product;
import lab.modelcore.compiler.Scene;
import lab.modelcore.composer.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.pack.PackBuilder.*;
import static org.junit.jupiter.api.Assertions.*;

/** Separately exercise catalog quotas and the full production path for short, timed actions. */
class AnimationBankTest {
    @TempDir Path root;
    Path gallery, actions;

    @BeforeEach void fixture() throws IOException {
        Path pack=Files.createDirectory(root.resolve("pack"));
        gallery=pack.resolve("gallery.json");
        actions=pack.resolve("bank.animation.json");
        Files.writeString(pack.resolve("bank.geo.json"),"""
            {"format_version":"1.12.0","minecraft:geometry":[{
              "description":{"identifier":"geometry.bank","texture_width":16,"texture_height":16},
              "bones":[
                {"name":"body","pivot":[0,0,0],"cubes":[{"origin":[-1,0,-1],"size":[2,2,2],"uv":[0,0]}]},
                {"name":"tip","parent":"body","pivot":[0,2,0],
                 "cubes":[{"origin":[-1,2,-1],"size":[1,1,1],"uv":[0,8]}]}
              ]}]}
            """);
        var image=new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<16;y++) for(int x=0;x<16;x++) image.setRGB(x,y,0x2288ff);
        assertTrue(ImageIO.write(image,"png",pack.resolve("bank.png").toFile()));
    }

    private static Map<String,Object> model(String id,boolean dual) {
        var row=map("file","pack/bank.geo.json","id",id,"name","Bank");
        if(dual) row.put("native_variant","motion");
        return row;
    }

    private List<Model> scanRows(List<?> entries) throws IOException {
        Files.writeString(gallery,compactJson(entries));
        return scan(root,Options.defaults());
    }

    @Test void capacityCountsSourcesBeforeExpandingNativeVariants() throws Exception {
        var entries=new ArrayList<Map<String,Object>>();
        for(int i=0;i<257;i++) entries.add(model("m"+i,i<254));
        var small=scanRows(entries);
        assertEquals(511,small.size());
        entries.add(model("M257",true));
        var large=scanRows(entries);
        assertEquals(513,large.size());
        assertEquals(513,large.stream().map(Model::tag).distinct().count());
        var ids=large.stream().map(Model::tag).toList();
        assertTrue(ids.containsAll(List.of("m257","m257.native")));
        assertEquals(ids,scanRows(entries).stream().map(Model::tag).toList());
        while(entries.size()<512) entries.add(model("m"+entries.size(),false));
        assertEquals(512+255,scanRows(entries).size());
        entries.add(model("m512",false));
        var failure=assertThrows(IllegalArgumentException.class,()->scanRows(entries));
        assertTrue(failure.getMessage().contains("512"),failure::getMessage);
    }

    @Test void expandedNamesAndPhysicalBudgetFailDuringDiscovery() throws Exception {
        for(var entries:List.of(
            List.of(model("a".repeat(65),false)),
            List.of(model("b".repeat(58),true)),
            List.of(model("Example",false),model("EXAMPLE",false)),
            List.of(model("pair",true),model("PAIR.Native",false))))
            assertThrows(IllegalArgumentException.class,()->scanRows(entries));
        var pages=model("paged",true);
        pages.put("clip_page_size",1);
        pages.put("import_clips",List.of("a","b"));
        assertThrows(IllegalArgumentException.class,()->scanRows(List.of(pages,model("paged.p2",false))));
        var entries=new ArrayList<Map<String,Object>>();
        for(int i=0;i<257;i++) {
            var entry=model("many"+i,true);
            entry.put("clip_page_size",1);
            entry.put("import_clips",List.of("a","b","c","d","e","f","g","h"));
            entries.add(entry);
        }
        var failure=assertThrows(IllegalArgumentException.class,()->scanRows(entries));
        assertTrue(failure.getMessage().contains("physical"),failure::getMessage);
    }

    private static String name(int index) { return String.format(Locale.ROOT,"action_%03d",index+1); }

    private void source(int count,boolean dual,boolean paged) throws IOException {
        var source=map();
        // First pose is nonzero. The child needs an independent part only from page two onward.
        for(int i=0;i<count;i++) {
            var bones=map("body",map("position",List.of(0,3+i/8.,0)));
            if(i>=16) bones.put("tip",map("position",List.of(0,2,0)));
            source.put(name(i),map("animation_length",.5,"loop",true,"bones",bones));
        }
        Files.writeString(actions,json(map("animations",source)));
        var entry=model("bank",dual);
        if(!dual) {
            entry.put("backend","native");
            entry.put("native_motion",true);
        }
        entry.put("animations","all");
        if(paged) entry.put("clip_page_size",16);
        Files.writeString(gallery,json(List.of(entry)));
    }

    private Options options(boolean dual) {
        return new Options(2,900,Duration.ofMinutes(1),256L<<20,root.resolve("cache"),
            dual?Profile.MIXED:Profile.NATIVE_ONLY);
    }

    @Test void legacyLimitRejectsUnpagedSeventeenthActionAndPreservesPreviousBuild() throws Exception {
        source(16,false,false);
        var previous=root.resolve("previous");
        build(root,previous,options(false),null);
        source(17,false,false);
        var stage=root.resolve("rejected");
        var failure=assertThrows(IllegalArgumentException.class,()->build(root,stage,options(false),null));
        assertTrue(failure.getMessage().contains("16"),failure::getMessage);
        try(var files=Files.list(stage)) { assertTrue(files.findAny().isEmpty()); }
        verify(previous);
    }

    @Test void exportedPagesKeepWireSlotsCommonBindAndPartition() throws Exception {
        for(int count:List.of(16,17,32,120)) {
            boolean dual=count==17 || count==120;
            source(count,dual,true);
            var options=options(dual);
            var output=root.resolve("library-"+count);
            var built=build(root,output,options,null);
            verify(output,options.target());
            int pages=Math.ceilDiv(count,16);
            assertEquals(pages*(dual?2:1),built.models().size());
            var report=list(Json.parse(Files.readString(output.resolve(REPORT))));
            assertEquals(built.models().size(),report.size());
            var received=new ArrayList<String>();
            try(var zip=new ZipFile(output.resolve(PACK).toFile())) {
                for(int page=0;page<pages;page++) {
                    String base=page==0?"bank":"bank.p"+(page+1);
                    String id=dual?base+".native":base;
                    var row=find(report,id);
                    var clips=rows(row,"animations");
                    assertEquals(page+1,integer(row.get("clip_page")));
                    assertEquals(Math.min(16,count-page*16),clips.size());
                    if(dual) {
                        var ray=find(report,base);
                        assertEquals(id,ray.get("native_variant"));
                        assertNotNull(zip.getEntry("assets/modelcore/items/"+base+".json"));
                        assertEquals(names(clips),names(rows(ray,"animations")));
                    }
                    var rig=NativeRig.read(row);
                    assertEquals(count>16?2:1,rig.groups(),"later clips must also split the first page");
                    for(int part=0;part<rig.groups();part++) {
                        String ref=NativeRig.path(id,part);
                        assertNotNull(zip.getEntry("assets/modelcore/items/"+ref+".json"));
                        assertNotNull(zip.getEntry("assets/modelcore/models/item/"+ref+".json"));
                        for(int slot=0;slot<clips.size();slot++) {
                            int index=page*16+slot;
                            var pose=new float[10];
                            rig.pose(slot,part,0,pose);
                            double local=rig.cubes(part).contains(1) && index>=16?2:0;
                            // Author Y translation relative to the bank's three-pixel bind pose.
                            assertEquals((index/8.+local)/16.,pose[1],1e-6,
                                "action="+(index+1)+" part="+part);
                            assertEquals(1,Math.abs(pose[6]),1e-6);
                            assertEquals(1,pose[7],1e-6);
                        }
                    }
                    received.addAll(names(clips));
                }
            }
            assertEquals(IntStream.range(0,count).mapToObj(AnimationBankTest::name).toList(),received);
            var warm=root.resolve("warm-"+count);
            assertEquals(built.models().size(),build(root,warm,options,null).cacheHits());
            for(var file:ARTIFACTS) assertEquals(-1,Files.mismatch(output.resolve(file),warm.resolve(file)),file);
        }
    }

    @Test void batchesResolveOwnersByIdEvenWhenCatalogOrderChanges() throws Exception {
        var paged=model("p",true);
        paged.put("clip_page_size",1);
        paged.put("import_clips",List.of("a","b"));
        var models=scanRows(List.of(paged,model("x",true),model("literal.native",false)));
        var shuffled=List.of(3,5,6,0,4,1,2).stream().map(models::get).toList();
        assertEquals(List.of(List.of(3,5,6,0),List.of(4,1),List.of(2)),batches(shuffled));
        paged.put("import_clips",List.of("jump","Jump"));
        assertThrows(IllegalArgumentException.class,()->scanRows(List.of(paged)));
    }

    @Test void cumulativeBudgetsCountEveryPageIncludingControlTracks() {
        var costs=new ClipBank.Cost();
        var row=map("native_motion",map(),"native_samples",NativeRig.MAX_BONE_SAMPLES,
            "native_sampled_bones",1,"input_cubes",4);
        costs.count("x",row);
        row.put("native_samples",1);
        assertThrows(IllegalArgumentException.class,()->costs.count("x.p2",row));
        var tracks=new ClipBank.Cost();
        var text=java.util.Base64.getEncoder().withoutPadding().encodeToString(new byte[NativeRig.MAX_TRACK_BYTES/4]);
        row.put("native_motion",map("tracks",List.of(text),"controls",map("tracks",List.of(text))));
        tracks.count("x",row);
        tracks.count("x.p2",row);
        assertThrows(IllegalArgumentException.class,()->tracks.count("x.p3",row));
    }

    @Test void pagedMotionSharesControlsAndLodWithoutRepeatingPrimaryOverrides() throws Exception {
        source(17,true,true);
        var file=gallery.resolveSibling("bank.geo.json");
        var doc=obj(Json.parse(Files.readString(file)));
        var geometry=obj(rows(doc,"minecraft:geometry").getFirst());
        rows(geometry,"bones").add(map("name","detail","parent","body","pivot",List.of(0,0,0),
            "cubes",List.of(map("origin",List.of(2,0,0),"size",List.of(1,1,1),"uv",List.of(0,0)))));
        Files.writeString(file,json(doc));
        var entry=obj(list(Json.parse(Files.readString(gallery))).getFirst());
        entry.put("runtime_bones",List.of("tip"));
        entry.put("geometry_lod",map("enabled",true,"hysteresis",1,
            "levels",List.of(map("distance",12,"exclude",List.of("detail")))));
        entry.put("duration",.25);
        entry.put("layers",List.of(name(1)));
        Files.writeString(gallery,json(List.of(entry)));
        var options=options(true);
        var output=root.resolve("bank");
        build(root,output,options,null);
        verify(output,options.target());
        var report=list(Json.parse(Files.readString(output.resolve(REPORT))));
        var first=find(report,"bank.native");
        var last=find(report,"bank.p2.native");
        assertEquals(.25,get(obj(rows(first,"animations").getFirst()),"seconds",-1));
        assertEquals(.5,get(obj(rows(last,"animations").getFirst()),"seconds",-1));
        assertEquals(List.of(),rows(sub(first,"import"),"dependencies"));
        assertEquals(List.of(),rows(sub(last,"import"),"dependencies"));
        var a=NativeRig.read(first);
        var b=NativeRig.read(last);
        assertTrue(a.controls().compatible(b.controls()));
        for(var row:List.of(first,last)) {
            var levels=NativeLod.read(str(row,"id",""),row,NativeRig.read(row)).levels();
            assertEquals(2,levels.size());
            assertTrue(levels.getFirst().faces()>levels.getLast().faces());
        }
        var preview=root.resolve("preview");
        build(root,preview,options,null,null,"bank.p2.native",false);
        verify(preview,options.target());
        var previewRows=list(Json.parse(Files.readString(preview.resolve(REPORT))));
        assertEquals(2,previewRows.size());
        var selected=find(previewRows,"bank.p2.native");
        assertTrue(flag(sub(selected,"clip_bank"),"preview",false));
        assertEquals(last.get("native_motion"),selected.get("native_motion"));

        // Re-sign the edited metadata. Failures must come from semantic checks.
        sub(first,"clip_bank").put("version",99);
        rejects(output,report,"clip bank");
        sub(first,"clip_bank").put("version",1);
        var parts=rows(sub(last,"native_motion"),"parts");
        java.util.Collections.swap(parts,0,1);
        rejects(output,report,"bind or groups");
        java.util.Collections.swap(parts,0,1);
        var catalog=Files.readAllLines(output.resolve(CATALOG));
        Files.write(output.resolve(CATALOG),catalog.subList(0,2));
        rejects(output,report.subList(0,2),"Incomplete clip bank");
    }

    @Test void legacyNativePageTargetsPreservePartsAndStandaloneExport() throws Exception {
        source(17,false,true);
        for(var target:List.of(PackTarget.MC_1_21_5,PackTarget.MC_1_21_11)) {
            var options=new Options(1,900,Duration.ofMinutes(1),256L<<20,null,Profile.NATIVE_ONLY,target);
            var output=root.resolve("legacy-"+target.client());
            var result=build(root,output,options,null);
            verify(output,target);
            var zip=root.resolve("standalone-"+target.client()+".zip");
            assertEquals(result.models(),buildNativeOnly(root,zip,options,null).models());
            try(var packaged=new ZipFile(output.resolve(PACK).toFile());var standalone=new ZipFile(zip.toFile())) {
                for(String id:result.models()) for(int group=0;group<2;group++) {
                    String path=PREFIX+"items/"+NativeRig.path(id,group)+".json";
                    assertEquals(zipJson(packaged,path),zipJson(standalone,path));
                }
            }
        }
    }

    @Test void lastPageMayConsistOfOneUntimedPoseWhenTheBankContainsMotion() throws Exception {
        source(17,false,true);
        var library=obj(Json.parse(Files.readString(actions)));
        sub(library,"animations").put(name(16),map());
        Files.writeString(actions,json(library));
        var output=root.resolve("last-pose");
        build(root,output,options(false),null);
        verify(output);
        var report=list(Json.parse(Files.readString(output.resolve(REPORT))));
        var last=find(report,"bank.p2");
        assertEquals(0,integer(obj(rows(last,"animations").getFirst()).get("rate")));
        var rig=NativeRig.read(last);
        var pose=new float[10];
        rig.pose(0,0,0,pose);
        assertEquals(-3./16,pose[1],1e-6);
        Files.writeString(actions,json(map("animations",map("empty",map()))));
        var failure=assertThrows(IllegalArgumentException.class,
            ()->build(root,root.resolve("static-only"),options(false),null));
        assertTrue(failure.getMessage().contains("timed clip"),failure::getMessage);
    }

    private void controlledSource(int count) throws IOException {
        source(count,false,true);
        var entry=obj(list(Json.parse(Files.readString(gallery))).getFirst());
        entry.put("runtime_bones",List.of("tip"));
        Files.writeString(gallery,json(List.of(entry)));
    }

    @Test void sharedLayoutSurvivesPartialCacheHitsAndReleasesOnFailureOrCancellation() throws Exception {
        controlledSource(33);
        var options=options(false);
        var models=scan(root,options);
        var first=models.getFirst();
        var next=models.get(1);
        for(boolean cancel:List.of(false,true)) {
            var budget=new Budget(Duration.ofSeconds(30),128L<<20);
            try(var scope=budget.enter();var input=new Inputs(root,budget)) {
                var scene=new ModelReader(input,input.local(input.root,first.file()),first.options()).load();
                long initial=budget.reserved();
                var bank=new NativeBank(scene,budget);
                try(bank) {
                    bank.compile(first.tag(),first.options(),false);
                    assertTrue(budget.reserved()>initial);
                    if(cancel) {
                        budget.cancel();
                        assertThrows(java.util.concurrent.CancellationException.class,
                            ()->bank.compile(next.tag(),next.options(),false));
                    } else {
                        var altered=new java.util.LinkedHashMap<>(next.options());
                        altered.put("runtime_bones",List.of("body"));
                        assertThrows(IllegalArgumentException.class,()->bank.compile(next.tag(),altered,false));
                    }
                }
                assertEquals(initial,budget.reserved());
                assertThrows(IllegalArgumentException.class,()->bank.compile(next.tag(),next.options(),false));
            }
            assertEquals(0,budget.reserved());
        }
        var preview=root.resolve("preview");
        assertEquals(0,build(root,preview,options,null,null,first.tag(),false).cacheHits());
        var mixed=root.resolve("one-hit");
        assertEquals(1,build(root,mixed,options,null).cacheHits());
        var cold=root.resolve("cold");
        var fresh=new Options(1,900,Duration.ofMinutes(1),256L<<20,null,Profile.NATIVE_ONLY);
        assertEquals(0,build(root,cold,fresh,null).cacheHits());
        var warm=root.resolve("warm");
        assertEquals(3,build(root,warm,options,null).cacheHits());
        for(String name:ARTIFACTS) {
            assertEquals(-1,Files.mismatch(cold.resolve(name),mixed.resolve(name)),name);
            assertEquals(-1,Files.mismatch(cold.resolve(name),warm.resolve(name)),name);
        }
    }

    /** Manual microbenchmark. Excludes input, archive I/O and comparison. No CI timing assertions. */
    public static final class Benchmark {
        private String reference;
        private long encode(Scene scene,List<Model> pages,Budget budget,boolean shared) {
            long start=System.nanoTime();
            var products=new ArrayList<Product>();
            try(var bank=new NativeBank(scene,budget)) {
                for(var page:pages) products.add(shared?bank.compile(page.tag(),page.options(),false):
                    NativeModel.compile(page.tag(),scene,page.options(),budget,false));
            }
            long elapsed=System.nanoTime()-start;
            String content=compactJson(products.stream().map(p->List.of(p.model(),p.item(),p.report())).toList());
            if(reference==null) reference=content;
            else assertEquals(reference,content);
            return elapsed;
        }
        public static void main(String[] args) throws Exception {
            var benchmark=new Benchmark();
            var budget=new Budget(Duration.ofMinutes(3),256L<<20);
            try(var workspace=new TestWorkspace("modelcore-bank-");var scope=budget.enter()) {
                var sample=new AnimationBankTest();
                sample.root=workspace.path();
                sample.fixture();
                sample.controlledSource(120);
                var pages=scan(sample.root,sample.options(false));
                var first=pages.getFirst();
                try(var input=new Inputs(sample.root,budget)) {
                    var scene=new ModelReader(input,input.local(input.root,first.file()),first.options()).load();
                    var isolated=new ArrayList<Long>();
                    var shared=new ArrayList<Long>();
                    for(int i=-4;i<11;i++) {
                        boolean reverse=(i&1)!=0;
                        long a=benchmark.encode(scene,pages,budget,reverse);
                        long b=benchmark.encode(scene,pages,budget,!reverse);
                        if(i>=0) {
                            isolated.add(reverse?b:a);
                            shared.add(reverse?a:b);
                        }
                    }
                    isolated.sort(null);
                    shared.sort(null);
                    System.out.printf(Locale.ROOT,
                        "Java %s, 120 clips, %d pages, 4 warmup + 11 pairs, median isolated %.3f ms, shared %.3f ms%n",
                        Runtime.version(),pages.size(),isolated.get(5)/1e6,shared.get(5)/1e6);
                }
            }
            assertEquals(0,budget.reserved());
        }
    }

    private static void rejects(Path output,List<?> report,String why) throws IOException {
        Files.writeString(output.resolve(REPORT),json(report));
        Files.writeString(output.resolve(RECEIPT),json(receipt(output,PackTarget.MC_26_3)));
        var error=assertThrows(IOException.class,()->verify(output));
        assertTrue(error.getMessage().contains(why),error::getMessage);
    }

    private static List<String> names(List<Object> clips) {
        return clips.stream().map(raw->str(obj(raw),"name","")).toList();
    }

    private static Map<String,Object> find(List<Object> report,String id) {
        return report.stream().map(lab.modelcore.compiler.Data::obj)
            .filter(row->id.equals(row.get("id"))).findFirst().orElseThrow();
    }
}

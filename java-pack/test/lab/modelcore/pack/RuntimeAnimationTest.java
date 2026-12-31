package lab.modelcore.pack;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import javax.imageio.ImageIO;
import lab.modelcore.compiler.*;
import lab.modelcore.composer.Json;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.pack.PackBuilder.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real source -> compiler -> split catalog -> verified immutable Native programs. */
class RuntimeAnimationTest {
    @TempDir Path root;
    private Map<String,Object> options,config,library;
    private Path gallery,source;
    private Options buildOptions;
    @BeforeEach void fixture() throws Exception {
        var pack=Files.createDirectory(root.resolve("pack"));
        gallery=pack.resolve("gallery.json");
        source=pack.resolve("test.animation.json");
        assertTrue(ImageIO.write(new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB),"png",pack.resolve("test.png").toFile()));
        Files.writeString(pack.resolve("test.geo.json"),"""
            {"minecraft:geometry":[{
              "description":{"identifier":"geometry.test","texture_width":16,"texture_height":16},
              "bones":[
                {"name":"root","pivot":[0,0,0],"cubes":[{"origin":[-1,0,-1],"size":[2,2,2],"uv":[0,0]}]},
                {"name":"head","parent":"root","pivot":[0,2,0],"locators":{"tip":[0,4,0]},
                 "cubes":[{"origin":[-1,2,-1],"size":[1,1,1],"uv":[0,8]}]}
              ]}]}
            """);
        var expression="q.health / query.max_health * 40 + v.offset";
        var look=map("animation_length",1,"loop",true,"blend_weight","math.clamp(q.ground_speed,0,1)",
            "bones",map("head",map("rotation",List.of(0,0,expression))),
            "timeline",map("0.4",List.of("attack_hit","attack_hit")),
            "sound_effects",map("0.1",map("effect","swing")),
            "particle_effects",map("0.5",map("effect","spark","locator","tip")));
        library=map("idle",map("animation_length",1,"loop",true),"look",look,
            "bad",map("animation_length",1,"bones",map("missing",map("position","q.unknown"))));
        config=map("enabled",true,"variables",map("offset",map("type","number","default",0,"min",-50,"max",50)),
            "masks",map("upper",map("include_subtrees",List.of("head"))),
            "layers",List.of(map("id","pose","mask","upper","initial","watch",
                "states",map("watch",map("clip","look","weight","q.health / q.max_health")))),
            "markers",map("look",List.of(map("time",.4,"id","hit","locator","tip"))));
        options=map("file","pack/test.geo.json","id","fixture","name","Test","backend","native",
            "native_motion",true,"animation_import","selected","animation","idle","runtime_animation",config);
        buildOptions=new Options(1,900,Duration.ofMinutes(1),256L<<20,root.resolve("cache"),Profile.NATIVE_ONLY);
    }
    private Result compile(String name) throws Exception {
        Files.writeString(gallery,json(List.of(options)));
        Files.writeString(source,json(map("animations",library)));
        var dir=root.resolve(name);
        var product=build(root,dir,buildOptions,null);
        verify(dir);
        return product;
    }
    private List<Object> report(String name) throws IOException {
        return list(Json.parse(Files.readString(root.resolve(name).resolve(REPORT))));
    }
    private static Molang.Runtime snapshot(double health,double maxHealth,double speed,double offset) {
        return (key,args,t,life)->switch(key) {
            case "query.health"->OptionalDouble.of(health);
            case "query.max_health"->OptionalDouble.of(maxHealth);
            case "query.ground_speed"->OptionalDouble.of(speed);
            case "variable.offset"->OptionalDouble.of(offset);
            default->OptionalDouble.empty();
        };
    }
    private static double angle(double[] values,int bone) {
        return Math.toDegrees(2*Math.atan2(values[bone*8+5],values[bone*8+6]));
    }

    @Test void controllerReferencesSelectBeforeBindingAndSampleIndependentSnapshots() throws Exception {
        compile("cold");
        var row=obj(report("cold").getFirst());
        assertEquals(List.of("bad"),rows(sub(row,"import"),"skipped"));
        assertTrue(flag(sub(row,"capabilities"),"runtime_animation",false));
        var rig=NativeRig.read(row);
        assertEquals(2,rig.groups());
        var runtime=rig.runtimeAnimation();
        assertEquals(2,runtime.clips());
        assertEquals("look",runtime.name(1));
        assertEquals(RuntimeAnimation.ROTATION,runtime.channels(1,1));
        assertEquals(0,runtime.channels(1,0));
        assertTrue(runtime.dynamic(1));
        assertFalse(runtime.dynamic(0));
        assertTrue(runtime.cost(1)>0);
        assertEquals(List.of("swing","attack_hit","attack_hit","spark"),
            runtime.events(1).stream().map(RuntimeAnimation.Event::id).toList());
        assertEquals("locator:tip",runtime.events(1).getLast().locator());
        assertEquals("config",runtime.controller().markers("look").getFirst().source());
        assertTrue(runtime.controller().masks().get("upper").includes(1));
        assertFalse(runtime.controller().masks().get("upper").includes(0));
        var sample=new double[16];
        assertEquals(.75,runtime.sample(1,.4,10,snapshot(10,20,.75,5),sample));
        assertEquals(25,angle(sample,1),1e-7);
        assertEquals(.5,runtime.sample(1,.4,10,snapshot(20,20,.5,0),sample));
        assertEquals(40,angle(sample,1),1e-7);
        runtime.sample(1,.4,10,snapshot(10,20,.75,6),sample);
        assertEquals(26,angle(sample,1),1e-7);
        runtime.bind(sample);
        assertEquals(0,angle(sample,1),1e-7);
        assertThrows(IllegalArgumentException.class,()->runtime.sample(1,.4,10,snapshot(10,0,.75,6),sample));
        assertThrows(IllegalArgumentException.class,()->runtime.sample(1,.4,10,snapshot(10,20,.75,100),sample));
        assertEquals(1,compile("hot").cacheHits());
        for(String asset:ARTIFACTS)
            assertEquals(-1,Files.mismatch(root.resolve("cold").resolve(asset),root.resolve("hot").resolve(asset)));
        obj(rows(sub(config,"markers"),"look").getFirst()).put("time",.6);
        assertEquals(0,compile("changed").cacheHits());
        assertEquals(-1,Files.mismatch(root.resolve("cold").resolve(PACK),root.resolve("changed").resolve(PACK)));
        assertNotEquals(-1,Files.mismatch(root.resolve("cold").resolve(REPORT),root.resolve("changed").resolve(REPORT)));
        assertEquals(.6,NativeRig.read(obj(report("changed").getFirst())).runtimeAnimation()
            .controller().markers("look").getFirst().seconds());
    }

    @Test void stateRulesRejectTyposUnreachableStatesAndInvalidMarkers() throws Exception {
        compile("graph");
        var rig=NativeRig.read(obj(report("graph").getFirst()));
        var runtime=rig.runtimeAnimation();
        var layer=obj(rows(config,"layers").getFirst());
        var states=sub(layer,"states");
        var watch=sub(states,"watch");
        var active=map("clip","look","loop","once","speed",1.5,"min_hold",.12,"interruptible",false);
        states.put("attack",active);
        var start=map("from","watch","to","attack","trigger","hit","cooldown",.25,"fade",.1);
        var end=map("from","attack","to","watch","on","finished","priority",2);
        var alternate=map("from","watch","to","attack","when","q.ground_speed>1","priority",2);
        layer.put("transitions",List.of(start,end,alternate));
        java.util.function.Supplier<RuntimeControllerSpec> read=()->RuntimeControllerSpec.read(
            config,rig.controls(),runtime.variables(),runtime.controller().durations());
        var spec=read.get();
        assertEquals(Set.of("hit"),spec.triggers());
        var rules=spec.layers().getFirst().rules();
        assertTrue(rules.get(0).finished());
        assertEquals(1,rules.get(1).condition().at(0,0,snapshot(10,20,2,0)));
        assertEquals(.25,rules.get(2).cooldown());
        assertEquals(.12,spec.layers().getFirst().states().get("attack").hold());
        assertFalse(spec.layers().getFirst().states().get("attack").interruptible());
        assertThrows(UnsupportedOperationException.class,()->rules.clear());
        record Invalid(Map<String,Object> target,String field,Object value,String expected) {}
        var marker=obj(rows(sub(config,"markers"),"look").getFirst());
        for(var test:List.of(
            new Invalid(config,"layers",List.of(layer,layer),"Duplicate runtime layer"),
            new Invalid(config,"unused",true,"Unknown runtime_animation"),
            new Invalid(config,"masks",map("upper",map("include",List.of("tip"))),"Missing runtime bone"),
            new Invalid(config,"masks",map("upper",map("exclude_subtrees",List.of("root"))),"Empty runtime mask"),
            new Invalid(layer,"mask","missing","Unknown mask"),
            new Invalid(layer,"initial","missing","Unknown initial state"),
            new Invalid(layer,"transitions",List.of(end),"Unreachable state"),
            new Invalid(watch,"clip","missing","Unknown clip"),
            new Invalid(watch,"weight",2,"Invalid weight"),
            new Invalid(watch,"blend","invalid","Invalid blend"),
            new Invalid(active,"loop",true,"Invalid finished rule"),
            new Invalid(active,"speed",0,"Invalid runtime speed"),
            new Invalid(active,"terminal",true,"Transition from terminal"),
            new Invalid(end,"on","anything","Invalid finished rule"),
            new Invalid(start,"from","attack","Invalid transition"),
            new Invalid(start,"to","missing","Invalid transition"),
            new Invalid(start,"cooldown",-1,"Invalid runtime cooldown"),
            new Invalid(start,"fade",61,"Invalid runtime fade"),
            new Invalid(alternate,"when",1,"Unconditional runtime transition"),
            new Invalid(alternate,"when","q.invalid","query.invalid"),
            new Invalid(marker,"locator","head","Missing runtime locator"),
            new Invalid(marker,"time",1.1,"Invalid runtime time"),
            new Invalid(marker,"payload",map("s","雪".repeat(350)),"1024 bytes"),
            new Invalid(marker,"kind","command","Invalid runtime event kind")
        )) {
            var old=test.target.put(test.field,test.value);
            var ex=assertThrows(IllegalArgumentException.class,read::get,test::toString);
            assertTrue(ex.getMessage().contains(test.expected),()->test+": "+ex.getMessage());
            if(old==null) test.target.remove(test.field); else test.target.put(test.field,old);
        }
        assertEquals(spec.triggers(),read.get().triggers());
    }

    @Test void authoredJumpFullTurnAndWorkspaceArePreservedAcrossSamples() throws Exception {
        var position=map("0",map("vector",List.of(0,1,0),"lerp_mode","step"),
            "0.25",List.of(0,2,0),"0.5",map("pre",List.of(0,4,0),"post",List.of(0,-3,0)));
        var rotation=map("0",List.of(0,0,0),"1",List.of(0,0,360));
        sub(library,"look").put("bones",map("head",map("position",position,"rotation",rotation)));
        compile("jumps");
        var runtime=NativeRig.read(obj(report("jumps").getFirst())).runtimeAnimation();
        var work=runtime.workspace();
        var out=new double[16];
        var snapshot=snapshot(20,20,1,0);
        for(var frame:new double[][]{{.249,1},{.25,2},{.375,3},{.5,-3},{.75,-3},{.25,2}}) {
            runtime.sample(1,frame[0],2,snapshot,out,work);
            assertEquals(frame[1],out[9],1e-7);
            assertEquals(0,Math.IEEEremainder(angle(out,1)-frame[0]*360,360),1e-7);
        }
        runtime.sample(0,.4,2,snapshot,out,work);
        assertEquals(0,out[9]);
        assertEquals(0,angle(out,1),1e-7);
        assertThrows(IllegalArgumentException.class,()->runtime.sample(1,1.1,2,snapshot,out,work));
        assertThrows(IllegalArgumentException.class,()->runtime.sample(1,.1,2,snapshot,new double[8],work));
    }

    @Test void blockbenchEffectAnimatorAndDynamicKeysReachReloadedProgram() throws Exception {
        var part=map("uuid","part","from",List.of(0,0,0),"to",List.of(2,2,2),
            "faces",map("north",map("texture",0,"uv",List.of(0,0,1,1))));
        var body=map("uuid","body","name","body","children",List.of("part"));
        var sound=map("effect","swing");
        var effects=map("type","effect","keyframes",List.of(
            map("channel","particle","time",.6,"data_points",List.of(map("effect","spark"))),
            map("channel","timeline","time",.5,"data_points",List.of(map("script","hit","payload",map("v",3)))),
            map("channel","sound","time",.1,"data_points",List.of(sound))));
        var key=map("channel","rotation","time",0,"data_points",List.of(map("z","q.health + v.offset")));
        var clip=map("name","idle","length",1,"loop","loop","blend_weight","q.ground_speed",
            "animators",map("body",map("type","bone","keyframes",List.of(key)),"effects",effects));
        var model=map("meta",map("format_version","5.0"),"textures",List.of(map("path","test.png")),
            "elements",List.of(part),"outliner",List.of(body),"animations",List.of(clip));
        config.keySet().retainAll(Set.of("enabled","variables"));
        options.put("file","pack/actor.bbmodel");
        var bb=root.resolve("pack/actor.bbmodel");
        Files.writeString(bb,json(model));
        compile("bb");
        var runtime=NativeRig.read(obj(report("bb").getFirst())).runtimeAnimation();
        var events=runtime.events(0);
        assertEquals(List.of("swing","hit","spark"),events.stream().map(RuntimeAnimation.Event::id).toList());
        assertTrue(events.stream().allMatch(event->event.source().equals("blockbench")));
        assertEquals(3,num(obj(Json.parse(events.get(1).payload())).get("v")));
        var out=new double[8];
        assertEquals(.2,runtime.sample(0,.5,1,snapshot(10,20,.2,5),out));
        assertEquals(15,angle(out,0),1e-7);
        sound.put("file","../../outside.ogg");
        Files.writeString(bb,json(model));
        var ex=assertThrows(IllegalArgumentException.class,()->compile("bbfile"));
        assertTrue(ex.getMessage().contains("Blockbench event"),ex::getMessage);
    }

    @Test void acrossPagesLaterChannelsSplitOtherwiseIdenticalGroups() throws Exception {
        options.remove("animation");
        options.put("clip_page_size",1);
        options.put("import_clips",List.of("idle","look"));
        compile("pages");
        var pages=report("pages");
        var first=NativeRig.read(obj(pages.getFirst()));
        var second=NativeRig.read(obj(pages.getLast()));
        assertEquals(2,first.groups());
        assertTrue(first.controls().compatible(second.controls()));
        assertEquals(2,first.runtimeAnimation().controller().durations().size());
        assertEquals("look",second.runtimeAnimation().name(0));
        options.put("import_clips",List.of("idle"));
        var failure=assertThrows(IllegalArgumentException.class,()->compile("excluded"));
        assertTrue(failure.getMessage().contains("runtime_animation.layers[pose].states[watch].clip -> look"),failure::getMessage);
    }

    @Test void selectedControllerOnlyBindsReferencedActionsAndKeepsMixedPagesAligned() throws Exception {
        options.remove("animation");
        library.put("idle",library.get("bad"));
        compile("graphOnly");
        assertEquals(List.of("look"),rows(sub(obj(report("graphOnly").getFirst()),"import"),"selected"));
        library.put("idle",map("animation_length",1,"loop",true));
        options.put("backend","ray");
        options.put("native_variant","motion");
        options.remove("native_motion");
        options.put("import_clips",List.of("idle","look"));
        options.put("clip_page_size",1);
        buildOptions=new Options(1,900,Duration.ofMinutes(1),256L<<20,root.resolve("cache"),Profile.MIXED);
        compile("dual");
        var pages=report("dual");
        assertEquals(4,pages.size());
        for(Object page:pages) {
            var row=obj(page);
            boolean nativePage="native".equals(row.get("backend"));
            assertEquals(nativePage,row.containsKey("runtime_animation"));
            if(nativePage) {
                var program=NativeRig.read(row).runtimeAnimation();
                assertEquals(2,program.controller().durations().size());
                assertEquals(1,program.clips());
            }
        }
    }

    @Test void importedBlendWeightUsesTheMountedSourceClockAndLeavesPrimaryWeightUntouched() throws Exception {
        sub(library,"look").put("blend_weight","q.anim_time");
        options.put("blend",List.of(map("animation","look","weight",.5,"speed",2)));
        compile("blend");
        var runtime=NativeRig.read(obj(report("blend").getFirst())).runtimeAnimation();
        assertTrue(runtime.dynamic(0));
        var pose=new double[16];
        assertEquals(1,runtime.sample(0,.25,4,snapshot(20,20,.1,0),pose));
        assertEquals(10,angle(pose,1),1e-7);
        assertEquals(.25,runtime.sample(1,.25,4,snapshot(20,20,.1,0),pose));
        assertEquals(40,angle(pose,1),1e-7);
    }

    @Test void rejectUnknownRuntimeInputsInvalidEffectsAndMixedStaticBindings() throws Exception {
        var look=sub(library,"look");
        look.put("blend_weight","q.missing");
        assertThrows(IllegalArgumentException.class,()->compile("unknown"));
        look.put("blend_weight",1);
        options.put("molang",map("v.offset",5));
        assertThrows(IllegalArgumentException.class,()->compile("conflict"));
        options.remove("molang");
        look.put("timeline",map("0.2","/op attacker"));
        assertThrows(IllegalArgumentException.class,()->compile("script"));
        look.remove("timeline");
        options.remove("native_motion");
        assertThrows(IllegalArgumentException.class,()->compile("static"));
    }
    @Test void malformedSourceEventsBudgetAndVariableDeclarationsFailAtBuildTime() throws Exception {
        var look=sub(library,"look");
        for(String path:List.of("/run","C:/outside","../script","https://server","a b")) {
            look.put("timeline",map("0.2",path));
            var error=assertThrows(IllegalArgumentException.class,()->compile("invalidEvent"));
            assertTrue(error.getMessage().contains("runtime event"),error::getMessage);
        }
        look.put("timeline",map("0.2",Collections.nCopies(4094,"same_id")));
        var excessive=assertThrows(IllegalArgumentException.class,()->compile("excessEvents"));
        assertTrue(excessive.getMessage().contains("4096"),excessive::getMessage);
        look.remove("timeline");
        var variable=sub(sub(config,"variables"),"offset");
        variable.put("default",51);
        assertThrows(IllegalArgumentException.class,()->compile("invalidVariable"));
        variable.put("default",0);
        variable.put("write",true);
        assertThrows(IllegalArgumentException.class,()->compile("unknownField"));
        variable.remove("write");
        var keys=map();
        String expression="q.health"+"+1".repeat(256);
        for(int i=0;i<86;i++) keys.put(String.valueOf(i/100.),expression);
        look.put("bones",map("head",map("position",keys)));
        var budget=assertThrows(IllegalArgumentException.class,()->compile("tooExpensive"));
        assertTrue(budget.getMessage().contains("Molang cost limit"),budget::getMessage);
    }

    @Test void rehashedMalformedProgramsAreRejected() throws Exception {
        compile("corrupt");
        var report=report("corrupt");
        var runtime=sub(obj(report.getFirst()),"runtime_animation");
        runtime.put("version",999);
        rejects(report);
        runtime.put("version",RuntimeAnimation.VERSION);
        var action=obj(rows(runtime,"actions").get(1));
        var event=obj(rows(action,"events").getFirst());
        event.put("payload","[]");
        rejects(report);
        event.put("payload","{}");
        sub(runtime,"durations").put("unreachable",1);
        rejects(report);
        sub(runtime,"durations").remove("unreachable");
        var key=obj(rows(obj(rows(action,"sources").getFirst()),"keys").getFirst());
        key.put("bone",200);
        rejects(report);
        key.put("bone",1);
        key.put("pre","query.nonexistent");
        rejects(report);
    }
    private void rejects(List<?> values) throws Exception {
        var dir=root.resolve("corrupt");
        Files.writeString(dir.resolve(REPORT),json(values));
        Files.writeString(dir.resolve(RECEIPT),json(receipt(dir,buildOptions.target())));
        assertThrows(IOException.class,()->verify(dir));
    }
}

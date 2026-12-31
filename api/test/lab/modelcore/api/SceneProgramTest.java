package lab.modelcore.api;

import example.SceneLesson;
import java.io.*;
import java.util.*;
import lab.modelcore.composer.SceneDocument;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SceneProgramTest {
    private static final String SAMPLE="""
        {"version":1,"id":"demo:machine","duration":120,"backend":"ray",
         "models":{"base":{"model":"lab:press","viewport":"left"},
                   "gear":{"model":"lab:press","parent":"base","visible":false,"viewport":"right"}},
         "parameters":{"rpm":{"min":-32,"max":32,"default":0,"unit":"rpm"}},
         "timeline":[
          {"tick":0,"action":"move","target":"base","to":[4,0,0],"duration":40},
          {"tick":0,"action":"rotate","target":"gear","to":[0,180,0],"duration":60},
          {"tick":0,"action":"play","target":"base","clip":"idle","duration":120},
          {"tick":5,"action":"show","target":"gear","step":"demo:gears"},
          {"tick":6,"action":"highlight","target":"gear","anchor":"axle","color":"#37ccff"},
          {"tick":10,"action":"annotate","target":"gear","anchor":"axle","key":"tip","text":"Input"},
          {"tick":11,"action":"hint","key":"warn","text":"Turn"},
          {"tick":12,"action":"item","target":"base","item":"demo:ingot"},
          {"tick":20,"action":"focus","target":"gear","anchor":"axle","duration":20},
          {"tick":20,"action":"parameter","target":"gear","key":"rpm","value":-16},
          {"tick":20,"action":"parameter","target":"gear","key":"rpm","value":32},
          {"tick":21,"action":"parameter","target":"gear","key":"rpm","value":1,"priority":-1},
          {"tick":30,"action":"camera","to":[45,20,1],"duration":10},
          {"tick":50,"action":"overview","from":[45,20,1],"duration":10},
          {"tick":60,"action":"wait_for_input","key":"ask","text":"Click","zh":"继续"},
          {"tick":61,"action":"hide","target":"gear"}]}
        """;

    @Test void sameFileAcrossRuntimeAndViews() {
        var doc=SceneDocument.parse("fixture.json",SAMPLE);
        doc.validate(id->new SceneDocument.Resource("ray",Set.of("idle"),Set.of("axle"),Set.of("left","right")));
        var program=new SceneProgram(doc);
        var state=program.timeline().sample(30);
        assertEquals(32,program.parameter(state,"gear","rpm"));
        assertEquals(0,program.parameter(state,"base","rpm"));
        assertEquals("demo:ingot",program.node(state,"base").item());
        assertEquals(.5,program.node(state,"gear").focus());
        assertEquals("Input",program.node(state,"gear").arrow(Locale.ROOT).orElseThrow().label());
        assertEquals("Turn",program.prompts(0,30).getFirst().text(Locale.ROOT));
        assertTrue(program.prompts(30,0).isEmpty());
        assertEquals(45,program.camera(program.timeline().sample(40)).yaw());
        assertEquals(0,program.camera(program.timeline().sample(60)).yaw());
        var page=program.menu(state,program.camera(state));
        assertEquals(1,page.panels().size());
        assertEquals(.25,page.phase());
        assertEquals(Components.Color.CYAN,page.panels().getFirst().highlight().color());
        assertEquals(.5,page.panels().getFirst().viewport().focus());
        try(var instance=program.scene().instantiate();var session=program.timeline().play(0,false)) {
            var frames=new ArrayList<ModelScene.Frame>();
            try(var view=instance.observe((node,cam)->frames.add(node))) {
                program.apply(instance,state);
                view.camera(program.camera(state));
                assertEquals(2,instance.flush());
                assertEquals(3,frames.getLast().world().x(),1e-6);
                assertEquals(32,frames.getLast().sample().inputs().get("rpm"));
                program.apply(instance,state);
                assertEquals(0,instance.flush());
                assertEquals("继续",program.caption(session.advance(100),Locale.CHINESE));
                session.resume(100);
                assertFalse(program.node(session.advance(101),"gear").visible());
            }
        }
    }

    @Test void menuValidatesLateVisibilityAndControlsBeforeReplacement() {
        var index=new Components.Index(List.of(new BoneNode("visual:axle","id","axle",-1,false,false)),List.of(1));
        var details=new ModelDetails("ray",Set.of("menu_phase"),new ModelDetails.Bounds(0,0,0,1,1,1),
            "r1","p",0,List.of(),index,List.of("left","right"),Map.of(
                "left",new ModelDetails.MenuRegion(0,0,80,90),"right",new ModelDetails.MenuRegion(82,0,162,90)));
        var program=new SceneProgram(SceneDocument.parse("valid.json",SAMPLE));
        program.validatePanels(id->details);
        var view=program.menu(program.timeline().sample(15),ModelScene.Camera.PRODUCT);
        var gear=view.panels().getFirst();
        assertEquals(67.5,gear.camera().yaw());
        assertEquals(Components.Query.tree("axle"),gear.viewport().target());
        assertEquals(MenuClock.Rate.PAUSED,view.clock().rate());
        var conflict=new SceneProgram(SceneDocument.parse("overlap.json",SAMPLE.replace("\"right\"","\"left\"")));
        var error=assertThrows(IllegalArgumentException.class,()->conflict.validatePanels(id->details));
        assertTrue(error.getMessage().contains("tick 5.0") && error.getMessage().contains("overlap.json"));
        var visual=SceneDocument.parse("visual.json",SAMPLE.replace("\"axle\"","\"@axle\""));
        visual.validate(id->new SceneDocument.Resource("ray",Set.of("idle"),Set.of("visual:axle"),Set.of("left","right")));
        new SceneProgram(visual).validatePanels(id->details);
        assertThrows(UnsupportedOperationException.class,()->program.menu(program.timeline().sample(5),
            ModelScene.Camera.PRODUCT.pan(1,0)));
    }

    @Test void contextualFailuresAndClosedVocabulary() throws IOException {
        for(var pair:List.of(
            List.of("\"version\":1","\"version\":2"),
            List.of("\"parent\":\"base\"","\"parent\":\"gear\""),
            List.of("\"action\":\"move\"","\"action\":\"command\""),
            List.of("\"tick\":6","\"tick\":-1"),
            List.of("\"tick\":6","\"tick\":125"),
            List.of("\"value\":32","\"value\":33"),
            List.of("\"target\":\"gear\"","\"target\":\"missing\""),
            List.of("\"tick\":5","\"exec\":\"untrusted\",\"tick\":5"),
            List.of("\"duration\":40","\"duration\":150"))) {
            var error=assertThrows(IllegalArgumentException.class,()->SceneDocument.parse("broken.json",SAMPLE.replace(pair.get(0),pair.get(1))));
            assertTrue(error.getMessage().contains("broken.json"));
            assertTrue(error.getMessage().contains("$"));
        }
        var doc=SceneDocument.parse("fixture.json",SAMPLE);
        assertThrows(IllegalArgumentException.class,()->doc.validate(id->null));
        assertThrows(IllegalArgumentException.class,()->doc.validate(id->new SceneDocument.Resource("native",Set.of(),Set.of(),Set.of())));
        var error=assertThrows(IllegalArgumentException.class,()->doc.validate(id->
            new SceneDocument.Resource("ray",Set.of("idle"),Set.of(),Set.of("left","right"))));
        assertTrue(error.getMessage().contains("timeline[4]") && error.getMessage().contains("gear"));
        assertThrows(IOException.class,()->SceneDocument.read("too-big.json",new ByteArrayInputStream(new byte[SceneDocument.MAX_BYTES+1])));
    }

    @Test void bothTutorialsRecoverExactlyAndKeepViewersSeparate() {
        for(var program:List.of(SceneLesson.PRESS,SceneLesson.KITCHEN)) {
            var timeline=program.timeline();
            try(var a=timeline.play(0,false);var b=timeline.play(0,false)) {
                var first=a.advance(100);
                a.seek(100,60);
                assertEquals(first,a.seek(100,100));
                assertTrue(a.advance(160).waiting());
                var at60=a.seek(160,60);
                assertFalse(at60.waiting());
                assertEquals(first,a.advance(200));
                assertEquals(160,b.advance(200).tick());
                a.pause(201);
                assertEquals(101,a.advance(600).tick());
                a.rate(601,-.5);
                a.resume(601);
                assertEquals(100,a.advance(603).tick());
                assertEquals(timeline.sample(0).values(),a.seek(604,0).values());
                assertTrue(b.state().waiting());
            }
        }
        var kitchen=SceneLesson.KITCHEN;
        for(int i=0;i<4;i++) {
            double level=new double[]{0,.25,.5,1}[i];
            var state=kitchen.timeline().sample(60+i*15);
            assertEquals(level,kitchen.parameter(state,"pot","fluid_level"));
            assertEquals(level,SceneLesson.COOKING.instance().set("fluid_level",level).pose("fill","fluid_level").phase());
        }
        assertThrows(IllegalArgumentException.class,()->SceneLesson.COOKING.instance().set("fluid_level",1.01));
        assertThrows(IllegalArgumentException.class,()->SceneLesson.COOKING.instance().set("pressure",Double.NaN));
    }
}

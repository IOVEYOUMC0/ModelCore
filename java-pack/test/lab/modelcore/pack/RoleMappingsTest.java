package lab.modelcore.pack;

import java.nio.file.*;
import java.util.*;
import lab.modelcore.pack.RoleMappings.*;
import static lab.modelcore.compiler.Data.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RoleMappingsTest {
    private final List<Node> nodes=List.of(new Node("bone#0","a","body",-1),
        new Node("bone#1","b","left",0),new Node("bone#2","c","right",0),
        new Node("locator#0","l","tip",1),new Node("locator#1","r","tip",2));
    private final List<Clip> clips=List.of(new Clip("swing",0,2,Map.of("impact",.33)));

    @Test void ambiguousNamesNeverGuessAndOverlayPrecedenceIsDeterministic(@TempDir Path root) throws Exception {
        var path=root.resolve("templates.yml");
        Files.writeString(path,"""
            role-defaults:
              blueprints/:
                role: example:worker
                slots:
                  tool: {point: tip, required: true}
                  other: {point: nonexistent}
                actions:
                  work: {clips: [harvest, swing], marker: impact, fallback-phase: 0.5}
              blueprints/tools/:
                slots:
                  tool: {point: body/left/tip, scale: 0.5}
            templates:
              inline:
                model: {id: variant}
                role: example:worker
                slots:
                  tool: {point: /body/right/tip, rotation: [90, 0, 0]}
            roles:
              variant:
                slots:
                  tool: {offset: [0, 0.2, 0]}
                actions:
                  work: {marker: missing}
            """);
        var config=TemplateConfig.load(path);
        var broken=RoleMappings.resolve(config.role("bad","blueprints/simple/a.bbmodel"),nodes,clips);
        assertFalse(broken.ready());
        assertTrue(broken.issues().getFirst().contains("/body/left/tip"));
        assertTrue(broken.issues().getFirst().contains("/body/right/tip"));
        var ordinary=RoleMappings.resolve(config.role("basic","blueprints/tools/a.bbmodel"),nodes,clips);
        assertTrue(ordinary.ready());
        assertEquals("locator#0",ordinary.slots().get("tool").node());
        assertEquals(.33,ordinary.actions().get("work").seconds());
        assertFalse(ordinary.actions().get("work").fallback());
        assertFalse(ordinary.slots().containsKey("other"));
        var special=RoleMappings.resolve(config.role("variant","blueprints/tools/b.bbmodel"),nodes,clips);
        assertTrue(special.ready());
        var slot=special.slots().get("tool");
        assertEquals("locator#1",slot.node());
        assertEquals(List.of(90.,0.,0.),slot.rotation());
        assertEquals(List.of(0.,.2,0.),slot.offset());
        assertEquals(.5,slot.scale());
        assertEquals(1.,special.actions().get("work").seconds());
        assertTrue(special.actions().get("work").fallback());
        assertEquals(List.of("inline"),config.ids());
    }

    @Test void invalidRegionsAndUnmappedMarkersAreLocalToTheRole() {
        for(var row:List.of(
                map("regions",map("door",map("fixed",true,"sphere",List.of(0,0,0,-1)))),
                map("parameters",map("x",map("type","invalid"))),
                map("actions",map("work",map("clips",List.of("swing"),"marker","unknown"))))) {
            row.put("role","example:machine");
            var result=RoleMappings.resolve(row,nodes,clips);
            assertFalse(result.ready());
            assertFalse(result.issues().isEmpty());
        }
        var fixed=RoleMappings.resolve(map("role","example:machine","regions",
            map("door",map("fixed",true,"box",List.of(0,0,0,1,1,1)))),List.of(),List.of());
        assertTrue(fixed.ready());
        assertEquals("",fixed.regions().getFirst().node());
    }

    @Test void batchReportsLogicalSourcesOnceAcrossDualBackends() throws Exception {
        var root=Path.of("examples/roles");
        var report=RolePreflight.scan(root,PackBuilder.Options.defaults(),TemplateConfig.load(root.resolve("templates.yml")));
        assertEquals(4,report.get("total"));
        assertEquals(4,report.get("ready"),report::toString);
        for(var model:rows(report,"models")) {
            var result=obj(model);
            assertTrue(integer(sub(result,"geometry").get("boxes"))>0);
            assertEquals(0,sub(result,"animation").get("unbound"));
            assertEquals(true,sub(result,"behavior").get("ready"));
        }
    }
}

package lab.modelcore.compiler;

import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static lab.modelcore.checks.TestWorkspace.V3;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.compiler.ProtocolTest.*;
import static lab.modelcore.compiler.Tape.rgb;
import static org.junit.jupiter.api.Assertions.*;

class MenuViewportsTest {
    @Test void compiledTableUsesIdOrderAndMatchesShaderByteOrder() throws Exception {
        var budget=new Budget(Duration.ofSeconds(20),128L<<20);
        try(var in=new Inputs(V3,budget)) {
            var source=new ModelReader(in,in.local(in.root,"examples/lantern.bbmodel"),map()).load();
            var legacy=new RayTile(source,map(),budget).compile("legacy");
            assertEquals(0,texel(legacy.image(),53,0));
            assertFalse(legacy.report().containsKey("menu_viewports"));
            var options=map("menu_viewports",List.of(map("id","plain"),map("id","custom",
                "x",-128,"y",127,"width",180,"height",140,"outline_width",4,"offset_x",9,"offset_y",-12,
                "padding",5,"auto_fit",false,"dim",true,"tint",true,"locator",true,"ping_pong",true,
                "color","#f0C0a0","background","#123456","opacity",93,"clip",List.of(1,2,3,4))));
            var product=new RayTile(source,options,budget).compile("custom");
            assertEquals(List.of("plain","custom"),product.report().get("menu_viewports"));
            var tile=product.image();
            int at=texel(tile,53,0);
            assertTrue(at>0);
            int[] expected={2,rgb(128,128,4),rgb(90,90,1),rgb(128,128,1),rgb(255,213,74),0,0,0,0,
                rgb(0,255,5),rgb(180,140,4),rgb(137,116,30),rgb(240,192,160),rgb(18,52,86),rgb(1,2,93),rgb(3,4,0),0};
            for(int i=0;i<expected.length;i++) assertEquals(expected[i],word(tile,at+i),"viewport word "+i);
        }
    }
    private static List<String> compile(List<?> entries) {
        var tape=new Tape();
        tape.alloc(1);
        return MenuViewports.write(map("menu_viewports",entries),tape,new int[64]);
    }
    @Test void validIdsAreUniqueAndAddressableUsingFourBits() {
        var entries=new ArrayList<>();
        for(int i=0;i<16;i++) entries.add(map("id","menu-"+i,"width",8));
        assertEquals("menu-15",compile(entries).getLast());
        entries.add(map("id","too-many"));
        assertThrows(IllegalArgumentException.class,()->compile(entries));
        assertThrows(IllegalArgumentException.class,()->compile(List.of()));
        assertThrows(IllegalArgumentException.class,()->compile(List.of(map("id","x"),map("id","x"))));
    }
    @Test void optionalEffectsShareTheSameRecordsAndBlinkingIsOptIn() {
        var tape=new Tape();
        tape.alloc(4);
        var head=new int[64];
        var options=map("component_selection",true,"menu_viewports",List.of(
            map("id","static","effect","fault"),
            map("id","blink","effect","fault","allow_flash",true,"cycles_per_minute",45),
            map("id","cut","effect","translucent","surface_alpha",100,"follow_fixed_scale",true,
                "section",map("axis","x","at",.5,"keep","high"))));
        MenuViewports.write(options,tape,head);
        assertTrue(MenuViewports.effects(tape,head));
        int at=head[53];
        assertEquals(4<<1,tape.data[at+8]);
        assertEquals(0,tape.data[at+7]);
        assertEquals(5<<1,tape.data[at+16]);
        assertEquals(45<<16,tape.data[at+15]);
        assertEquals(1|7<<1|4<<5|100<<8|128<<16,tape.data[at+24]);
        for(var invalid:List.of(map("id","bad","effect","fault","cycles_per_minute",120),
                map("id","bad","section",map("axis","w")),map("id","bad","effect","flash"),
                map("id","bad","effect","flow","surface_alpha",5))) {
            assertThrows(IllegalArgumentException.class,()->MenuViewports.write(
                map("component_selection",true,"menu_viewports",List.of(invalid)),tape,new int[64]));
        }
        assertThrows(IllegalArgumentException.class,()->compile(List.of(map("id","bad","effect","pulse"))));
    }
    @Test void refusesTyposNonIntegersOverflowAndEmptyClips() {
        for(var invalid:List.of(map("id","A"),map("id",1),map("id","z".repeat(49)),map("tint","true"),
                map("outline_width",5),map("outline_width",0),map("colour","#51de32"),map("color","#123"),
                map("width",7),map("height",256),map("x",128),map("offset_y",-129),map("y",3.25),
                map("clip",List.of(24,0,66,0)),map("clip",List.of(-1,2,3,4)),map("opacity",256),
                map("background","#00334455"),map("clip",List.of(11,0,40,0),"padding",20))) {
            invalid.putIfAbsent("id","bad");
            var error=assertThrows(IllegalArgumentException.class,()->compile(List.of(invalid)),invalid.toString());
            assertTrue(error.getMessage().startsWith("menu_viewports[0]"));
        }
    }
}

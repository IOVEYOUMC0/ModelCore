package lab.modelcore.api;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ParameterBindingsTest {
    @Test void changingTheInstanceKeepsViewerEditsAndRestoresOnClear() {
        var binding=ParameterBindings.model("base").flag("on",false).choice("skin","red","red","blue")
            .variant("base",Map.of("on",false,"skin","red"))
            .variant("glow",Map.of("on",true,"skin","red"))
            .variant("blue",Map.of("on",false,"skin","blue"))
            .variant("blue_glow",Map.of("on",true,"skin","blue")).build();
        var root=binding.instance();
        var a=root.observer().set("skin","blue");
        var b=root.observer();
        assertEquals("base",b.modelId());
        assertEquals("blue",a.modelId());
        root.set("on",true);
        assertEquals("blue_glow",a.appearance().model());
        assertEquals("glow",b.modelId());
        assertEquals("glow",a.clear("skin").page().modelId());
        assertEquals("base",root.clear().modelId());
        assertThrows(IllegalArgumentException.class,()->a.set("skin","red_glow"));
        assertThrows(IllegalArgumentException.class,()->a.set("on",1));
    }
    @Test void signedSpeedPressureLevelsAndRoleMapping() {
        var values=ParameterBindings.model("pot").number("fluid_level",0,1,0,"")
            .number("pressure",0,200,100,"kPa").alias("gauge","pressure")
            .number("rpm",-100,100,30,"rpm").bind("gauge","needle").build().instance();
        var role=new ModelRole("pot","pot","gauge",true,false,Map.of(),
            Map.of("turn",new ModelRole.Action("pressure",0,1,"",OptionalDouble.empty(),false)),
            List.of(),Map.of("needle",new ModelRole.Parameter(ModelRole.Type.PROGRESS,"turn","dial",1,true)),List.of());
        var state=role.parametersState();
        values.writeTo(state);
        assertEquals(.5,state.frame().phase());
        values.set("gauge",200).writeTo(state);
        assertEquals(1,state.frame().phase());
        for(double value:new double[]{0,.25,.5,1})
            assertEquals(value,values.set("fluid_level",value).pose("fill","fluid_level").phase());
        for(double value:new double[]{-.01,1.1,Double.NaN,Double.NEGATIVE_INFINITY})
            assertThrows(IllegalArgumentException.class,()->values.set("fluid_level",value));
        var driver=Drivers.timeCyclesPerSecond(0);
        values.rpm("rpm",driver);
        driver.advance(0);
        double before=driver.advance(10).position();
        values.set("rpm",-30).rpm("rpm",driver);
        assertEquals(before,driver.snapshot().position());
        assertTrue(driver.advance(11).position()<before);
        driver.pause();
        var paused=driver.snapshot().position();
        values.set("rpm",100).rpm("rpm",driver);
        assertEquals(paused,driver.advance(12).position());
    }
    @Test void failsEarlyOnBadDependenciesAndIncompleteTables() {
        assertThrows(IllegalArgumentException.class,()->ParameterBindings.model("a").alias("b","c").alias("c","b").build());
        assertThrows(IllegalArgumentException.class,()->ParameterBindings.model("a").bind("b","c").build());
        assertThrows(IllegalArgumentException.class,()->ParameterBindings.model("a").flag("b",true)
            .variant("missing",Map.of("b",true)).build());
        assertThrows(IllegalArgumentException.class,()->ParameterBindings.model("a").flag("b",true)
            .variant("missing",Map.of("b",true)).variant("a",Map.of("b",false)).build("a"::equals));
        assertThrows(IllegalArgumentException.class,()->ParameterBindings.model("a").number("x",0,1,2,""));
    }
}

package lab.modelcore.api;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.Test;
import static lab.modelcore.api.ModelPreviewOptions.builder;
import static lab.modelcore.api.ModelTooltip.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class ModelTooltipTest {
    @Test void reservesTheSmallestCompleteLineCount() {
        for(int height=24;height<=158;height++) {
            var options=builder("pet").canvas(160,height).build();
            assertEquals(8+10*(options.rows()-1),options.canvasHeight());
            assertTrue(options.canvasHeight()>=height);
            assertTrue(options.canvasHeight()-10<height);
        }
        var builder=builder(" pet ").canvas(24,24).offset(-3,3).animation(" walk ")
            .scale(.5).pitch(-70).yaw(270).speed(.75).autoRotate(false).border(0).background(0xffffff);
        var first=builder.build();
        var second=builder.canvas(160,158).offset(71,-70).scale(2).pitch(70)
            .speed(0).borderless(true).transparent().build();
        assertEquals(new ModelPreviewOptions("pet","walk",24,24,.5,-3,3,DisplayAnimation.Speed.THREE_QUARTERS,
            false,false,270,-70,0xffffff,false,0),first);
        assertTrue(second.paused());
        assertTrue(second.borderless());
        assertEquals(ModelPreviewOptions.TRANSPARENT,second.background());
        for(var speed:DisplayAnimation.Speed.values())
            assertEquals(speed,builder("pet").speed(speed.factor()).build().speed());
    }

    @Test void invalidDimensionsOffsetsMotionAndColourFailEarly() {
        assertThrows(IllegalArgumentException.class,()->builder("  ").build());
        for(int width:new int[]{23,161})
            assertThrows(IllegalArgumentException.class,()->builder("pet").canvas(width,80).build());
        for(int height:new int[]{23,159})
            assertThrows(IllegalArgumentException.class,()->builder("pet").canvas(80,height).build());
        for(int offset:new int[]{4,-4,Integer.MIN_VALUE,Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class,()->builder("pet").canvas(24,24).offset(offset,0).build());
            assertThrows(IllegalArgumentException.class,()->builder("pet").canvas(24,24).offset(0,offset).build());
        }
        for(double value:new double[]{Double.NaN,Double.NEGATIVE_INFINITY,Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class,()->builder("pet").scale(value).build());
            assertThrows(IllegalArgumentException.class,()->builder("pet").yaw(value).build());
            assertThrows(IllegalArgumentException.class,()->builder("pet").pitch(value).build());
        }
        assertThrows(IllegalArgumentException.class,()->builder("pet").scale(2.01).build());
        assertThrows(IllegalArgumentException.class,()->builder("pet").scale(.49).build());
        assertThrows(IllegalArgumentException.class,()->builder("pet").pitch(71).build());
        assertThrows(IllegalArgumentException.class,()->builder("pet").speed(1.1).build());
        assertThrows(IllegalArgumentException.class,()->builder("pet").border(-1).build());
        assertThrows(IllegalArgumentException.class,()->builder("pet").background(-2).build());
        assertThrows(IllegalArgumentException.class,()->builder("pet").background(0x1000000).build());
    }

    @Test void loreIsImmutableAndHoverPreservesStyledLinesAndGaps() {
        var title=Component.text("pet",NamedTextColor.GOLD);
        var tail=Component.text("walk",NamedTextColor.GRAY);
        var lines=new ArrayList<Component>(List.of(title,Component.empty(),tail));
        var tooltip=new ModelTooltip(READY,lines,"pack-1");
        lines.clear();
        assertTrue(tooltip.rendered());
        assertEquals("pack-1",tooltip.resourceVersion());
        assertEquals(List.of(title,Component.empty(),tail),tooltip.lore());
        assertThrows(UnsupportedOperationException.class,()->tooltip.lore().clear());
        var expected=Component.empty().append(title).append(Component.text("\n\n")).append(tail);
        assertEquals(expected.compact(),tooltip.component().compact());
        assertEquals(HoverEvent.Action.SHOW_TEXT,tooltip.hoverEvent().action());
        assertEquals(tooltip.component(),tooltip.hoverEvent().value());
    }

    @Test void fallbackPreservesCallerContentWithoutAddingLayoutOrCustomFonts() {
        var icon=Component.text("pet",NamedTextColor.AQUA);
        assertThrows(IllegalArgumentException.class,()->ModelTooltip.fallback(READY,icon));
        for(var reason:ModelTooltip.Status.values()) if(reason!=READY) {
            var tooltip=ModelTooltip.fallback(reason,icon);
            assertFalse(tooltip.rendered());
            assertEquals(reason,tooltip.status());
            assertEquals(List.of(icon),tooltip.lore());
            assertEquals(icon,tooltip.hoverEvent().value().compact());
            assertTrue(tooltip.resourceVersion().isEmpty());
        }
    }

    @Test void olderServiceImplementationsNeedNoPlayerOrWorldToFallBack() {
        var service=(ModelCoreService)Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{ModelCoreService.class},(proxy,method,args)->{
                if(!method.isDefault()) throw new AssertionError(method);
                return InvocationHandler.invokeDefault(proxy,method,args);
            });
        assertFalse(service.features().contains(ModelCoreService.Feature.MODEL_TOOLTIP));
        var options=builder("pet").build();
        var icon=Component.text("pet");
        var expected=ModelTooltip.fallback(UNAVAILABLE,icon);
        assertEquals(expected,service.tooltip(options,PackState.LOADED,icon));
        assertEquals(expected,service.tooltip(null,options,icon));
    }
}

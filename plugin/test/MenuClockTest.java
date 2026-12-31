package lab.modelcore;

import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.api.MenuPreview.*;
import lab.modelcore.render.menu.MenuCarrier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MenuClockTest {
    private static final AnimationInfo CLIP=new AnimationInfo(0,"working",2,DisplayAnimation.Playback.LOOP);
    private static final ModelDetails DETAILS=new ModelDetails("ray",Set.of("menu_clock"),null,"fixture","1",5,List.of(),
        Components.Index.EMPTY,List.of("left"));
    @Test void sameTickSpeedChangesPauseJumpReverseAndReplay() {
        var c=MenuClock.start(CLIP,23980);
        assertEquals(.5,c.at(24000));
        var half=c.rate(24000,MenuClock.Rate.HALF);
        assertEquals(.75,half.at(24020));
        var twice=half.rate(24020,MenuClock.Rate.DOUBLE);
        assertEquals(.25,twice.at(24030));
        var paused=twice.rate(24030,MenuClock.Rate.PAUSED);
        assertEquals(.25,paused.at(24090));
        var reverse=paused.rate(24090,MenuClock.Rate.BACK);
        assertEquals(.75,reverse.at(24110));
        assertEquals(.3,reverse.seek(24110,.55).at(24120),1e-10);
        assertEquals(1,reverse.replay(24120).at(24120));
        assertEquals(.875,reverse.replay(24120).at(24125));
        assertEquals(0,c.replay(24121).at(24121));
        assertEquals(.75,new MenuClock(40,6,.25,MenuClock.Rate.NORMAL,.25,.75,false).at(99));
        assertEquals(.5,new MenuClock(40,6,.25,MenuClock.Rate.BACK,.25,.75,true).at(16));
        assertFalse(new MenuClock(42,0,0,MenuClock.Rate.NORMAL,0,1,true).continuous(2.1));
        assertThrows(IllegalArgumentException.class,()->new MenuClock(40,1,Double.NaN,MenuClock.Rate.NORMAL,0,1,true));
    }

    @Test void finitePassStartTickIsCarriedWithoutLosingTheRightHandAnchor() {
        for(var rate:List.of(MenuClock.Rate.NORMAL,MenuClock.Rate.BACK_HALF,MenuClock.Rate.DOUBLE))
            for(long tick:List.of(23999L,24000L,28512L,48013L)) for(var side:Layout.values()) {
                var c=new MenuClock(200,tick,.4,rate,0,1,false);
                assertTrue(c.continuous(10));
                var page=new Page("demo").play("one").clock(c).gallery(side,Strategy.SELECTED_DYNAMIC,List.of());
                var encoded=new MenuCarrier.Encoder(page,new ArrayList<>()).encode("demo",DETAILS,1,0,0);
                assertEquals(0,encoded.fraction()&1);
                int code=encoded.x()+1;
                assertEquals(side==Layout.RIGHT,(code&32)!=0);
                int start=(code&31)*1023+(encoded.fraction()>>1)-1;
                assertEquals(c.startTick(),start);
                double delta=Math.floorMod(tick-start,24000)*Math.abs(rate.factor())/200;
                assertEquals(.4,rate.factor()>0?delta:1-delta,1e-7);
            }
    }
    @Test void realDescriptorTracksSignedRatesAcrossClientDay() {
        for(var rate:MenuClock.Rate.values()) for(boolean profile:List.of(false,true)) {
            var clock=MenuClock.start(CLIP,23981).seek(23982,.311).rate(23985,rate);
            var page=new Page("demo").play("working").clock(clock).turn(45);
            if(profile) page=page.viewport("left");
            var encoded=new MenuCarrier.Encoder(page,new ArrayList<>()).encode("demo",DETAILS,3,-1,0);
            boolean stopped=rate==MenuClock.Rate.PAUSED;
            int value=encoded.rgb();
            int bits=((value&1048575)<<10)|(encoded.fraction()>>1);
            assertEquals(profile?16:192,profile?(value>>16)&240:(value>>16)&224);
            assertEquals(rate.ordinal(),profile?(bits>>21)&7:(value>>18)&7);
            assertEquals(3,profile?(bits>>8)&15:value&15);
            double start=profile?(bits>>24)/(stopped?63.:64.):(encoded.fraction()>>1)/(stopped?1023.:1024.);
            for(int tick=23985;tick<=24185;tick++) {
                double v=Math.floorMod(tick,24000)/40.*rate.factor()+start;
                double error=Math.abs(Math.IEEEremainder(v-clock.at(tick),1));
                assertTrue(error<=(profile?.5/63:.5/1023)+1e-9,rate+" at "+tick);
            }
        }
    }
}

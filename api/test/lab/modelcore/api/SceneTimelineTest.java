package lab.modelcore.api;

import example.SceneLesson;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SceneTimelineTest {
    @Test void forwardReverseGateAndIndependentViewers() {
        var score=SceneLesson.SCORE;
        assertEquals(200,score.duration());
        try(var a=score.play(100,false); var b=score.play(140,false)) {
            var wait=a.advance(266);
            assertTrue(wait.waiting());
            assertEquals(160,wait.tick());
            assertEquals(126,b.advance(266).tick());
            assertEquals(160,a.advance(2000).tick());
            a.resume(2000);
            assertEquals(180,a.advance(2020).tick());
            assertEquals(180,a.state().values().get("lesson:orbit"));
            assertEquals(202.5,SceneLesson.page(a.state(),22.5,1).camera().yaw());
            a.rate(2020,-.5);
            assertTrue(a.advance(2061).waiting());
            a.resume(2061);
            assertEquals(150,a.advance(2081).tick());
            var jumped=a.seek(2081,"lesson:gears");
            assertFalse(jumped.values().containsKey("lesson:item"));
            assertEquals(score.sample(60).values(),jumped.values());
            assertEquals(score.sample(90).values(),a.seek(2081,90).values());
            assertEquals(-2,jumped.get("missing",-2));
        }
    }
    @Test void loopSpeedSleepAndLongRunningCatchup() {
        var t=new SceneTimeline.Builder().delay(200).build();
        try(var a=t.play(0,true)) {
            assertEquals(20,a.advance(20).tick());
            a.rate(20,1.25);
            assertEquals(45,a.advance(40).tick());
            a.pause(40);
            assertEquals(45,a.advance(100).tick());
            a.resume(100);
            a.rate(100,-.5);
            assertEquals(195,a.advance(200).tick());
            a.audience(200,false,false);
            assertEquals(195,a.advance(1000).tick());
            a.audience(1000,true,false);
            a.audience(1000,false,true);
            assertEquals(185,a.advance(400001020L).tick(),1e-6);
            assertThrows(IllegalArgumentException.class,()->a.seek(400001020L,-1));
        }
    }
    @Test void prioritiesPureStateAndSeekAcrossGate() {
        var score=new SceneTimeline.Builder().parallel(
            b->b.tween("demo:x",1,0,20,1),
            b->b.tween("demo:x",0,1,20,3),
            b->b.tween("demo:x",0,2,20,3)).await().delay(10).build();
        try(var a=score.play(0,true)) {
            assertEquals(1,a.advance(10).get("demo:x",0));
            assertFalse(a.seek(10,25).waiting());
            assertEquals(20,a.advance(100).tick());
            assertTrue(a.state().waiting());
            assertThrows(IllegalArgumentException.class,()->a.rate(100,Double.NaN));
        }
    }
    @Test void authoredMechanicalPhasesAndCamera() {
        var s=SceneLesson.SCORE.sample(100);
        assertEquals(384,s.get("lesson:input",0));
        assertEquals(-192,s.get("lesson:output",0));
        assertEquals(.5,SceneLesson.page(s,0,.8).phase());
        assertEquals(0,SceneLesson.SCORE.sample(20).get("lesson:height",-1));
        var c=ModelScene.Camera.PRODUCT.fit(4,8).pan(1,-2);
        assertEquals(.42,c.zoom());
        assertEquals(-2,c.project(ModelScene.Pose.ZERO).y);
        assertThrows(UnsupportedOperationException.class,c::menu);
    }
}

package lab.modelcore.api;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MenuCameraTest {
    @Test void transitionsCanBeRetargetedAndKeepTheLastValidView() {
        var a=new ModelScene.Camera(359,0,1,0,0);
        var b=new ModelScene.Camera(1,10,1.2,3,4);
        var half=a.transition(b,.5);
        assertEquals(360,half.yaw(),1e-9);
        assertEquals(359.5,half.transition(a,.5).yaw(),1e-9);
        assertSame(half,half.follow(ModelScene.Pose.at(0,0,0,0,1),null));
        var target=ModelScene.Pose.at(1,2,3,20,1);
        var centered=half.lookAt(target);
        var pt=centered.project(target);
        assertEquals(0,pt.x,1e-5);
        assertEquals(0,pt.y,1e-5);
        assertEquals(half.zoom(),centered.zoom());
        var view=new MenuPreview.Page("name").viewport("fit").focus(Components.Query.exact("wheel"),1);
        assertNull(view.highlight());
        assertEquals(45,view.turn(45).unfocus().camera().yaw());
        assertThrows(IllegalArgumentException.class,()->a.transition(b,Double.NaN));
    }
    @Test void clipClampAndAvoidRespectVisibilityAndAvailableSpace() {
        var item=new SceneAnnotation("turn",SceneAnnotation.Shape.TEXT,SceneAnnotation.Anchor.VIEWPORT,
            100,-10,0,20,8,false);
        var eye=ModelScene.Camera.PRODUCT;
        var root=ModelScene.Pose.at(0,0,0,0,1);
        assertTrue(item.project(eye,root,null,1,80,40,false).isEmpty());
        var result=item.layout(eye,root,null,1,80,40,false,List.of()).orElseThrow();
        assertEquals(80,result.box().right());
        assertTrue(result.clamped());
        assertTrue(item.layout(eye,root,null,1,80,40,true,List.of()).isEmpty());
        assertTrue(item.layout(eye,root,null,1,80,40,false,
            List.of(new SceneAnnotation.Region(0,0,80,40,0))).isEmpty());
    }
}

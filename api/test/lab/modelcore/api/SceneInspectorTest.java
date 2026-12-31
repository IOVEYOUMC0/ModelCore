package lab.modelcore.api;

import java.util.*;
import example.SceneInspector.Panel;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SceneInspectorTest {
    @Test void independentViewsPaginationAndReset() {
        var nodes=new ArrayList<BoneNode>();
        for(var name:List.of("rover_root","door_l","wheel_fl","wheel_fr","wheel_rl","wheel_rr","interior","roof","bonnet"))
            nodes.add(new BoneNode("bone:"+name,name,name,nodes.isEmpty()?-1:0,true,false));
        var index=Components.Index.of(nodes);
        var a=new Panel(index,"door");
        var b=new Panel(index,"wheels");
        assertEquals(1,index.resolve(a.preview().highlight().query()).cardinality());
        assertEquals(4,index.resolve(b.preview().highlight().query()).cardinality());
        assertEquals(8,a.rows().size());
        a.click(33);
        assertEquals(1,a.rows().size());
        a.click(5);
        assertTrue(index.resolve(a.preview().highlight().query()).get(8));
        a.click(34);
        assertEquals(1,a.rows().size());
        a.click(23); a.click(43); a.click(48);
        assertEquals("door_left",a.preview().animation());
        assertEquals(.5,a.preview().phase());
        assertEquals(Components.Style.ISOLATE,a.preview().highlight().style());
        assertEquals(0,b.preview().phase());
        assertEquals(Components.Style.TINT,b.preview().highlight().style());
        for(int i=0;i<100;i++) {
            a.click(49);
            assertEquals(Components.Style.EXPLODE,a.preview().highlight().style());
            a.click(35);
            assertNull(a.preview().highlight());
        }
    }
    @Test void independentFocusUsesLiveCameraAndReverses() {
        var index=new Components.Index(List.of(new BoneNode("bone:door","door_l","door_l",-1,true,false)),List.of(1));
        var panel=new Panel(index,"door");
        panel.click(43);
        assertEquals(0,panel.preview().viewport().focus());
        panel.click(50);
        for(int i=1;i<=7;i++) {
            assertTrue(panel.advance());
            assertEquals(i/7.,panel.preview().viewport().focus());
            assertEquals(Components.Style.ISOLATE,panel.preview().highlight().style());
        }
        assertFalse(panel.advance());
        panel.click(46); panel.click(47); panel.click(51);
        var manual=panel.preview().camera();
        assertEquals(new MenuPreview.Camera(315,20,Math.sqrt(2),true),manual);
        panel.click(50);
        for(int i=0;i<7;i++) assertTrue(panel.advance());
        assertFalse(panel.advance());
        assertEquals(0,panel.preview().viewport().focus());
        assertEquals(manual,panel.preview().camera());
        panel.click(44); panel.click(44); panel.click(52);
        assertEquals("accent_marker",panel.preview().viewport().id());
        panel.click(35); panel.click(50); panel.advance();
        assertNull(panel.preview().highlight());
        assertNotNull(panel.preview().viewport().target());
        var free=panel.preview().turn(45).zoom(1.1).play("clip");
        assertEquals(free.camera(),free.unfocus().camera());
        assertNull(free.unfocus().viewport().target());
        assertThrows(IllegalArgumentException.class,()->free.focus(null,Double.NaN));
        assertThrows(IllegalStateException.class,()->new MenuPreview.Page("model").focus(null,1));
    }
    @Test void annotationsClipAndRespectExplicitOcclusion() {
        var label=new SceneAnnotation("label",SceneAnnotation.Shape.BOX,SceneAnnotation.Anchor.VIEWPORT,2,4,0,8,16,false);
        var camera=ModelScene.Camera.PRODUCT;
        var root=ModelScene.Pose.ZERO;
        assertTrue(label.project(camera,root,null,1,90,90,true).isEmpty());
        assertEquals(new SceneAnnotation.Region(0,0,6,12,0),label.project(camera,root,null,1,90,90,false).orElseThrow());
        var text=new SceneAnnotation("x",SceneAnnotation.Shape.TEXT,SceneAnnotation.Anchor.MODEL,0,0,0,4,4,true);
        assertTrue(text.project(camera,ModelScene.Pose.at(999,0,0,0,1),null,1,90,90,false).isEmpty());
    }
}

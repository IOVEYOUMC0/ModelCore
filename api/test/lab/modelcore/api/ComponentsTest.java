package lab.modelcore.api;

import java.util.*;
import lab.modelcore.api.Components.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ComponentsTest {
    private static BoneNode node(String key,String name,int parent) {
        return new BoneNode("bone:"+key,key,name,parent,true,false);
    }
    private static Index fixture() {
        return new Index(List.of(node("root","root",-1),node("l","left",0),node("a","pin",1),
            node("r","right",0),node("b","pin",3)),List.of(0,2049,4097,6146,8194));
    }

    @Test void pathsExcludeAmbiguityAndAreVersionLocal() {
        var index=fixture();
        var ambiguous=assertThrows(IllegalArgumentException.class,()->index.resolve(Query.exact("pin")));
        assertTrue(ambiguous.getMessage().contains("root/left/pin"));
        assertTrue(ambiguous.getMessage().contains("root/right/pin"));
        var tag=Query.tag("pairs",Map.of("pairs",List.of("left","right","left")));
        assertEquals(3,index.mask(tag.union(tag)));
        assertEquals(0,index.mask(tag.without("root")));
        assertEquals(0,index.mask(new Query(List.of())));
        var selected=tag.without("right");
        assertEquals(Set.of("bone:l","bone:a"),index.keys(selected));
        index.resolve(selected).clear();
        assertEquals(2,index.resolve(selected).cardinality());
        assertEquals(1,index.mask(selected));
        var single=Query.exact("/root/left/pin");
        assertEquals(2048|2,index.mask(single));
        assertEquals(index.keys(single),index.keys(Query.region(PartRegion.sphere("p","bone:a",0,0,0,1))));
        assertThrows(IllegalArgumentException.class,()->index.mask(single.union(Query.exact("bone:b"))));
        var replaced=new Index(List.of(node("root","root",-1),node("l","left",0),
            node("x","pin",1)),List.of(0,0,2049));
        assertEquals(Set.of("bone:x"),replaced.keys(single));
        assertEquals(1,replaced.mask(single));
        assertThrows(IllegalArgumentException.class,()->replaced.resolve(tag));
        assertThrows(IllegalArgumentException.class,()->Index.of(List.of(node("cycle","self",0))));
    }

    @Test void priorityCloseAndIndependentSessionsRespectCurrentOutfit() {
        var query=Query.tree("left");
        var global=new Highlight(query,Style.DIM,Color.CYAN,false);
        var privateStyle=new Highlight(query,Style.OUTLINE,Color.GOLD,true);
        var a=UUID.randomUUID(); var b=UUID.randomUUID();
        var scope=new Layers();
        var base=scope.put(null,2,global);
        var lower=scope.put(a,1,privateStyle);
        assertEquals(global,scope.effective(a).orElseThrow());
        var upper=scope.put(a,2,privateStyle);
        assertEquals(privateStyle,scope.effective(a).orElseThrow());
        assertEquals(global,scope.effective(b).orElseThrow());
        var dressed=new MenuPreview.Page("base").highlight(scope.effective(a).orElseThrow())
            .tryOn(ViewerAppearance.attachment("cap",false),Map.of());
        upper.close(); upper.close();
        assertEquals(global,dressed.highlight(scope.effective(a).orElseThrow()).highlight());
        assertEquals(Boolean.FALSE,dressed.highlight(null).appearance().attachments().get("cap"));
        scope.leave(a);
        assertFalse(lower.active());
        assertTrue(base.active());
        scope.close(); scope.close();
        assertFalse(base.active());
        assertThrows(IllegalStateException.class,()->scope.put(a,3,global));
        try(var replacement=new Layers()) {
            var next=replacement.put(a,1,global);
            base.close();
            assertTrue(next.active());
        }
    }

    @Test void negotiationRequiresMatchingResourceTargetAndPack() {
        var nativeModel=new ModelDetails("native",Set.of("world","native_motion","bone_control"),
            null,"rev-a","1",5,List.of());
        var features=Set.of(ModelCoreService.Feature.MODEL_DISPLAY,ModelCoreService.Feature.VIEWER_APPEARANCE);
        var nativeView=SceneCapabilities.inspect(nativeModel,features,SceneCapabilities.Target.WORLD,
            PackState.LOADED,false,Style.ISOLATE);
        nativeView.requireExact();
        assertEquals("rev-a",nativeView.resourceVersion());
        assertEquals("unknown",nativeView.shaderStatus());
        var blocked=SceneCapabilities.inspect(nativeModel,features,SceneCapabilities.Target.WORLD,
            PackState.FAILED,false,Style.ISOLATE);
        assertEquals(Style.NONE,blocked.actual());
        assertTrue(blocked.limits().contains("pack_not_ready"));
        assertThrows(UnsupportedOperationException.class,blocked::requireExact);
        var outline=SceneCapabilities.inspect(nativeModel,features,SceneCapabilities.Target.WORLD,
            PackState.LOADED,false,Style.OUTLINE);
        assertEquals(Style.NONE,outline.actual());
        assertTrue(outline.alternatives().contains(Style.ISOLATE));
        var ray=new ModelDetails("ray",Set.of("gui","text_image","component_selection"),
            null,"rev-b","1",5,List.of(),fixture());
        var menus=Set.of(ModelCoreService.Feature.COMPONENT_SELECTION,ModelCoreService.Feature.MENU_PREVIEW,
            ModelCoreService.Feature.MODEL_TOOLTIP);
        assertEquals(Style.NONE,SceneCapabilities.inspect(ray,menus,SceneCapabilities.Target.MENU,
            PackState.LOADED,true,Style.OUTLINE).actual());
        assertEquals(Style.NONE,SceneCapabilities.inspect(ray,menus,SceneCapabilities.Target.TEXT,
            PackState.LOADED,false,Style.OUTLINE).actual());
    }
}

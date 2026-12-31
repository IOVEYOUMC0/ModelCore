package lab.modelcore.api;

import java.net.*;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApiJarTest {
    @Test void metadataLoadsFromApiJarAlone() throws Exception {
        var jar=Path.of(System.getProperty("modelcore.jar")).toUri().toURL();
        try(var loader=new URLClassLoader(new URL[]{jar},ClassLoader.getPlatformClassLoader())) {
            for(String name:java.util.List.of("Components$Query","SceneCapabilities","ViewerBudget","SceneAnnotation",
                    "ModelRole","ModelParameters$Frame","PartHit","MenuPreview$Page"))
                assertTrue(loader.loadClass("lab.modelcore.api."+name).isRecord());
            assertTrue(loader.loadClass("lab.modelcore.api.PartInteractions").isInterface());
            assertTrue(loader.loadClass("lab.modelcore.api.MenuPreview").isInterface());
            assertTrue(loader.loadClass("lab.modelcore.api.ModelDetails").isRecord());
            assertTrue(loader.loadClass("lab.modelcore.api.ModelAnalysis").isRecord());
            assertTrue(loader.loadClass("lab.modelcore.api.BoneBox").isRecord());
            assertTrue(loader.loadClass("lab.modelcore.api.BoneSampler").isInterface());
            assertTrue(loader.loadClass("lab.modelcore.api.BoneSampler$Frame").isInterface());
            assertTrue(loader.loadClass("lab.modelcore.api.AnimationController").isInterface());
            assertTrue(loader.loadClass("lab.modelcore.api.AnimationController$Event").isRecord());
            for(String name:java.util.List.of("BonePoint","BoneSpring","NativeSampler$Bones",
                    "ViewerAppearance$Handle","ModelAttachment"))
                assertTrue(loader.loadClass("lab.modelcore.api."+name).isInterface());
            for(String name:java.util.List.of("BoneSpring$Settings","ViewerAppearance","ModelAttachment$Placement",
                    "AnimationController$Channels","RuntimeSupport"))
                assertTrue(loader.loadClass("lab.modelcore.api."+name).isRecord());
            assertThrows(ClassNotFoundException.class,()->loader.loadClass("lab.modelcore.FurnitureRuntime"));
            assertThrows(ClassNotFoundException.class,()->loader.loadClass("lab.modelcore.ce.CraftFurniture"));
            assertTrue(loader.loadClass("lab.modelcore.api.AnimationDriver").isInterface());
            assertTrue(loader.loadClass("lab.modelcore.api.AnimationSync").isInterface());
            assertTrue(loader.loadClass("lab.modelcore.api.Binding").isRecord());
            assertTrue(loader.loadClass("lab.modelcore.api.BindingRequest").isRecord());
            assertTrue(loader.loadClass("lab.modelcore.api.BindingSupport").isRecord());
            var syncGroup=loader.loadClass("lab.modelcore.api.SyncGroup");
            assertTrue(syncGroup.isInterface());
            assertNotNull(syncGroup.getMethod("bindAll", java.util.List.class));
            assertTrue(syncGroup.getMethod("checkpoint").getReturnType().isRecord());
            assertTrue(loader.loadClass("lab.modelcore.api.ModelBinding").isInterface());
            assertTrue(loader.loadClass("lab.modelcore.api.BindingOptions").isRecord());
            assertThrows(ClassNotFoundException.class,()->loader.loadClass("lab.modelcore.AnimationRuntime"));
            var display=loader.loadClass("lab.modelcore.api.ModelDisplay");
            assertTrue(display.isAssignableFrom(loader.loadClass("lab.modelcore.api.NativeDisplay")));
            assertTrue(display.isAssignableFrom(loader.loadClass("lab.modelcore.api.WorldDisplay")));
            assertTrue(loader.loadClass("lab.modelcore.api.EntityAttachment").isRecord());
            var options=loader.loadClass("lab.modelcore.api.PreviewOptions");
            assertNotNull(options.getConstructor(String.class,int.class).newInstance("pet",0));
            var preview=loader.loadClass("lab.modelcore.api.ModelPreviewOptions");
            var builder=preview.getMethod("builder",String.class).invoke(null,"pet");
            assertTrue(preview.isInstance(builder.getClass().getMethod("build").invoke(builder)));
            assertTrue(loader.loadClass("lab.modelcore.api.ModelTooltip").isRecord());
            assertTrue(loader.loadClass("lab.modelcore.api.ModelTooltip$Status").isEnum());
            assertThrows(ClassNotFoundException.class,()->loader.loadClass("lab.modelcore.TooltipRenderer"));
            assertTrue(loader.loadClass("lab.modelcore.api.PreviewSession").isInterface());
            assertTrue(loader.loadClass("lab.modelcore.api.PreviewResult").isRecord());
            assertTrue(loader.loadClass("lab.modelcore.api.ModelAccessProvider").isInterface());
            assertTrue(loader.loadClass("lab.modelcore.api.ModelCoreService$GuiSlotResult").isEnum());
            var bounds=loader.loadClass("lab.modelcore.api.ModelDetails$Bounds");
            assertNotNull(bounds.getConstructors()[0].newInstance(0.,0.,0.,1.,2.,3.));
            assertThrows(ClassNotFoundException.class,()->loader.loadClass("lab.modelcore.compiler.RayTile"));
            assertThrows(ClassNotFoundException.class,()->loader.loadClass("lab.modelcore.ConverterService"));
        }
    }
}

package lab.modelcore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import lab.modelcore.api.*;
import lab.modelcore.compiler.Budget;
import lab.modelcore.pack.PackBuilder;
import lab.modelcore.pack.PackTarget;
import net.kyori.adventure.text.*;
import net.kyori.adventure.text.format.*;
import net.kyori.adventure.text.object.SpriteObjectContents;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.checks.TestWorkspace.V3;
import static lab.modelcore.api.ModelPreviewOptions.builder;
import static lab.modelcore.api.ModelTooltip.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class TooltipRendererTest {
    @TempDir Path root;
    private static final Component FALLBACK = Component.text("Still", NamedTextColor.AQUA);
    private static final String VERSION = "a".repeat(40);

    private ModelCoreServiceImpl service() throws Exception {
        Path file = root.resolve("models.tsv");
        Files.writeString(file, """
            pet\tPet\tmodelcore:item/pet\tidle,walk
            pet.p2\tPet 2\tmodelcore:item/pet.p2\twalk,jump
            old\tOld\tmodelcore:item/old\tidle
            mesh\tMesh\tmodelcore:item/mesh\tidle
            """);
        var info = new ModelDetails("ray",Set.of("gui","text_image","model_tooltip"),null,VERSION,"1.0",5,List.of());
        var old = new ModelDetails("ray",Set.of("gui","text_image"),null,VERSION,"1.0",5,List.of());
        var mesh = new ModelDetails("mesh",info.capabilities(),null,VERSION,"1.0",5,List.of());
        var build = new ArtifactStore.Build(Catalog.strict(file),new PackPublisher.Published(VERSION),null,
            Map.of("pet",info,"pet.p2",info,"old",old,"mesh",mesh),Map.of(),Map.of(),Map.of(),Map.of(),
            null,Map.of(),Map.of(),Map.of("pet",List.of("pet","pet.p2")),Map.of());
        return new ModelCoreServiceImpl(build,null,null,null);
    }

    @Test void pureGenerationAndRejectedRequestsDoNotNeedAWorldOrSession() throws Exception {
        var api = service();
        assertTrue(api.features().contains(ModelCoreService.Feature.MODEL_TOOLTIP));
        var options = builder("PET").animation("JuMp").autoRotate(false).yaw(67.5).build();
        var result = CompletableFuture.supplyAsync(() -> api.tooltip(options,PackState.LOADED,FALLBACK)).get();
        assertTrue(result.rendered());
        assertEquals(VERSION,result.resourceVersion());
        var sprite = result.lore().stream().flatMap(c -> c.children().stream())
            .filter(ObjectComponent.class::isInstance).map(ObjectComponent.class::cast).findFirst().orElseThrow();
        assertEquals("modelcore:item/pet.p2",((SpriteObjectContents)sprite.contents()).sprite().asString());
        assertEquals(0x8224c1,sprite.color().value());
        for (var state : PackState.values()) if (state != PackState.LOADED)
            assertEquals(ModelTooltip.fallback(PACK_NOT_LOADED,FALLBACK),api.tooltip(options,state,FALLBACK));
        for (var entry : Map.of(builder("pet").animation("Walk").build(),AMBIGUOUS_ANIMATION,
                builder("pet").animation("1").build(),UNKNOWN_ANIMATION,
                builder("missing").build(),UNKNOWN_MODEL,builder("mesh").build(),UNSUPPORTED_MODEL,
                builder("old").build(),UNSUPPORTED_PACK).entrySet())
            assertEquals(ModelTooltip.fallback(entry.getValue(),FALLBACK),
                api.tooltip(entry.getKey(),PackState.LOADED,FALLBACK));
        api.close();
        assertEquals(ModelTooltip.fallback(UNAVAILABLE,FALLBACK),api.tooltip(options,PackState.LOADED,FALLBACK));
    }

    @Test void guiTagsKeepAllCameraBitsAndStopRotationOnPause() {
        for (var speed : DisplayAnimation.Speed.values()) for (int clip : new int[]{0,1,15}) {
            var opts = builder("pet").speed(speed).autoRotate(true).yaw(-5.625).pitch(-70).scale(.59).build();
            int rgb = TooltipRenderer.tag(opts,clip);
            assertEquals(2,rgb>>>22);
            var tag = GuiTag.decode(GuiTag.MARK | (rgb & 0x3fffff));
            assertEquals(63,tag.yaw());
            assertEquals(1,tag.pitch());
            assertEquals(5,tag.zoom());
            assertEquals(clip,tag.clip());
            assertEquals(speed != DisplayAnimation.Speed.PAUSED,tag.spin());
            assertEquals(speed.factor(),WorldTag.at(0,clip,tag.speed(),0).factor());
        }
        var motion = builder("pet").yaw(67.5).autoRotate(false);
        assertEquals(0x9624c1,TooltipRenderer.tag(motion.speed(2).build(),1));
        assertEquals(0x9e24c1,TooltipRenderer.tag(motion.paused(true).build(),1));
    }

    @Test void subLineOffsetsAndExtremesStayInsideTheAllocatedRows() {
        for(int w=24;w<=160;w++) for(int h=24;h<=158;h++) {
            int x=(w-18)/2, y=(h-18)/2;
            for(int sign : new int[]{-1,0,1}) {
                var options=builder("pet").canvas(w,h).offset(x*sign,-y*sign).build();
                var fit=TooltipRenderer.fit(options);
                int units=fit.fraction();
                assertTrue(units>=1 && units<=1906 && (units&3)!=0);
                int code=units-1-units/4;
                int side=16+code/10, top=10*(fit.anchor()-Math.max(1,(side+2)/20))+code%10;
                assertEquals(fit.side(),side);
                assertEquals(fit.top(),top);
                assertTrue(fit.anchor()>0 && fit.anchor()<options.rows());
                assertTrue(top>=0 && top+side<=options.canvasHeight());
                assertTrue(fit.left()>=0 && fit.left()+side<=w);
            }
        }
    }

    @Test void allLinesMeasureTheSameEvenWithInheritedLoreStyle() throws Exception {
        var api=service();
        for (int w : new int[]{24,25,81,104,159,160}) for (int h : new int[]{24,28,29,87,132,158})
            for (int y : new int[]{-3,0,3}) for(int bg : new int[]{-1,0x102030}) for(boolean bare : new boolean[]{true,false}) {
                var options=builder("pet").canvas(w,h).offset(3,y).background(bg).border(0xff1111).borderless(bare).build();
                var layout=TooltipRenderer.fit(options);
                var result=api.tooltip(options,PackState.LOADED,FALLBACK);
                assertEquals(options.rows(),result.lore().size());
                for(int i=0;i<options.rows();i++) {
                    var line=new Line();
                    line.accept(result.lore().get(i),Style.style(TextDecoration.ITALIC,TextDecoration.BOLD));
                    assertEquals(w,line.x);
                    assertEquals(i==layout.anchor()?1:0,line.sprites);
                    if (line.sprites==1) assertEquals(layout.left()+layout.fraction()/2048.,line.at);
                    assertEquals(bg>=0 && i==0,line.colors.contains(0x102030));
                    assertEquals(!bare && i==0,line.colors.contains(0xff1111));
                }
            }
    }

    private static final class Line {
        double x,at;
        int sprites;
        Set<Integer> colors=new HashSet<>();
        void accept(Component node,Style parent) {
            var style=node.style().merge(parent,Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
            assertEquals(TextDecoration.State.FALSE,style.decoration(TextDecoration.ITALIC));
            assertEquals(TextDecoration.State.FALSE,style.decoration(TextDecoration.BOLD));
            assertEquals(ShadowColor.none(),style.shadowColor());
            if(node instanceof ObjectComponent) { sprites++; at=x; x+=8; }
            else for(int code:((TextComponent)node).content().chars().toArray()) {
                if(style.font().asString().equals("modelcore:space"))
                    x+=(code>=0xe210?-1:1)*(1<<(code&15));
                else {
                    assertEquals("modelcore:tooltip",style.font().asString());
                    if (code>=0xe500 && code<0xe600) x+=(code>=0xe510?-1:1)*(1<<(code&15))/2048.;
                    else {
                        colors.add(style.color().value());
                        x+=(1<<(code&7))+1;
                    }
                }
            }
            assertTrue(x>=0 && x<=161);
            for(var child:node.children()) accept(child,style);
        }
    }

    @Test void packTransitionsNeverCarryReadinessAcrossResourceVersions() {
        var server = PacketDisplaysTest.proxy(org.bukkit.Server.class,(p,m,a)->{
            if (m.getName().equals("getOnlinePlayers")) return List.of();
            throw new AssertionError(m);
        });
        var plugin = PacketDisplaysTest.proxy(org.bukkit.plugin.Plugin.class,(p,m,a)->{
            if (m.getName().equals("getServer")) return server;
            throw new AssertionError(m);
        });
        UUID id=UUID.randomUUID();
        var viewer=PacketDisplaysTest.proxy(org.bukkit.entity.Player.class,(p,m,a)->switch(m.getName()) {
            case "isOnline" -> true;
            case "getUniqueId" -> id;
            default -> throw new AssertionError(m);
        });
        var packs=new PackPublisher(plugin);
        var old=new PackPublisher.Published(VERSION);
        var next=new PackPublisher.Published("b".repeat(40));
        assertFalse(packs.loaded(viewer,old));
        packs.deploy(PackPublisher.prepare(old,null,null,false));
        assertTrue(packs.confirm(viewer,old.hash()));
        assertTrue(packs.loaded(viewer,old));
        assertFalse(packs.loaded(viewer,next));
        packs.deploy(PackPublisher.prepare(next,null,null,false));
        assertFalse(packs.loaded(viewer,old));
        assertFalse(packs.loaded(viewer,next));
        assertFalse(packs.confirm(viewer,old.hash()));
        assertTrue(packs.confirm(viewer,next.hash()));
        assertTrue(packs.loaded(viewer,next));
        packs.deploy(PackPublisher.prepare(next,null,null,false));
        assertTrue(packs.loaded(viewer,next));
    }

    @Test void everyNativeTargetUsesOnlyTheSuppliedStaticFallback() throws Exception {
        Files.createDirectories(root.resolve("examples"));
        Files.createDirectories(root.resolve("pack"));
        Files.copy(V3.resolve("examples/lantern.bbmodel"),root.resolve("examples/lantern.bbmodel"));
        Files.writeString(root.resolve("pack/gallery.json"),"""
            [{"id":"pet","file":"examples/lantern.bbmodel","name":"Pet","backend":"native","animation":"static"}]
            """);
        for (var target:PackTarget.values()) {
            var options=new PackBuilder.Options(1,900,Duration.ofMinutes(1),256L<<20,root.resolve("cache"),
                PackBuilder.Profile.NATIVE_ONLY,target);
            Path out=root.resolve(target.client());
            PackBuilder.build(root,out,options,null);
            var build=ArtifactStore.validate(out,target,new Budget(Duration.ofMinutes(1),256L<<20),false);
            var api=new ModelCoreServiceImpl(build,null,null,null);
            assertTrue(api.modelsWith("model_tooltip").isEmpty());
            assertEquals(ModelTooltip.fallback(UNSUPPORTED_MODEL,FALLBACK),
                api.tooltip(builder("pet").build(),target.client(),build.pack().hash(),FALLBACK));
            assertEquals(ModelTooltip.fallback(UNSUPPORTED_MODEL,FALLBACK),
                api.tooltip(builder("pet").build(),PackState.LOADED,FALLBACK),target.client());
        }
    }
}

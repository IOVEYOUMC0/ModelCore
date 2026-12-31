package lab.modelcore.ce;

import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import lab.modelcore.FurnitureRuntime;
import lab.modelcore.api.DisplayAnimation;
import net.momirealms.craftengine.core.entity.furniture.element.FurnitureElementConfigs;
import net.momirealms.craftengine.core.plugin.compatibility.*;
import net.momirealms.craftengine.core.plugin.config.ConfigSection;
import net.momirealms.craftengine.core.plugin.compatibility.ModelProvider;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.parallel.Isolated;
import org.yaml.snakeyaml.Yaml;
import static org.junit.jupiter.api.Assertions.*;

/** Real CE core registry, parser, task ordering and optional provider signatures. */
@Isolated
final class CraftFurnitureTest {
    private static CraftFurniture bridge() {
        var config=new YamlConfiguration();
        var plugin=(Plugin)Proxy.newProxyInstance(Plugin.class.getClassLoader(),new Class<?>[]{Plugin.class},
            (p,m,a)->switch(m.getName()) {
                case "getConfig" -> config;
                case "getLogger" -> java.util.logging.Logger.getAnonymousLogger();
                default -> throw new AssertionError(m);
            });
        return new CraftFurniture(new FurnitureRuntime(plugin),"contract",true,true);
    }
    @Test void parseShippedFurnitureAndRejectInvalidOptions() throws Exception {
        var bridge=bridge();
        CraftElements.register(bridge);
        assertThrows(IllegalStateException.class,()->CraftElements.register(bridge));
        var data=ConfigSection.ofRoot(new Yaml().load(Files.readString(
            Path.of("examples/runtime-extension/craftengine/configuration/furniture.yml"))));
        var variants=data.getNonNullSection("furniture");
        var prefix=variants.getNonNullSection("demo:rotor").getNonNullSection("variants")
            .getNonNullSection("ground").getNonNullString("blueprint");
        assertEquals("demo_rotor",new CraftModels(bridge).createModel(prefix).id());
        var ground=variants.getNonNullSection("demo:assembly").getNonNullSection("variants").getNonNullSection("ground");
        var configs=ground.getList("elements",v->(CraftElements.Config)FurnitureElementConfigs.fromConfig(v.getAsSection()));
        assertEquals(2,configs.size());
        var base=configs.getFirst();
        var rotor=configs.getLast();
        assertEquals("demo_base",base.spec().model());
        assertEquals("rotor",rotor.spec().element());
        assertEquals("spin",rotor.spec().animation());
        var gated=variants.getNonNullSection("demo:assembly").getNonNullSection("variants").getNonNullSection("gated");
        var conditional=gated.getList("elements",v->(CraftElements.Config)FurnitureElementConfigs.fromConfig(v.getAsSection()));
        assertEquals(2,conditional.size());
        for(var config:conditional) assertTrue(config.create(null).conditional());
        assertEquals(.5f,rotor.y());
        assertEquals(DisplayAnimation.Speed.THREE_QUARTERS,rotor.spec().speed());
        assertEquals(1,rotor.spec().rotation().w(),1e-8);
        assertTrue(rotor.spec().path().contains("demo:assembly"),rotor.spec().path());
        assertTrue(rotor.spec().path().contains("ground"),rotor.spec().path());
        var anonymous=ConfigSection.of("furniture.demo:assembly.variants.ground",Map.of("elements",
            List.of(Map.of("type","modelcore:model","model","demo_base"),
                    Map.of("type","modelcore:model","model","demo_rotor"))));
        var keys=anonymous.getList("elements",v->
            ((CraftElements.Config)FurnitureElementConfigs.fromConfig(v.getAsSection())).spec().element());
        assertEquals(2,new HashSet<>(keys).size(),keys::toString);
        var path=rotor.spec().path();
        var invalid=Map.of("position","0,80,0","speed",1.2,"scale",Double.NaN,"model","../x",
            "backend","ray","yaw",Double.POSITIVE_INFINITY,"rotation","0,0,0,0","unsupported",0,"id","blueprint");
        invalid.forEach((key,value)->{
            var section=new HashMap<String,Object>(Map.of("type","modelcore:model","model","demo_rotor"));
            section.put(key,value);
            var error=assertThrows(RuntimeException.class,
                ()->FurnitureElementConfigs.fromConfig(ConfigSection.of(path,section)),key);
            assertTrue(error.toString().contains(path) && error.toString().contains(key),error::toString);
        });
        bridge.close();
    }

    @Test void rejectsConflictsForeignIdsAndStaleDelegates() {
        var bridge=bridge();
        Map<String,ModelProvider> providers=new HashMap<>();
        var manager=(CompatibilityManager)Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{CompatibilityManager.class},(p,m,args)->switch(m.getName()) {
                case "registerModelProvider" -> {
                    var provider=(ModelProvider)args[0]; providers.put(provider.plugin(),provider); yield null;
                }
                case "getModelProvider" -> providers.get(args[0]);
                default -> throw new AssertionError(m);
            });
        var tasks=new PluginTaskRegistry();
        tasks.registerTask(PluginTask.create(()->CraftModels.register(bridge,manager),"ModelCore"));
        assertThrows(IllegalArgumentException.class,()->tasks.registerTask(PluginTask.create(()->fail(),"ModelCore")));
        tasks.executeTasks();
        var provider=providers.get("ModelCore");
        assertNotNull(provider);
        assertThrows(IllegalStateException.class,()->CraftModels.register(bridge,manager));
        assertSame(provider,providers.get("ModelCore"));
        for(String name:List.of("unqualified","other/rotor","modelcore/","modelcore/modelcore/rotor","modelcore/../other"))
            assertNull(provider.createModel(name));
        assertEquals("demo_rotor",provider.createModel("modelcore/demo_rotor").id());
        assertEquals(17,provider.remapEntityId(17));
        bridge.close();
        assertNull(provider.createModel("modelcore/demo_rotor"));
    }

    @Test void trackingCallbacksOnlyCoalesceIntentAndDeferCeConditions() throws Exception {
        var bridge=bridge();
        var spec=new FurnitureRuntime.Spec("detail","demo_rotor","spin",DisplayAnimation.Speed.NORMAL,
            1,new lab.modelcore.api.BoneOverride.Rotation(0,0,0,1),"test",false);
        var guarded=new CraftElements.Config(bridge,spec,0,0,0,0,0,context->{
            throw new AssertionError("Condition evaluated on the tracking thread");
        });
        // Use a null identity as a tripwire. Any access to the platform player
        // during these calls will fail, including the default CE show() path.
        net.momirealms.craftengine.core.entity.player.Player viewer=null;
        var element=guarded.create(null);
        assertTrue(element.conditional());
        java.util.concurrent.CompletableFuture.runAsync(()->{
            for(int i=0;i<100;i++) {
                element.show(viewer);
                element.update(viewer);
                element.hide(viewer);
            }
            element.show(viewer);
            element.deactivate();
            element.activate();
            element.update(viewer);
        }).get(5,java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(element.viewers().isEmpty(),"late update must not recreate a previous connection");
        bridge.close();
        assertFalse(element.active());
    }
}

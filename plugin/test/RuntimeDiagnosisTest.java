package lab.modelcore;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lab.modelcore.RuntimeDiagnosis.*;
import lab.modelcore.RuntimeModules.Key;
import lab.modelcore.api.NativeDisplay.Representation;
import lab.modelcore.api.PackState;
import lab.modelcore.api.RuntimeSupport;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;
import static lab.modelcore.PacketDisplaysTest.proxy;
import static lab.modelcore.RuntimeDiagnosis.Fact.*;
import static org.junit.jupiter.api.Assertions.*;

final class RuntimeDiagnosisTest {
    private static final RuntimeSupport SUPPORTED=new RuntimeSupport(RuntimeSupport.Status.SUPPORTED,"Native PARTS","");
    private static final Action ACTION=new Action(YES,"idle");
    private static final View NO_VIEW=new View(null,UNKNOWN);
    private static final Pack READY=new Pack(Source.MODELCORE,"current","current",PackState.LOADED,YES,Blocker.NONE);
    private static final Pack FAILED=new Pack(Source.MODELCORE,"current","current",PackState.FAILED,NO,Blocker.PACK_FAILED);

    private static RuntimeModules without(Key key) {
        var enabled=EnumSet.copyOf(RuntimeModules.DEFAULTS.enabled());
        enabled.remove(key);
        return new RuntimeModules(enabled);
    }

    private static Instance instance(Scope scope,Fact sent,Fact tracking,Fact permission,Fact delivered) {
        return new Instance("pet","native","idle",scope,Transport.PAPER_PACKETS,Representation.PARTS,
            Representation.PARTS,Fallback.NONE,Isolation.PACKET,YES,YES,sent,tracking,permission,delivered,SUPPORTED,
            Set.of(Representation.PARTS));
    }

    private static RuntimeDiagnosis diagnosis(boolean online,String model,Action action,RuntimeModules modules,
            Pack pack,boolean requested,Instance instance) {
        return new RuntimeDiagnosis(online,model,"native",YES,1,action,modules,pack,SUPPORTED,requested,instance,NO_VIEW);
    }

    @Test void catalogModulesAndPackTakePriorityOverInstanceFailures() {
        var denied=instance(Scope.API,YES,YES,NO,NO);
        var defaults=RuntimeModules.DEFAULTS;
        var pending=new Pack(Source.PENDING,null,null,PackState.WAITING,UNKNOWN,Blocker.CATALOG_PENDING);
        assertEquals(Blocker.CATALOG_PENDING,diagnosis(false,null,ACTION,defaults,pending,true,null).blocker());
        assertEquals(Blocker.MODEL_MISSING,diagnosis(false,null,ACTION,defaults,FAILED,true,null).blocker());
        assertEquals(Blocker.ACTION_MISSING,diagnosis(false,"pet",new Action(NO,"unknown"),defaults,FAILED,true,denied).blocker());
        assertEquals(Blocker.WORLD_DISABLED,diagnosis(true,"pet",ACTION,without(Key.WORLD),FAILED,true,denied).blocker());
        assertEquals(Blocker.API_DISABLED,diagnosis(true,"pet",ACTION,without(Key.API),FAILED,true,denied).blocker());
        assertEquals(Blocker.OFFLINE,diagnosis(false,"pet",ACTION,defaults,FAILED,true,denied).blocker());
        assertEquals(Blocker.PACK_FAILED,diagnosis(true,"pet",ACTION,defaults,FAILED,true,denied).blocker());
        assertEquals(Blocker.AUDIENCE_DENIED,diagnosis(true,"pet",ACTION,defaults,READY,true,denied).blocker());
    }

    @Test void moduleBlockerFollowsTheSelectedDisplayScope() {
        assertEquals(Blocker.NONE,diagnosis(true,"pet",ACTION,without(Key.API),READY,true,
            instance(Scope.WORLD,YES,YES,YES,YES)).blocker());
        assertEquals(Blocker.CE_PROVIDER_DISABLED,diagnosis(true,"pet",ACTION,without(Key.PROVIDER),READY,true,
            instance(Scope.CE_PROVIDER,YES,YES,YES,YES)).blocker());
        assertEquals(Blocker.CE_ELEMENTS_DISABLED,diagnosis(true,"pet",ACTION,without(Key.ELEMENTS),READY,true,
            instance(Scope.CE_ELEMENTS,YES,YES,YES,YES)).blocker());
    }

    @Test void distinguishesChunkRangePermissionAndDeliveryEvidence() {
        assertEquals(Blocker.CHUNK_NOT_SENT,instance(Scope.API,NO,NO,UNKNOWN,NO).blocker());
        assertEquals(Blocker.OUT_OF_RANGE,instance(Scope.API,YES,NO,UNKNOWN,NO).blocker());
        assertEquals(Blocker.AUDIENCE_DENIED,instance(Scope.API,YES,YES,NO,NO).blocker());
        assertEquals(Blocker.NOT_DELIVERED,instance(Scope.API,YES,YES,UNKNOWN,NO).blocker());
        assertEquals(Blocker.NONE,instance(Scope.API,YES,YES,YES,YES).blocker());
    }

    @Test void preflightDoesNotAssumeAnInstanceAndSelectorsOnlyIdentifyDisplays() {
        var defaults=RuntimeModules.DEFAULTS;
        assertEquals(Blocker.NONE,diagnosis(true,"pet",ACTION,defaults,READY,false,null).blocker());
        assertEquals(Blocker.INSTANCE_MISSING,diagnosis(true,"pet",ACTION,defaults,READY,true,null).blocker());
        var id=UUID.fromString("f022f065-41b2-4d60-9653-deadbeef1234");
        assertEquals("d-deadbeef1234",RuntimeDiagnosis.selector(id));
        assertTrue(RuntimeDiagnosis.validSelector(RuntimeDiagnosis.selector(id)));
        assertTrue(RuntimeDiagnosis.selects(id,"d-DEADBEEF1234"));
        assertTrue(RuntimeDiagnosis.selects(id,id.toString()));
        assertFalse(RuntimeDiagnosis.validSelector("native-1"));
    }

    @Test void visitorCannotExecuteOrCompleteAnotherPlayersDiagnosis() {
        var output=new ArrayList<Component>();
        var visitor=proxy(CommandSender.class,(p,m,args)->switch(m.getName()) {
            case "hasPermission" -> { assertEquals(ModelCorePermissions.RELOAD,args[0]); yield false; }
            case "sendMessage" -> { output.add(assertInstanceOf(Component.class,args[0])); yield null; }
            default -> throw new AssertionError(m);
        });
        // No plugin or runtime is available: any target lookup or data access must fail this test.
        var command=new AdminCommand(null,null,null);
        assertTrue(command.execute(visitor,new String[]{"diagnose","OtherPlayer","pet","details"}));
        assertEquals(List.of(Component.text(LanguageMessages.builtin("admin.permission"),NamedTextColor.RED)),output);
        assertTrue(command.complete(visitor,new String[]{"diagnose","OtherPlayer","pet",""}).isEmpty());
    }
}

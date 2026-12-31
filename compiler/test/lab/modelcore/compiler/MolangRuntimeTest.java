package lab.modelcore.compiler;

import java.util.*;
import org.junit.jupiter.api.Test;

import static lab.modelcore.compiler.Data.map;
import static lab.modelcore.compiler.Molang.Source.*;
import static org.junit.jupiter.api.Assertions.*;

final class MolangRuntimeTest {
    @Test void boundedRuntimeProgramsFreezeParametersValidateVariablesAndShortCircuit() {
        var flag=new RuntimeAnimation.Variable("boolean",1,0,1,true);
        var variables=Map.of("flag",flag);
        var program=Molang.program("t.x=q.ground_speed; return v.flag && t.x>0 ? 1/t.x : 5",variables);
        assertEquals(Set.of("query.ground_speed","variable.flag"),program.inputs().keySet());
        assertTrue(program.cost()>0);
        assertEquals(5,program.at(0,0,null));
        assertEquals(.5,program.at(0,0,(key,args,t,life)->OptionalDouble.of(key.equals("variable.flag")?1:2)));
        assertThrows(IllegalArgumentException.class,()->program.at(0,0,(k,a,t,l)->OptionalDouble.of(Double.NaN)));
        assertThrows(IllegalArgumentException.class,()->program.at(0,0,(k,a,t,l)->OptionalDouble.of(.5)));
        assertEquals(41,Molang.program("q.health+query.max_health+q.is_on_ground",variables).at(0,0,null));
        assertEquals(0,Molang.program("math.cos(0)+3",variables).cost());
        var context=new Molang.Context(variables,map("q.health",7));
        var frozen=context.compile("query.health + 1",new HashMap<>());
        assertEquals(8,frozen.at(0,0,(key,args,t,life)->OptionalDouble.of(22)));
        assertTrue(frozen.inputs().isEmpty());
        assertThrows(IllegalArgumentException.class,()->new Molang.Context(variables,map("v.flag",1)));
        for(String invalid:List.of("v.flag=1","q.unknown","v.undeclared","1/0","math.mod(1,0)==0",
            "math.inverse_lerp(1,1,2)>0","math.random(0,1)","mod.call(0)","v.a=v.b; v.b=v.a; return v.a",
            "1+".repeat(513)+"1","(".repeat(65)+"1"+")".repeat(65))) {
            assertThrows(IllegalArgumentException.class,()->Molang.program(invalid,variables),invalid);
        }
    }

    @Test void classifiesParsedDependenciesAndReportsUnsupportedCode() {
        assertEquals(Set.of(CONSTANT),Molang.inspect("T.a=5; return math.sin(t.a*18)").sources());
        var report=Molang.inspect("q.health + Q.anim_time + q.is_first_person + mod.read('Case', 0)");
        assertEquals("",report.diagnostic());
        assertEquals(Set.of(TIME,CLIENT,SERVER,COMPLEX),report.sources());
        assertEquals(Map.of("query.health",SERVER,"query.anim_time",TIME,
            "query.is_first_person",CLIENT,"mod.read()",COMPLEX),report.inputs());
        assertFalse(Molang.inspect("math.random(0,1)").diagnostic().isEmpty());
        assertFalse(Molang.inspect("mod.read('missing)").diagnostic().isEmpty());
        assertFalse(Molang.inspect("v..invalid").diagnostic().isEmpty());
        assertThrows(IllegalArgumentException.class,()->Molang.compile("q.health",map()));
        assertThrows(IllegalArgumentException.class,()->Molang.compile("mod.read(4)",map()));
    }

    @Test void bindingsAreLocalAndQueriesKeepStringCase() {
        var params=map("query.health",2,"mod.read().x",7);
        var expr=Molang.compile("v.x=Q.health*2; return MOD.read('LeftHand',v.x,0,1,2).x+v.x",params);
        assertEquals(11,expr.at(.4));
        assertEquals(11,expr.at(.4,.8,(key,args,t,life)->OptionalDouble.empty()));
        assertEquals(26,expr.at(.4,.8,(key,args,t,life)->{
            assertEquals(.4,t);
            assertEquals(.8,life);
            if(key.equals("query.health")) return OptionalDouble.of(8);
            assertEquals("mod.read().x",key);
            assertEquals(List.of("LeftHand",16d,0d,1d,2d),args);
            assertThrows(UnsupportedOperationException.class,()->args.add(4));
            return OptionalDouble.of(10);
        }));
        assertThrows(IllegalArgumentException.class,
            ()->expr.at(0,0,(key,args,t,life)->OptionalDouble.of(Double.NaN)));
        assertEquals(11,expr.at(.4));
        var shared=new HashMap<String,Molang.Binding>();
        Molang.compile("v.x=3",map(),shared);
        assertThrows(IllegalArgumentException.class,
            ()->Molang.compile("v.x=4; v.y=5; return mod.missing",map(),shared));
        assertEquals(3,Molang.compile("v.x",map(),shared).at(0));
        assertThrows(IllegalArgumentException.class,()->Molang.compile("v.y",map(),shared));
    }

    @Test void optionalInputsUseTheirAuthoredFallbackOnly() {
        var e=Molang.compile("v.size ?? 1 ? 7 : 3",map());
        assertEquals(7,e.at(0));
        assertEquals(3,e.at(0,0,(k,a,t,l)->OptionalDouble.of(0)));
        assertEquals(5,Molang.compile("(v.x==0?5)+(v.x==1?8);",map("v.x",0)).at(0));
        assertEquals(0,Molang.compile("v.size??1",map("variable.size",0)).at(0));
        assertThrows(IllegalArgumentException.class,()->Molang.compile("v.size??",map()));
        assertThrows(IllegalArgumentException.class,()->Molang.compile("q.health??1",map()));
        assertThrows(IllegalArgumentException.class,()->Molang.compile("q.unknown?0",map()));
        assertThrows(IllegalArgumentException.class,
            ()->Molang.compile("mod.many("+"1,".repeat(16)+"1)",map("mod.many()",5)));
    }

    @Test void clocksAllowExplicitSimulationTimeButKeepLocalPhase() {
        var e=Molang.compile("query.anim_time + q.life_time + q.delta_time + q.time_stamp",map());
        assertEquals(21.3,e.at(.25,1),1e-8);
        assertEquals(3.25,e.at(.25,1,(k,a,t,l)->OptionalDouble.of(1)),1e-8);
        assertThrows(IllegalArgumentException.class,()->e.at(1,1,(k,a,t,l)->OptionalDouble.of(-1)));
    }

    @Test void sampledQuaternionAndMirroredChannelNeverChangeBakedBaseline() {
        var scene=new Scene();
        scene.bones.add(new Scene.Bone("joint","joint",-1,new double[3],new double[3]));
        var animator=map("quaternion_interpolation",true,"keyframes",List.of(
            map("time",0,"channel","rotation","data_points",List.of(map("z",0))),
            map("time",1,"channel","rotation","data_points",List.of(map("z","q.head_y_rotation"))),
            map("time",0,"channel","position","data_points",List.of(map("x","mod.offset")))));
        Animation.blockbench(scene,List.of(map("name","turn","length",1,"animators",map("joint",animator))),
            map("molang",map("query.head_y_rotation",0,"mod.offset",2)),true,Set.of());
        var action=Animation.select(scene,map()).getFirst();
        assertEquals(Map.of("query.head_y_rotation",SERVER,"mod.offset",SERVER),action.molangInputs());
        var pose=new Animation.Pose(scene);
        action.pose(scene,.5,pose,(name,arguments,seconds,life)->
            OptionalDouble.of(name.equals("query.head_y_rotation")?90:4));
        assertEquals(Math.sqrt(.5),pose.matrix[0],1e-8);
        assertEquals(-4,pose.matrix[3],1e-8);
        action.pose(scene,.5,pose);
        assertEquals(1,pose.matrix[0],1e-8);
        assertEquals(-2,pose.matrix[3],1e-8);
    }
}

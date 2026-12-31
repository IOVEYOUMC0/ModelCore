package lab.modelcore.api;

import java.util.*;
import org.junit.jupiter.api.Test;
import static lab.modelcore.api.BlockStructure.*;
import static lab.modelcore.api.StructureProjection.*;
import static org.junit.jupiter.api.Assertions.*;

class SceneProjectionTest {
    static final State STONE=new State("minecraft:stone");
    static final State LOG=new State("minecraft:oak_log",Map.of("axis","x","waterlogged","true"));
    static final State Z=new State("minecraft:oak_log",Map.of("axis","z"));
    static final Cell ZERO=new Cell(0,0,0),BASE=new Cell(100,64,-10);
    BlockStructure fixture() {
        var b=new Builder(new Cell(6,1,1)).origin(new Cell(2,0,0));
        int x=0;
        for(var s:List.of(LOG,LOG,STONE,STONE,State.AIR,STONE)) b.put(new Cell(x++,0,0),s,STATIC);
        return b.build();
    }

    @Test void perPlayerReadBudgetIncrementalAndReset() {
        var p=new Placement(BASE,1,true,Scale.FULL);
        var projection=new StructureProjection(fixture(),p,Set.of("waterlogged"));
        var other=new StructureProjection(fixture(),p,Set.of());
        var responses=new LinkedList<>(List.of(Z,LOG,LOG,State.AIR,STONE));
        var one=projection.check(2,c->Optional.of(responses.removeFirst()));
        assertEquals(Result.CORRECT,one.get(0).result());
        assertEquals(new Cell(100,64,-8),one.get(0).cell());
        assertEquals(Result.ORIENTATION,one.get(1).result());
        assertEquals(4,projection.pending());
        var two=projection.check(8,c->Optional.ofNullable(responses.poll()));
        assertEquals(List.of(Result.TYPE,Result.MISSING,Result.EXTRA,Result.UNKNOWN),two.stream().map(Diff::result).toList());
        assertEquals(6,other.pending());
        projection.changed(BASE); projection.changed(BASE); projection.changed(ZERO);
        assertEquals(1,projection.pending());
        assertEquals(Result.CORRECT,projection.check(1,c->Optional.of(STONE)).getFirst().result());
        projection.close(); projection.close();
        assertFalse(projection.checksEnabled());
        assertEquals(0,projection.snapshot().size());
        assertEquals(6,other.pending());
    }

    @Test void miniatureNeverTouchesWorldAndRotatesFacing() {
        for(var s:List.of(Scale.HALF,Scale.EIGHTH,Scale.SIXTEENTH)) {
            var p=new Placement(BASE,-1,true,s);
            var projection=new StructureProjection(fixture(),p,Set.of());
            assertEquals("south",p.orient(new State("minecraft:observer",Map.of("facing","east"))).properties().get("facing"));
            assertEquals(-10+2*s.factor(),p.display(new Cell(2,0,0)).z());
            assertFalse(projection.checksEnabled());
            projection.changed(BASE);
            assertTrue(projection.check(8,c->{ throw new AssertionError("miniature must not sample the world"); }).isEmpty());
        }
    }
}

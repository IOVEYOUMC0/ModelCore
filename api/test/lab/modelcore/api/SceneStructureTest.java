package lab.modelcore.api;

import static lab.modelcore.api.BlockStructure.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.io.*;
import java.util.zip.GZIPOutputStream;

class SceneStructureTest {
    static final State STONE=new State("minecraft:stone_bricks");
    static final State GLASS=new State("minecraft:glass");

    private Builder box(int n) {
        return new Builder(new Cell(n,n,n)).tile(STONE.name(),new Tile(1,Layer.OPAQUE))
            .tile(GLASS.name(),new Tile(2,Layer.TRANSPARENT));
    }
    private BlockStructure cube(boolean hollow) {
        var b=box(16);
        for(int z=0;z<16;z++) for(int y=0;y<16;y++) for(int x=0;x<16;x++) {
            if(!hollow || x==0 || x==15 || y==0 || y==15 || z==0 || z==15)
                b.put(new Cell(x,y,z),STONE,STATIC);
        }
        return b.build();
    }
    @Test void closedSolidAndHollow() {
        for(int i=-1;i<3;i++) {
            var volume=cube(false);
            long start=System.nanoTime();
            var mesh=volume.compile();
            long fresh=System.nanoTime()-start;
            start=System.nanoTime();
            var cached=volume.compile();
            long hit=System.nanoTime()-start;
            assertSame(mesh,cached);
            assertEquals(24576,volume.blocks().size()*6);
            assertEquals(1536,mesh.faces());
            assertTrue(mesh.warnings().isEmpty());
            if(i>=0) System.out.printf("structure 16^3 round=%d freshNs=%d cacheNs=%d cubes=%d faces=%d%n",
                i,fresh,hit,mesh.cubes().size(),mesh.faces());
        }
        assertEquals(1536+14*14*6,cube(true).compile().faces());
    }

    @Test void retainSeamsAndAddressableSurfaces() {
        var a=new Cell(0,0,0); var b=new Cell(1,0,0);
        assertEquals(10,box(3).put(a,STONE,STATIC).put(b,STONE,STATIC).build().compile().faces());
        for(var group:List.of(new Group("shaft","platform"),new Group("platform","handle")))
            assertEquals(12,box(3).put(a,STONE,STATIC).put(b,STONE,group).build().compile().faces());
        assertEquals(12,box(3).put(a,STONE,STATIC).put(b,GLASS,STATIC).build().compile().faces());
        assertEquals(12,box(3).put(a,STONE,STATIC).put(new Cell(0,0,2),STONE,STATIC).build().compile().faces());
    }

    @Test void nativeTexturesSeeOnlyRetainedFacesAndPreserveState() {
        var log=new State("demo:log",Map.of("axis","x"));
        var template=box(4).tile(log.name(),new Tile(20,Layer.OPAQUE))
            .put(new Cell(0,0,0),STONE,STATIC).put(new Cell(1,0,0),log,STATIC)
            .put(new Cell(2,0,0),GLASS,STATIC)
            .put(new Cell(0,1,0),STONE,new Group("piston","head")).build();
        var seen=new ArrayList<Face>();
        String geo=template.nativeGeometry("case_a",8,(state,side)->{
            if(state.equals(log)) {
                seen.add(side);
                return side==Face.EAST?"demo:block/end":"demo:block/bark";
            }
            return "minecraft:block/"+state.name().substring("minecraft:".length());
        });
        assertEquals(22,template.compile().faces());
        assertEquals(22,geo.split("material_instance",-1).length-1);
        assertFalse(seen.contains(Face.WEST));
        assertTrue(seen.contains(Face.EAST));
        assertTrue(geo.contains("demo:block/end") && geo.contains("minecraft:block/glass"));
        for(String bad:List.of("minecraft:block/../secret","test:block/foo\"","minecraft:item/paper","block/dirt"))
            assertThrows(IllegalArgumentException.class,()->template.nativeGeometry("test",1,(state,face)->bad));
        assertThrows(IllegalArgumentException.class,()->template.nativeGeometry("test",1,(state,face)->null));
    }

    private void triple(DataOutputStream out,String name,int a,int b,int c) throws IOException {
        out.writeByte(9); out.writeUTF(name); out.writeByte(3); out.writeInt(3);
        out.writeInt(a); out.writeInt(b); out.writeInt(c);
    }

    @Test void alternatePaletteAndDirectionalProperties() throws IOException {
        var bytes=new ByteArrayOutputStream();
        try(var out=new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeByte(10); out.writeUTF("");
            triple(out,"size",1,1,1);
            out.writeByte(9); out.writeUTF("palettes"); out.writeByte(9); out.writeInt(2);
            for(String name:List.of("minecraft:stone","minecraft:glass")) {
                out.writeByte(10); out.writeInt(1);
                out.writeByte(8); out.writeUTF("Name"); out.writeUTF(name); out.writeByte(0);
            }
            out.writeByte(9); out.writeUTF("blocks"); out.writeByte(10); out.writeInt(1);
            triple(out,"pos",0,0,0); out.writeByte(3); out.writeUTF("state"); out.writeInt(0);
            out.writeByte(0); out.writeByte(0);
        }
        assertEquals("minecraft:stone",parse(bytes.toByteArray()).palette().getFirst().name());
        var second=BlockStructure.read(new ByteArrayInputStream(bytes.toByteArray()),Map.of(),p->STATIC,1);
        assertEquals("minecraft:glass",second.palette().getFirst().name());
        assertThrows(IOException.class,()->BlockStructure.read(new ByteArrayInputStream(bytes.toByteArray()),Map.of(),p->STATIC,2));
        var placement=new StructureProjection.Placement(new Cell(0,0,0),1,true,StructureProjection.Scale.FULL);
        var input=new State("test:turn",Map.of("facing","east","west","low","rotation","15","axis","x","hinge","right","shape","inner_left"));
        assertEquals(Map.of("facing","north","south","low","rotation","5","axis","z","hinge","left","shape","inner_right"),
            placement.orient(input).properties());
        assertEquals(input,placement.orient(placement.orient(input)));
    }
    private byte[] nbt(int state,boolean gzip) throws IOException {
        var bytes=new ByteArrayOutputStream();
        try(var out=new DataOutputStream(gzip?new GZIPOutputStream(bytes):bytes)) {
            out.writeByte(10); out.writeUTF("");
            triple(out,"size",1,1,1);
            out.writeByte(9); out.writeUTF("palette"); out.writeByte(10); out.writeInt(1);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("test:missing");
            out.writeByte(10); out.writeUTF("Properties"); out.writeByte(8); out.writeUTF("facing");
            out.writeUTF("east"); out.writeByte(0); out.writeByte(0);
            out.writeByte(9); out.writeUTF("blocks"); out.writeByte(10); out.writeInt(1);
            triple(out,"pos",0,0,0);
            out.writeByte(3); out.writeUTF("state"); out.writeInt(state);
            out.writeByte(10); out.writeUTF("nbt"); out.writeByte(8); out.writeUTF("Command"); out.writeUTF("ignored");
            out.writeByte(0); out.writeByte(0); out.writeByte(0);
        }
        return bytes.toByteArray();
    }

    private BlockStructure parse(byte[] bytes) throws IOException {
        return BlockStructure.read(new ByteArrayInputStream(bytes),Map.of(),p->STATIC);
    }
    @Test void rawAndGzipVanillaStructure() throws IOException {
        for(boolean gzip:new boolean[]{true,false}) {
            var structure=parse(nbt(0,gzip));
            assertEquals(1,structure.palette().size());
            assertEquals(2,structure.compile().warnings().size());
            assertEquals(new Cell(0,0,0),structure.compile().warnings().get(1).pos());
            var geo=structure.geometry("demo",4,2,16);
            assertTrue(geo.contains("\"uv_rotation\":90"));
            assertFalse(geo.contains("Command"));
            assertThrows(IOException.class,()->parse(nbt(1,gzip)));
        }
    }

    @Test void rejectOversizedDepthVolumeAndLengths() throws IOException {
        assertThrows(IllegalArgumentException.class,()->box(41));
        var bytes=new ByteArrayOutputStream();
        try(var out=new DataOutputStream(bytes)) {
            for(int i=0;i<35;i++) { out.writeByte(10); out.writeUTF("deep"); }
        }
        assertThrows(IOException.class,()->parse(bytes.toByteArray()));
        assertThrows(IOException.class,()->parse(new byte[]{10,0,0,9,0,0,3,127,-1,-1,-1}));
        assertThrows(IOException.class,()->parse(new byte[8*1024*1024+1]));
    }
}

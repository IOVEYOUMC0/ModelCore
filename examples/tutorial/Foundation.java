import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import lab.modelcore.api.BlockStructure;
import static lab.modelcore.api.BlockStructure.*;

/** Offline structure-to-geometry step. Takes an optional vanilla Java Edition structure NBT file. */
public final class Foundation {
    public static void main(String[] args) throws Exception {
        var stone=new Tile(1,Layer.OPAQUE);
        BlockStructure structure;
        if(args.length==1) {
            var b=new Builder(new Cell(7,1,7)).origin(new Cell(3,0,3)).tile("minecraft:stone_bricks",stone);
            for(int x=0;x<7;x++) for(int z=0;z<7;z++)
                b.put(new Cell(x,0,z),new State("minecraft:stone_bricks"),STATIC);
            structure=b.build();
        } else structure=BlockStructure.read(Files.newInputStream(Path.of(args[1])),
            java.util.Map.of("minecraft:stone_bricks",stone),cell->STATIC);
        var mesh=structure.compile();
        System.out.println("faces="+mesh.faces()+" cubes="+mesh.cubes().size());
        for(var warning:mesh.warnings()) System.err.println(warning);
        Files.writeString(Path.of(args[0]),structure.geometry("gear_lesson",8,16,4),StandardCharsets.UTF_8);
    }
}

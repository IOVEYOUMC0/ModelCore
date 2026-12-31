import java.nio.file.*;
import java.util.Map;
import static lab.modelcore.api.BlockStructure.*;

/**
 * Offline export. Run with ModelCore-API.jar and a fresh output directory.
 * Pass an optional namespace:block/path to use an additional installed block pack.
 */
public final class BlockGallery {
    private static final State STONE=new State("minecraft:stone_bricks");
    private static final State WOOD=new State("minecraft:oak_log",Map.of("axis","y"));
    private static final State WINDOW=new State("minecraft:glass");
    private static final State INLAY=new State("demo:inlay");

    public static void main(String[] args) throws Exception {
        if(args.length<1 || args.length>2) throw new IllegalArgumentException("BlockGallery <directory> [namespace:block/path]");
        Path dir=Path.of(args[0]).resolve("blueprints").resolve("blocks");
        String inlay=args.length==2?args[1]:"minecraft:block/copper_block";
        String id=args.length==2?"custom_wall":"garden_wall";
        var opaque=new Tile(0,Layer.OPAQUE);
        var builder=new Builder(new Cell(5,3,1)).origin(new Cell(2,0,0))
            .tile(STONE.name(),opaque).tile(WOOD.name(),opaque).tile(INLAY.name(),opaque)
            .tile(WINDOW.name(),new Tile(0,Layer.TRANSPARENT));
        for(int x=0;x<5;x++) for(int y=0;y<3;y++) {
            var state=x==0 || x==4 ? WOOD : y==1 ? (x==2 ? INLAY : WINDOW) : STONE;
            builder.put(new Cell(x,y,0),state,STATIC);
        }
        var wall=builder.build();
        String geometry=wall.nativeGeometry(id,16,(state,face)->switch(state.name()) {
            case "minecraft:stone_bricks" -> "minecraft:block/stone_bricks";
            case "minecraft:oak_log" -> face==Face.UP || face==Face.DOWN
                ? "minecraft:block/oak_log_top" : "minecraft:block/oak_log";
            case "minecraft:glass" -> "minecraft:block/glass";
            case "demo:inlay" -> inlay;
            default -> throw new IllegalArgumentException("Missing material for "+state);
        });
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(id+".geo.json"),geometry,StandardOpenOption.CREATE_NEW);
        Files.writeString(dir.resolve(id+".ui.json"),"""
            {"backend":"native","native_block_textures":true}
            """,StandardOpenOption.CREATE_NEW);
        System.out.printf("%s: %d source faces, %d visible candidates, %d warnings%n",
            id,6*wall.blocks().size(),wall.compile().faces(),wall.compile().warnings().size());
    }
}

package lab.modelcore.api;

import java.io.*;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;

/**
 * Small, immutable Java Edition structure. No world access, command, tile-entity or fluid execution.
 * Origin is a local cell anchor. Cells use +X east, +Y up, +Z south. Compilation is per immutable template.
 */
public final class BlockStructure {
    public static final int MAX_VOLUME=65536;
    public record Cell(int x,int y,int z) {
        public Cell add(Cell p) { return new Cell(Math.addExact(x,p.x),Math.addExact(y,p.y),Math.addExact(z,p.z)); }
        public Cell subtract(Cell p) { return new Cell(Math.subtractExact(x,p.x),Math.subtractExact(y,p.y),Math.subtractExact(z,p.z)); }
    }
    public enum Face {
        WEST(-1,0,0), EAST(1,0,0), DOWN(0,-1,0), UP(0,1,0), NORTH(0,0,-1), SOUTH(0,0,1);
        final Cell step;
        Face(int x,int y,int z) { step=new Cell(x,y,z); }
    }
    public enum Layer { OPAQUE, TRANSPARENT, AIR }
    /** Texture index is a column in an author-supplied single-row atlas. */
    public record Tile(int index,Layer layer) {
        public Tile {
            if(index<0 || index>=4096) throw new IllegalArgumentException("tile index");
            Objects.requireNonNull(layer);
        }
    }
    public record State(String name,Map<String,String> properties) {
        public static final State AIR=new State("minecraft:air");
        public State(String name) { this(name,Map.of()); }
        public State {
            if(!name.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) throw new IllegalArgumentException("Invalid block id "+name);
            properties=Map.copyOf(properties);
        }
        public boolean air() { return name.equals("minecraft:air") || name.equals("minecraft:void_air") || name.equals("minecraft:cave_air"); }
    }
    /** Neighbors share face removal only inside the same movement *and* selection partition. */
    public record Group(String bone,String selection) {
        public Group {
            if(!bone.matches("[A-Za-z0-9_]+") || selection.isBlank()) throw new IllegalArgumentException("structure group");
        }
    }
    public record Block(int palette,Group group) {}
    public record Cube(Cell pos,State state,Tile tile,Group group,Set<Face> faces) {
        public Cube { faces=Set.copyOf(faces); }
    }
    public record Warning(Cell pos,String reason) {}
    public record Mesh(List<Cube> cubes,int faces,List<Warning> warnings) {
        public Mesh { cubes=List.copyOf(cubes); warnings=List.copyOf(warnings); }
    }

    private final Cell size,origin;
    private final List<State> palette;
    private final Map<Cell,Block> blocks;
    private final List<Warning> warnings;
    private final Map<String,Tile> tiles;
    private volatile Mesh cached;
    public static final Group STATIC=new Group("platform","platform");
    private static final Tile UNKNOWN=new Tile(0,Layer.OPAQUE);

    private BlockStructure(Builder source) {
        size=source.size; origin=source.origin;
        palette=List.copyOf(source.indices.keySet());
        blocks=Collections.unmodifiableMap(new LinkedHashMap<>(source.blocks));
        tiles=Map.copyOf(source.tiles);
        warnings=List.copyOf(source.warnings);
    }
    public static final class Builder {
        private final Cell size;
        private Cell origin=new Cell(0,0,0);
        private final Map<State,Integer> indices=new LinkedHashMap<>();
        private final Map<Cell,Block> blocks=new LinkedHashMap<>();
        private final List<Warning> warnings=new ArrayList<>();
        private final Map<String,Tile> tiles=new HashMap<>();
        public Builder(Cell size) {
            if(size.x<1 || size.y<1 || size.z<1 || size.x>512 || size.y>512 || size.z>512 ||
                size.x*size.y*size.z>MAX_VOLUME) throw new IllegalArgumentException("Invalid structure dimensions "+size);
            this.size=size;
        }
        private void check(Cell c) {
            if(c.x<0 || c.x>=size.x || c.y<0 || c.y>=size.y || c.z<0 || c.z>=size.z)
                throw new IllegalArgumentException("Outside structure: "+c);
        }
        public Builder origin(Cell c) { check(c); origin=c; return this; }
        public Builder tile(String name,Tile tile) {
            tiles.put(Objects.requireNonNull(name),Objects.requireNonNull(tile));
            return this;
        }
        /** Explicit air is a required empty cell. Unspecified cells are ignored. */
        public Builder put(Cell c,State state,Group group) {
            check(c);
            Objects.requireNonNull(state); Objects.requireNonNull(group);
            if(blocks.containsKey(c)) throw new IllegalArgumentException("Duplicate block "+c);
            int index=indices.computeIfAbsent(state,k->indices.size());
            blocks.put(c,new Block(index,group));
            return this;
        }
        public BlockStructure build() { return new BlockStructure(this); }
    }
    public Cell size() { return size; }
    public Cell origin() { return origin; }
    public List<State> palette() { return palette; }
    public Map<Cell,Block> blocks() { return blocks; }
    private Tile tile(State state) { return state.air()?new Tile(0,Layer.AIR):tiles.getOrDefault(state.name,UNKNOWN); }
    private State state(Block block) { return palette.get(block.palette); }

    /** Conservative unit faces, retaining independent UVs and all moving, selectable and transparent boundaries. */
    public synchronized Mesh compile() {
        if(cached!=null) return cached;
        var notes=new ArrayList<>(warnings);
        var cubes=new ArrayList<Cube>();
        int count=0;
        for(var e:blocks.entrySet()) {
            var pos=e.getKey(); var b=e.getValue(); var s=state(b);
            var t=tile(s);
            if(t.layer==Layer.AIR) continue;
            if(!tiles.containsKey(s.name)) notes.add(new Warning(pos,"Unknown "+s.name+" rendered as diagnostic cube (tile 0)"));
            if(s.properties.containsKey("waterlogged") && s.properties.get("waterlogged").equals("true"))
                notes.add(new Warning(pos,"No water overlay"));
            var faces=EnumSet.allOf(Face.class);
            if(t.layer==Layer.OPAQUE) for(var side:Face.values()) {
                var neighbor=blocks.get(pos.add(side.step));
                if(neighbor!=null && b.group.equals(neighbor.group) && tile(state(neighbor)).layer==Layer.OPAQUE)
                    faces.remove(side);
            }
            if(!faces.isEmpty()) cubes.add(new Cube(pos,s,t,b.group,faces));
            count+=faces.size();
        }
        return cached=new Mesh(cubes,count,notes);
    }

    /** Bedrock geometry for the existing CLI. Per-side UVs use a supplied atlas. No Minecraft client files required. */
    public String geometry(String model,int tilePixels,int columns,int unitsPerBlock) {
        return geometry(model,tilePixels,columns,unitsPerBlock,null);
    }

    /**
     * Export already culled full cubes for a static Native blueprint with
     * {@code native_block_textures: true}. Resolve each retained face to a
     * {@code namespace:block/path} sprite in the client pack stack. The callback
     * can inspect block state properties. No world reads or image copies occur.
     * Declare opacity using {@link Builder#tile} before building the structure.
     */
    public String nativeGeometry(String model,int unitsPerBlock,BiFunction<State,Face,String> texture) {
        return geometry(model,16,1,unitsPerBlock,Objects.requireNonNull(texture));
    }
    private static final java.util.regex.Pattern SPRITE=java.util.regex.Pattern.compile(
        "[a-z0-9_-][a-z0-9_.-]*:block/[a-z0-9_-][a-z0-9_.-]*(?:/[a-z0-9_-][a-z0-9_.-]*)*");
    private String geometry(String model,int tilePixels,int columns,int unitsPerBlock,
                            BiFunction<State,Face,String> texture) {
        if(!model.matches("[a-z0-9_]+") || tilePixels<1 || tilePixels>256 || columns<1 || columns>4096 ||
                unitsPerBlock<1 || unitsPerBlock>64) throw new IllegalArgumentException("Invalid geometry settings");
        var groups=new LinkedHashMap<String,List<Cube>>();
        for(var cube:compile().cubes) groups.computeIfAbsent(cube.group.bone,k->new ArrayList<>()).add(cube);
        var bones=new StringJoiner(",");
        for(var e:groups.entrySet()) {
            var cubes=new StringJoiner(",");
            for(var cube:e.getValue()) {
                if(texture==null && cube.tile.index>=columns)
                    throw new IllegalArgumentException("Tile outside atlas at "+cube.pos);
                var p=cube.pos.subtract(origin);
                var faces=new StringJoiner(",");
                for(var side:Face.values()) if(cube.faces.contains(side)) {
                    int turn=0;
                    if(side==Face.UP || side==Face.DOWN) turn=switch(cube.state.properties.getOrDefault("facing","north")) {
                        case "east" -> 90;
                        case "south" -> 180;
                        case "west" -> 270;
                        default -> 0;
                    };
                    String material="";
                    if(texture!=null) {
                        String sprite=texture.apply(cube.state,side);
                        if(sprite==null || sprite.length()>200 || !SPRITE.matcher(sprite).matches())
                            throw new IllegalArgumentException("Expected namespace:block/path for "+cube.state+" "+side+" at "+cube.pos);
                        material="\"material_instance\":\""+sprite+"\",";
                    }
                    int u=texture==null?tilePixels*cube.tile.index:0;
                    faces.add("\""+side.name().toLowerCase(Locale.ROOT)+"\":{"+material+"\"uv\":["+u+",0],\"uv_size\":["+
                        tilePixels+","+tilePixels+"],\"uv_rotation\":"+turn+"}");
                }
                cubes.add("{\"origin\":["+p.x*unitsPerBlock+","+p.y*unitsPerBlock+","+p.z*unitsPerBlock+
                    "],\"size\":["+unitsPerBlock+","+unitsPerBlock+","+unitsPerBlock+"],\"uv\":{"+faces+"}}");
            }
            bones.add("{\"name\":\""+e.getKey()+"\",\"pivot\":[0,0,0],\"cubes\":["+cubes+"]}");
        }
        if(groups.isEmpty()) throw new IllegalStateException("No structure geometry");
        return "{\"format_version\":\"1.12.0\",\"minecraft:geometry\":[{\"description\":{\"identifier\":\"geometry."+
            model+"\",\"texture_width\":"+(tilePixels*columns)+",\"texture_height\":"+tilePixels+"},\"bones\":["+bones+"]}]}";
    }

    /**
     * Accepts raw or gzip Java structure NBT. Consumes and closes input. Uses the first palette.
     * Block entity NBT and entities are parsed only as bounded data and never applied to a world.
     */
    public static BlockStructure read(InputStream input,Map<String,Tile> atlas,Function<Cell,Group> groups) throws IOException {
        return read(input,atlas,groups,0);
    }
    /** Select a zero-based Java structure palette. No palette is chosen at random. */
    public static BlockStructure read(InputStream input,Map<String,Tile> atlas,Function<Cell,Group> groups,
                                      int palette) throws IOException {
        Objects.requireNonNull(groups);
        try(var raw=new BufferedInputStream(input)) {
            raw.mark(2);
            boolean gzip=raw.read()==31 && raw.read()==139;
            raw.reset();
            try(var bounded=gzip?new GZIPInputStream(raw):raw) {
                byte[] bytes=bounded.readNBytes(8*1024*1024+1);
                if(bytes.length>8*1024*1024) throw new IOException("Structure larger than 8 MiB");
                var nbt=new Reader(new DataInputStream(new ByteArrayInputStream(bytes)));
                if(nbt.in.readUnsignedByte()!=10) throw new IOException("Expected root compound");
                nbt.in.readUTF();
                var root=map(nbt.value(10,0));
                if(nbt.in.available()!=0) throw new IOException("Unexpected trailing bytes");
                var builder=new Builder(cell(root.get("size")));
                atlas.forEach(builder::tile);
                var states=new ArrayList<State>();
                if(root.containsKey("palette")==root.containsKey("palettes"))
                    throw new IOException("Expected exactly one of palette and palettes");
                var alternatives=root.containsKey("palettes")?list(root.get("palettes")):List.of(root.get("palette"));
                if(palette<0 || palette>=alternatives.size()) throw new IOException("Unknown palette "+palette+" of "+alternatives.size());
                int width=list(alternatives.getFirst()).size();
                if(width>MAX_VOLUME) throw new IOException("Palette exceeds "+MAX_VOLUME);
                for(var alt:alternatives) if(list(alt).size()!=width) throw new IOException("Inconsistent palette size");
                for(var entry:list(alternatives.get(palette))) {
                    var data=map(entry);
                    var props=new HashMap<String,String>();
                    if(data.containsKey("Properties")) for(var e:map(data.get("Properties")).entrySet())
                        props.put(string(e.getKey()),string(e.getValue()));
                    states.add(new State(string(data.get("Name")),props));
                }
                for(var entry:list(root.get("blocks"))) {
                    var data=map(entry);
                    var pos=cell(data.get("pos"));
                    int id=integer(data.get("state"));
                    if(id<0 || id>=states.size()) throw new IOException("Invalid palette index "+id+" at "+pos);
                    if(data.containsKey("nbt")) builder.warnings.add(new Warning(pos,"Block entity data ignored"));
                    builder.put(pos,states.get(id),groups.apply(pos));
                }
                if(root.containsKey("entities") && !list(root.get("entities")).isEmpty())
                    builder.warnings.add(new Warning(builder.origin,"Entities ignored"));
                return builder.build();
            }
        } catch(IllegalArgumentException invalid) {
            throw new IOException("Invalid structure: "+invalid.getMessage(),invalid);
        }
    }
    private static String string(Object x) throws IOException {
        if(x instanceof String s) return s;
        throw new IOException("Expected string");
    }
    private static int integer(Object x) throws IOException {
        if(x instanceof Integer v) return v;
        throw new IOException("Expected integer");
    }
    private static Map<?,?> map(Object x) throws IOException {
        if(x instanceof Map<?,?> m) return m;
        throw new IOException("Expected compound");
    }
    private static List<?> list(Object x) throws IOException {
        if(x instanceof List<?> a) return a;
        throw new IOException("Expected list");
    }
    private static Cell cell(Object x) throws IOException {
        var a=list(x);
        if(a.size()!=3) throw new IOException("Expected xyz position");
        return new Cell(integer(a.get(0)),integer(a.get(1)),integer(a.get(2)));
    }
    private static final class Reader {
        final DataInputStream in;
        int remaining=1_000_000;
        Reader(DataInputStream in) { this.in=in; }
        private int length() throws IOException {
            int n=in.readInt();
            if(n<0 || n>remaining) throw new IOException("NBT element limit");
            return n;
        }
        Object value(int t,int depth) throws IOException {
            if(depth>32 || --remaining<0) throw new IOException("NBT structure limit");
            return switch(t) {
                case 1 -> in.readByte();
                case 2 -> in.readShort();
                case 3 -> in.readInt();
                case 4 -> in.readLong();
                case 5 -> in.readFloat();
                case 6 -> in.readDouble();
                case 7,11,12 -> {
                    int n=length();
                    remaining-=n;
                    in.skipNBytes((long)n*(t==7?1:t==11?4:8));
                    yield Boolean.FALSE;
                }
                case 8 -> in.readUTF();
                case 9 -> {
                    int tag=in.readUnsignedByte(),n=length();
                    if(tag>12 || tag==0 && n!=0) throw new IOException("Invalid NBT list type");
                    var values=new ArrayList<Object>(Math.min(n,512));
                    for(int i=0;i<n;i++) values.add(value(tag,depth+1));
                    yield values;
                }
                case 10 -> {
                    var fields=new LinkedHashMap<String,Object>();
                    for(int tag;(tag=in.readUnsignedByte())!=0;) {
                        var name=in.readUTF();
                        if(fields.put(name,value(tag,depth+1))!=null) throw new IOException("Duplicate NBT key");
                    }
                    yield fields;
                }
                default -> throw new IOException("Invalid NBT type "+t);
            };
        }
    }
}

package lab.modelcore.api;

import java.util.*;
import java.util.function.Function;
import lab.modelcore.api.BlockStructure.Cell;
import lab.modelcore.api.BlockStructure.State;

/**
 * Owner-thread, read-only projection of an immutable structure. Coordinate checks use a grid-aligned,
 * full-size placement only. Smaller sizes have no access to the snapshot reader.
 */
public final class StructureProjection implements AutoCloseable {
    public enum Scale {
        FULL(1), HALF(2), EIGHTH(8), SIXTEENTH(16);
        private final int divisor;
        Scale(int n) { divisor=n; }
        public float factor() { return 1f/divisor; }
    }
    public enum Result { CORRECT, MISSING, TYPE, ORIENTATION, EXTRA, UNKNOWN }
    public record Diff(Cell cell,State expected,Optional<State> actual,Result result) {}
    public record Placement(Cell anchor,int turns,boolean mirrorX,Scale scale) {
        public Placement {
            Objects.requireNonNull(anchor); Objects.requireNonNull(scale);
            turns=Math.floorMod(turns,4);
        }
        /** Mirror local X before rotating clockwise around +Y, viewed from above. */
        public Cell map(Cell delta) {
            int x=mirrorX?Math.negateExact(delta.x()):delta.x(),z=delta.z();
            for(int i=0;i<turns;i++) { int old=x; x=Math.negateExact(z); z=old; }
            return anchor.add(new Cell(x,delta.y(),z));
        }
        /** Continuous display coordinate. The anchor never moves when changing the scale. */
        public ModelScene.Pose display(Cell delta) {
            var c=map(delta).subtract(anchor);
            float s=scale.factor();
            return ModelScene.Pose.at(anchor.x()+c.x()*s,anchor.y()+c.y()*s,anchor.z()+c.z()*s,-90*turns,s);
        }
        public State orient(State state) {
            var props=new HashMap<>(state.properties());
            var directions=List.of("north","east","south","west");
            int face=directions.indexOf(props.getOrDefault("facing",""));
            if(face>=0) props.put("facing",directions.get(Math.floorMod((mirrorX?-face:face)+turns,4)));
            if(turns%2!=0 && Set.of("x","z").contains(props.getOrDefault("axis","")))
                props.put("axis",props.get("axis").equals("x")?"z":"x");
            // Cardinal connections use direction names as keys, including fences and walls.
            for(var k:directions) props.remove(k);
            for(int i=0;i<4;i++) {
                String value=state.properties().get(directions.get(i));
                if(value!=null) props.put(directions.get(Math.floorMod((mirrorX?-i:i)+turns,4)),value);
            }
            if(props.getOrDefault("rotation","").matches("[0-9]|1[0-5]")) {
                int index=Integer.parseInt(props.get("rotation"));
                props.put("rotation",Integer.toString(Math.floorMod((mirrorX?-index:index)+4*turns,16)));
            }
            if(mirrorX) {
                for(String k:List.of("hinge","type","shape")) props.computeIfPresent(k,(key,value)->switch(value) {
                    case "left" -> "right";
                    case "right" -> "left";
                    case "outer_left" -> "outer_right";
                    case "outer_right" -> "outer_left";
                    case "inner_left" -> "inner_right";
                    case "inner_right" -> "inner_left";
                    default -> value;
                });
            }
            return new State(state.name(),props);
        }
    }

    private final Map<Cell,State> expected=new LinkedHashMap<>();
    private final LinkedHashSet<Cell> dirty=new LinkedHashSet<>();
    private final Set<String> ignore;
    private final Map<Cell,Diff> results=new LinkedHashMap<>();
    private final Placement placement;
    private boolean closed;

    public StructureProjection(BlockStructure template,Placement placement,Set<String> ignoredProperties) {
        this.placement=Objects.requireNonNull(placement);
        ignore=Set.copyOf(ignoredProperties);
        if(placement.scale!=Scale.FULL) return;
        var states=template.palette().stream().map(placement::orient).toList();
        template.blocks().forEach((pos,b)->expected.put(placement.map(pos.subtract(template.origin())),states.get(b.palette())));
        dirty.addAll(expected.keySet());
    }
    public Placement placement() { return placement; }
    public boolean checksEnabled() { return !closed && placement.scale==Scale.FULL; }
    public int pending() { return dirty.size(); }
    public Map<Cell,Diff> snapshot() { return Map.copyOf(results); }
    public void changed(Cell cell) { if(expected.containsKey(cell)) dirty.add(cell); }
    public void refresh() { dirty.addAll(expected.keySet()); }

    /** Supply Optional.empty for unloaded chunks. Mark those positions dirty again on chunk load. */
    public List<Diff> check(int budget,Function<Cell,Optional<State>> readLoadedOnly) {
        if(budget<1 || budget>4096) throw new IllegalArgumentException("Expected 1..4096 cells per tick");
        if(!checksEnabled() || dirty.isEmpty()) return List.of();
        var changes=new ArrayList<Diff>();
        var iter=dirty.iterator();
        while(iter.hasNext() && budget-->0) {
            var c=iter.next();
            var goal=expected.get(c);
            var actual=readLoadedOnly.apply(c);
            Result status=actual.map(s->compare(goal,s)).orElse(Result.UNKNOWN);
            var next=new Diff(c,goal,actual,status);
            if(!next.equals(results.put(c,next))) changes.add(next);
            iter.remove();
        }
        return List.copyOf(changes);
    }
    private Result compare(State goal,State actual) {
        if(goal.air()) return actual.air()?Result.CORRECT:Result.EXTRA;
        if(actual.air()) return Result.MISSING;
        if(!goal.name().equals(actual.name())) return Result.TYPE;
        for(var prop:goal.properties().entrySet()) if(!ignore.contains(prop.getKey()) &&
            !prop.getValue().equals(actual.properties().get(prop.getKey())))
            return switch(prop.getKey()) {
                case "facing","axis","rotation","hinge" -> Result.ORIENTATION;
                default -> Result.TYPE;
            };
        return Result.CORRECT;
    }
    @Override public void close() {
        closed=true;
        dirty.clear();
        expected.clear();
        results.clear();
    }
}

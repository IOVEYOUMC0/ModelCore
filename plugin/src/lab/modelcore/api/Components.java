package lab.modelcore.api;

import java.util.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Immutable authored selectors. Re-resolve on replacement instead of retaining dense indices. */
public final class Components {
    private Components() {}
    public enum Style { NONE, TINT, DIM, ISOLATE, OUTLINE, OUTLINE_TWO, EXPLODE }
    public enum Color { GOLD, CYAN }
    public record Term(String path,boolean descendants,boolean exclude) {
        public Term {
            path=Objects.requireNonNull(path).strip();
            if(path.startsWith("/")) path=path.substring(1);
            if(path.isBlank()) throw new IllegalArgumentException("Empty component");
        }
    }
    public record Query(List<Term> terms) {
        public Query {
            terms=List.copyOf(terms);
            if(terms.size()>256) throw new IllegalArgumentException("Too many selectors");
        }
        public static Query exact(String path) { return new Query(List.of(new Term(path,false,false))); }
        /** An author-defined visual leaf sharing its parent bone's transform. */
        public static Query visual(String name) {
            if(!name.matches("[a-z0-9_.-]{1,48}")) throw new IllegalArgumentException("Invalid visual component "+name);
            return exact("visual:"+name);
        }
        public static Query tree(String path) { return new Query(List.of(new Term(path,true,false))); }
        public static Query region(PartRegion region) { return exact(region.node()); }
        public static Query tag(String name,Map<String,List<String>> tags) {
            if(!tags.containsKey(name)) throw new IllegalArgumentException("Unknown tag "+name);
            return new Query(tags.get(name).stream().map(p->new Term(p,true,false)).toList());
        }
        public Query union(Query other) {
            var out=new ArrayList<>(terms);
            out.addAll(other.terms);
            return new Query(out);
        }
        public Query without(String path) { return union(new Query(List.of(new Term(path,true,true)))); }
    }
    public record Highlight(Query query,Style style,Color color,boolean strict) {
        public Highlight {
            Objects.requireNonNull(query);
            Objects.requireNonNull(style);
            Objects.requireNonNull(color);
        }
    }
    /** One immutable table per physical resource. Bits are local to that resource. */
    public static final class Index {
        public static final Index EMPTY=new Index(List.of(),List.of());
        private final List<BoneNode> nodes;
        private final List<String> paths;
        private final Map<String,List<Integer>> lookup;
        private final List<Integer> bits;
        // Cache only successful immutable queries on this physical version. Never
        // expose the cached BitSet directly or carry a dense mask through reload.
        private final SequencedMap<Query,BitSet> compiled=new LinkedHashMap<>(16,.75f,true);
        private final SequencedMap<Query,Integer> masks=new LinkedHashMap<>(16,.75f,true);
        private static <T> T remember(SequencedMap<Query,T> cache,Query query,T value) {
            if(cache.size()==128) cache.pollFirstEntry();
            cache.put(query,value);
            return value;
        }
        public Index(List<BoneNode> nodes,List<Integer> bits) {
            this.nodes=List.copyOf(nodes);
            this.bits=List.copyOf(bits);
            if(nodes.size()!=bits.size() || nodes.size()>65536) throw new IllegalArgumentException("Component count");
            var names=new ArrayList<String>();
            var aliases=new HashMap<String,List<Integer>>();
            for(int i=0;i<nodes.size();i++) {
                var n=nodes.get(i);
                var path=new ArrayDeque<String>();
                for(int j=i;j!=-1;j=nodes.get(j).parent()) {
                    if(j<0 || j>=nodes.size() || path.size()>=256) throw new IllegalArgumentException("Invalid component ancestry");
                    path.addFirst(nodes.get(j).name());
                }
                String full=String.join("/",path);
                names.add(full);
                for(var key:new LinkedHashSet<>(List.of(full,n.key(),n.id(),n.name())))
                    if(!key.isBlank()) aliases.computeIfAbsent(key,k->new ArrayList<>()).add(i);
            }
            lookup=aliases;
            paths=List.copyOf(names);
        }
        public static Index of(List<BoneNode> nodes) {
            return new Index(nodes,Collections.nCopies(nodes.size(),0));
        }
        public List<BoneNode> nodes() { return nodes; }
        public List<String> paths() { return paths; }
        public Set<String> keys(Query query) {
            var selected=resolve(query);
            var keys=new LinkedHashSet<String>();
            selected.stream().forEach(i->keys.add(nodes.get(i).key()));
            return Collections.unmodifiableSet(keys);
        }
        public synchronized int mask(Query query) {
            var cached=masks.get(query);
            if(cached!=null) return cached;
            var selected=resolve(query);
            int value=0,others=0,count=0,last=0;
            for(int i=0;i<bits.size();i++) {
                int key=bits.get(i);
                if(key==0) continue;
                if(selected.get(i)) { value|=key&2047; count++; last=key; }
                else others|=key&2047;
            }
            if((value&others)==0) return remember(masks,query,value);
            if(count==1) return remember(masks,query,2048|(last>>11));
            throw new IllegalArgumentException("selection_crosses_compiled_groups");
        }
        public synchronized BitSet resolve(Query query) {
            var cached=compiled.get(query);
            if(cached!=null) return (BitSet)cached.clone();
            BitSet include=new BitSet(),exclude=new BitSet();
            for(var term:query.terms()) {
                var matches=lookup.getOrDefault(term.path(),List.of());
                if(matches.size()!=1) throw new IllegalArgumentException((matches.isEmpty()?"Missing ":"Ambiguous ")+term.path()
                    +" "+matches.stream().map(i->paths.get(i)+" ["+nodes.get(i).key()+"]").toList());
                int index=matches.getFirst();
                var result=term.exclude()?exclude:include;
                result.set(index);
                // Selecting a complete bone still includes the geometry split out for visual inspection.
                if(!term.descendants()) for(int i=index+1;i<nodes.size();i++)
                    if(nodes.get(i).parent()==index && nodes.get(i).key().startsWith("visual:")) result.set(i);
                if(term.descendants()) for(int i=0;i<nodes.size();i++)
                    for(int parent=nodes.get(i).parent();parent>=0;parent=nodes.get(parent).parent())
                        if(parent==index) { result.set(i); break; }
            }
            include.andNot(exclude);
            remember(compiled,query,(BitSet)include.clone());
            return include;
        }
    }
    /** One scope per session. Null viewer denotes a shared layer. Newest wins equal priority. */
    public static final class Layers implements AutoCloseable {
        private record Entry(UUID viewer,int priority,Highlight effect) {}
        private final Map<Long,Entry> entries=new LinkedHashMap<>();
        private long sequence;
        private boolean closed;
        public final class Handle implements AutoCloseable {
            private final long id;
            private Handle(long id) { this.id=id; }
            public boolean active() { return entries.containsKey(id); }
            public void close() { entries.remove(id); }
        }
        public Handle put(UUID viewer,int priority,Highlight effect) {
            if(closed) throw new IllegalStateException("Session closed");
            entries.put(++sequence,new Entry(viewer,priority,Objects.requireNonNull(effect)));
            return new Handle(sequence);
        }
        public Optional<Highlight> effective(UUID viewer) {
            Entry best=null;
            for(var e:entries.values()) if((e.viewer()==null || e.viewer().equals(viewer)) && (best==null || e.priority()>=best.priority())) best=e;
            return best==null?Optional.empty():Optional.of(best.effect());
        }
        public void leave(UUID viewer) {
            Objects.requireNonNull(viewer);
            entries.values().removeIf(e->viewer.equals(e.viewer()));
        }
        public void close() { closed=true; entries.clear(); }
    }
    /** Paper owner thread. Only suppress nonmembers. NativeLooks composes this with the current outfit. */
    public static ViewerAppearance.Handle isolate(NativeDisplay display,Plugin owner,Player viewer,int priority,Query query) {
        var index=Index.of(display.boneNodes());
        var selected=index.resolve(query);
        if(selected.isEmpty()) throw new IllegalArgumentException("No selected component");
        var rules=new ArrayList<ViewerAppearance.Visibility>();
        for(int i=0;i<index.nodes().size();i++) if(!selected.get(i) && !index.nodes().get(i).locator())
            rules.add(new ViewerAppearance.Visibility(index.nodes().get(i).key(),false,false));
        return display.appearance(owner,viewer,priority,new ViewerAppearance("","",NativeDisplay.Representation.PARTS,rules,Map.of()));
    }
}

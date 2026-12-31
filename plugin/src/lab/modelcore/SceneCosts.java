package lab.modelcore;

import java.util.*;

/** Tick-owned finite sampling window. Rows are sums for activity, peaks for live gauges. */
final class SceneCosts {
    enum Metric { INSTANCES, OBSERVERS, ENTITIES, BONES, UPDATES, DIRTY, HITS, PACKETS, BYTES }
    record Key(String owner,String model,String backend,String target) {
        static final Key UNKNOWN=new Key("unknown","unknown","unknown","world");
        private static String safe(String s) {
            return s!=null && s.matches("[a-zA-Z0-9_.-]{1,96}") && !s.matches("(?i)[0-9a-f-]{32,36}")?s:"unknown";
        }
        Key { owner=safe(owner); model=safe(model); backend=safe(backend); target=safe(target); }
    }
    static final class Row {
        final long[] values=new long[Metric.values().length];
        long live,viewers,parts;
        long get(Metric m) { return values[m.ordinal()]; }
        void add(Metric m,long count) { values[m.ordinal()]+=count; }
        void snapshot() {
            values[0]=Math.max(values[0],live);
            values[1]=Math.max(values[1],viewers);
            values[2]=Math.max(values[2],parts);
            live=viewers=parts=0;
        }
    }
    private final Map<Key,Row> rows=new LinkedHashMap<>();
    private final Set<String> geometry=new HashSet<>();
    private int left,elapsed;
    private long[] runtime,allocated;
    private long startTime,startBytes;
    private com.sun.management.ThreadMXBean meter;
    private int samples;
    void beginTick() {
        if(!active()) return;
        startBytes=meter==null?-1:meter.getCurrentThreadAllocatedBytes();
        startTime=System.nanoTime();
    }
    void start(int ticks) {
        if(ticks<1 || ticks>1200) throw new IllegalArgumentException("1..1200 ticks");
        clear();
        left=ticks;
        runtime=new long[ticks];
        allocated=new long[ticks];
        if(java.lang.management.ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean m
            && m.isThreadAllocatedMemorySupported() && m.isThreadAllocatedMemoryEnabled()) meter=m;
    }
    void clear() {
        rows.clear(); geometry.clear(); left=elapsed=samples=0;
        runtime=allocated=null; meter=null; startTime=0;
    }
    boolean active() { return left>0; }
    Row row(Key k) {
        if(rows.size()>=1024 && !rows.containsKey(k)) k=Key.UNKNOWN;
        return rows.computeIfAbsent(k,ignored->new Row());
    }
    void sample(Key k,int observers,int parts) {
        Row r=row(k);
        r.live++;
        r.viewers+=observers;
        r.parts+=parts;
        if(!k.model.equals("unknown") && geometry.size()<4096) geometry.add(k.backend+"/"+k.model);
    }
    void submit(Key k,int deliveries,int messages,boolean spawn) {
        if(deliveries==0 || messages==0) return;
        var r=row(k);
        r.add(Metric.DIRTY,1);
        r.add(Metric.PACKETS,(long)deliveries*messages);
        // Nominal payload estimate for ranking. No NMS serialization or compression here.
        r.add(Metric.BYTES,(long)deliveries*messages*(spawn?64:32));
    }
    void finishTick() {
        if(left==0) return;
        elapsed++; left--;
        for(var r:rows.values()) r.snapshot();
        if(startTime!=0) {
            runtime[samples]=System.nanoTime()-startTime;
            allocated[samples++]=startBytes<0?-1:meter.getCurrentThreadAllocatedBytes()-startBytes;
            startTime=0;
        }
    }
    private String percentiles(long[] values) {
        long[] sorted=Arrays.copyOf(values,samples);
        Arrays.sort(sorted);
        return sorted[(samples-1)/2]+"/"+sorted[(95*samples-1)/100]+"/"+sorted[(99*samples-1)/100]+"/"+sorted[samples-1];
    }
    List<String> report(Metric order) {
        var out=new ArrayList<String>();
        out.add("ticks="+elapsed+" left="+left+" shared model keys="+geometry.size()+
            " | owner model backend target | peak instances/viewers/entities | sampled bones updates dirty hits packets estimated-B");
        if(samples>0) out.add("ModelCore ticker n="+samples+" p50/95/99/max ns="+percentiles(runtime)
            +" allocated-B="+(meter==null?"unknown":percentiles(allocated)));
        rows.entrySet().stream().sorted(Comparator.<Map.Entry<Key,Row>>comparingLong(e->e.getValue().get(order)).reversed())
            .limit(30).forEach(e->{
                var k=e.getKey();
                out.add(k.owner+" "+k.model+" "+k.backend+" "+k.target+" "+Arrays.toString(e.getValue().values));
            });
        return List.copyOf(out);
    }
}

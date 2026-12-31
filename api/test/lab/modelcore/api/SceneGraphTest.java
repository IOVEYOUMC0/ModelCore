package lab.modelcore.api;

import java.util.*;
import org.junit.jupiter.api.Test;
import static lab.modelcore.api.ModelScene.*;
import static org.junit.jupiter.api.Assertions.*;

class SceneGraphTest {
    static final Asset GEAR=new Asset("demo:gear","r1",Kind.MODEL,"gear");
    Node n(String id,String parent) { return new Node("test:"+id,parent.isEmpty()?parent:"test:"+parent,GEAR,Pose.at(1,0,0,0,1)); }

    @Test void cycleMissingParentAndConflictingRevisionsFail() {
        assertThrows(IllegalArgumentException.class,()->new ModelScene(List.of(n("a","b"),n("b","a"))));
        assertThrows(IllegalArgumentException.class,()->new ModelScene(List.of(n("a","b"))));
        assertThrows(IllegalArgumentException.class,()->new ModelScene(List.of(n("a",""),new Node("test:b","",
            new Asset("demo:gear","r2",Kind.MODEL,"gear"),Pose.ZERO))));
    }

    @Test void twoViewsUpdateOnlySubtreeAndCoalesceWrites() {
        var scene=new ModelScene(List.of(n("a",""),n("b","a"),n("c",""),n("d","b"))).instantiate();
        scene.move("test:a",Pose.at(2,0,0,90,2));
        assertEquals(0,scene.flush());
        var frames=new ArrayList<Frame>();
        var a=scene.observe((f,c)->frames.add(f));
        var b=scene.observe((f,c)->{});
        assertEquals(8,scene.flush());
        assertEquals(-4,frames.get(2).world().z(),1e-5);
        assertEquals(0,scene.flush());
        frames.clear();
        scene.visible("test:b",false);
        scene.material("test:b","yellow");
        scene.material("test:b","red");
        scene.move("test:b",Pose.ZERO);
        assertEquals(4,scene.flush());
        assertEquals("red",frames.getFirst().material());
        assertFalse(frames.get(1).visible());
        b.close(); b.close();
        frames.clear();
        a.camera(Camera.PRODUCT.orbit(90));
        assertEquals(4,scene.flush());
        assertEquals(Set.of(Change.VIEW),frames.getFirst().changes());
        scene.close();
        assertEquals(0,scene.observers());
        assertThrows(IllegalStateException.class,scene::flush);
    }

    @Test void eachViewStartsWithGeometryThenEmitsOnlyThe31NonemptyMutableFlagCombinations() {
        try(var scene=new ModelScene(List.of(n("a",""))).instantiate()) {
            var frames=new ArrayList<Frame>();
            var view=scene.observe((f,c)->frames.add(f));
            assertEquals(1,scene.flush());
            var expected=new ArrayList<Set<Change>>();
            expected.add(EnumSet.allOf(Change.class));
            boolean visible=true;
            for(int mask=1;mask<32;mask++) {
                var flags=EnumSet.noneOf(Change.class);
                if((mask&1)!=0) { scene.move("test:a",Pose.at(1+mask,0,0,0,1)); flags.add(Change.TRANSFORM); }
                if((mask&2)!=0) { scene.pose("test:a",new Sample(GEAR,"spin",mask/32.,Map.of())); flags.add(Change.POSE); }
                if((mask&4)!=0) { scene.material("test:a","skin"+mask); flags.add(Change.MATERIAL); }
                if((mask&8)!=0) { visible=!visible; scene.visible("test:a",visible); flags.add(Change.VISIBILITY); }
                if((mask&16)!=0) { view.camera(Camera.PRODUCT.orbit(mask)); flags.add(Change.VIEW); }
                assertEquals(1,scene.flush());
                assertEquals(0,scene.flush());
                expected.add(flags);
            }
            assertEquals(expected,frames.stream().map(Frame::changes).toList());
            // Geometry belongs to the immutable definition. Late subscribers get a
            // complete snapshot even when an existing observer only needs a delta.
            var late=new ArrayList<Frame>();
            scene.observe((f,c)->late.add(f));
            scene.material("test:a","late");
            assertEquals(2,scene.flush());
            assertEquals(Set.of(Change.MATERIAL),frames.getLast().changes());
            assertEquals(EnumSet.allOf(Change.class),late.getFirst().changes());
            assertEquals("late",late.getFirst().material());
            assertEquals(0,scene.flush());
            assertThrows(UnsupportedOperationException.class,()->late.getFirst().changes().clear());
            assertThrows(UnsupportedOperationException.class,()->frames.getLast().changes().clear());
            var mutable=EnumSet.of(Change.POSE);
            var external=new Frame(frames.getFirst().node(),Pose.ZERO,true,"",null,mutable);
            mutable.clear();
            assertEquals(Set.of(Change.POSE),external.changes());
        }
    }

    @Test void onlyPureSamplesSharedAndPerFrame() {
        var cache=new Samples<Object>();
        var key=new Sample(GEAR,"spin",.4,Map.of("blend",.25));
        var other=new Sample(GEAR,"spin",.4,Map.of("blend",.5));
        var value=cache.resolve(0,key,true,Object::new);
        assertSame(value,cache.resolve(0,key,true,Object::new));
        assertNotSame(value,cache.resolve(0,key,false,Object::new));
        assertNotSame(value,cache.resolve(0,other,true,Object::new));
        assertNotSame(value,cache.resolve(1,key,true,Object::new));
        assertEquals(1,cache.size());
    }

    private static long bytes() {
        var bean=java.lang.management.ManagementFactory.getThreadMXBean();
        return bean instanceof com.sun.management.ThreadMXBean b && b.isThreadAllocatedMemorySupported()
            ? b.getThreadAllocatedBytes(Thread.currentThread().threadId()):0;
    }
    @Test void sharingBenchmark() {
        for(int count:new int[]{1,100,1000}) {
            var nodes=new ArrayList<Node>();
            for(int i=0;i<count;i++) nodes.add(n("g"+i,i==0?"":"g0"));
            var def=new ModelScene(nodes);
            int[] loads={0};
            assertEquals(1,def.resolve(a->++loads[0]).size());
            assertEquals(1,loads[0]);
            for(int round=-1;round<3;round++) {
                long start=bytes();
                var scene=def.instantiate();
                int[] submissions={0};
                scene.observe((f,c)->submissions[0]++);
                long init=bytes()-start;
                assertEquals(count,scene.flush());
                for(int i=0;i<100;i++) assertEquals(0,scene.flush());
                long[] ns=new long[200];
                start=bytes();
                for(int i=0;i<ns.length;i++) {
                    long s=System.nanoTime();
                    scene.move("test:g0",Pose.at(i+2,0,0,i,1));
                    scene.flush();
                    ns[i]=System.nanoTime()-s;
                }
                long allocated=bytes()-start;
                Arrays.sort(ns);
                assertEquals(201*count,submissions[0]);
                if(round>=0) System.out.printf("scene n=%d round=%d initBytes=%d idleUpdates=0 measuredTicks=200 activeBytes/tick=%d p50/p95/p99/max(ns)=%d/%d/%d/%d%n",
                    count,round,init,allocated/200,ns[99],ns[189],ns[197],ns[199]);
                scene.close();
            }
        }
    }
}

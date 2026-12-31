package lab.modelcore.compiler;

import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BudgetTest {
    @Test void nestedPhaseCannotRenewTheConverterDeadline() {
        var root=new Budget(Duration.ofSeconds(10),64L<<20);
        try(var scope=root.enter()) {
            var remaining=root.remaining();
            var phase=new Budget(Duration.ofMinutes(10),64L<<20);
            assertTrue(phase.remaining()<=remaining);
        }
    }

    @Test void duplicateReadsOfDifferentContentCannotBeCached(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var budget=new Budget(Duration.ofSeconds(10),64L<<20);
        try(var in=new Inputs(root,budget)) {
            var file=in.root.resolve("skin.png");
            assertNull(in.bytes(file));
            assertNull(in.bytes(file));
            in.requireConsistent();
            in.bytes(java.nio.file.Files.writeString(file,"pixel"));
            assertThrows(IllegalArgumentException.class,in::requireConsistent);
        }
        assertEquals(0,budget.reserved());
    }

    @Test void reservesAcrossWorkersAndReleasesAnywhere() throws Exception {
        long mib=1L<<20;
        var root=new Budget(Duration.ofSeconds(20),64*mib);
        var one=root.worker(2);
        var two=root.worker(2);
        assertEquals(32*mib,one.bytes);
        var first=one.reserve(16*mib);
        var second=two.reserve(20*mib);
        assertEquals(36*mib,root.reserved());
        var third=one.tryReserve(16*mib);
        assertNotNull(third);
        assertNull(one.tryReserve(1));
        assertEquals(52*mib,root.reserved());
        var pool=Executors.newFixedThreadPool(2);
        try {
            var ready=new CountDownLatch(2);
            var done=new CountDownLatch(2);
            for(var reservation:java.util.List.of(first,third)) pool.submit(()->{
                ready.countDown();
                try { assertTrue(ready.await(5,TimeUnit.SECONDS)); }
                catch(InterruptedException error) { Thread.currentThread().interrupt(); return; }
                reservation.close();
                reservation.close();
                done.countDown();
            });
            assertTrue(done.await(5,TimeUnit.SECONDS));
            assertEquals(20*mib,root.reserved());
            assertEquals(20*mib,two.workerReserved());
            assertEquals(0,one.workerReserved());
        } finally {
            pool.shutdownNow();
            second.close();
        }
        assertEquals(0,root.reserved());
        assertEquals(0,one.reserved());
    }

    @Test void concurrentReservationsNeverExceedTheRootBudget() throws Exception {
        long mib=1L<<20;
        var root=new Budget(Duration.ofSeconds(20),64*mib);
        var workers=new Budget[8];
        for(int i=0;i<workers.length;i++) workers[i]=root.worker(8);
        var pool=Executors.newFixedThreadPool(8);
        var baseline=root.reserve(59*mib);
        try {
            var start=new CountDownLatch(1);
            var attempted=new CountDownLatch(workers.length);
            var futures=new java.util.ArrayList<java.util.concurrent.Future<Budget.Reservation>>();
            for(var worker:workers) futures.add(pool.submit(()->{
                try { start.await(); } catch(InterruptedException error) {
                    Thread.currentThread().interrupt(); return null;
                }
                var held=worker.tryReserve(mib);
                attempted.countDown();
                try { attempted.await(5,TimeUnit.SECONDS); }
                catch(InterruptedException error) { Thread.currentThread().interrupt(); }
                return held;
            }));
            start.countDown();
            var successful=new AtomicInteger();
            for(var future:futures) {
                Budget.Reservation held=null;
                try { held=(Budget.Reservation)future.get(10,TimeUnit.SECONDS); }
                catch(InterruptedException error) { Thread.currentThread().interrupt(); fail(error); }
                if(held!=null) { successful.incrementAndGet(); held.close(); }
            }
            assertEquals(5,successful.get());
        } finally { baseline.close(); pool.shutdownNow(); }
        assertEquals(0,root.reserved());
    }

    @Test void cancellationRejectsNewReservations() {
        var root=new Budget(Duration.ofSeconds(20),64L<<20);
        var held=root.reserve(8L<<20);
        root.cancel();
        assertThrows(CancellationException.class,()->root.reserve(1));
        held.close();
        assertEquals(0,root.reserved());
    }
}

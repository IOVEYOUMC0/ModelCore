package lab.modelcore.compiler;

import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Cooperative cancellation and admission control. One budget per build. */
public final class Budget {
    private final AtomicBoolean cancelled;
    private final AtomicLong global, local;
    private static final ThreadLocal<Budget> ACTIVE=new ThreadLocal<>();
    public final class Scope implements AutoCloseable {
        private final Budget previous=ACTIVE.get();
        private Scope() { ACTIVE.set(Budget.this); }
        @Override public void close() {
            if(previous==null) ACTIVE.remove(); else ACTIVE.set(previous);
        }
    }
    public Scope enter() { return new Scope(); }
    /** Discovery in an existing build must share that build's reservations and cancellation. */
    public static Budget discovery() {
        var active=ACTIVE.get();
        return active!=null?active:new Budget(Duration.ofSeconds(60),256L<<20);
    }
    public static void poll() {
        var b=ACTIVE.get();
        if(b!=null) b.check();
        else if(Thread.currentThread().isInterrupted()) throw new CancellationException("Interrupted");
    }
    /** A reservation is shared by the caller and may be released from any thread. */
    public final class Reservation implements AutoCloseable {
        private final AtomicBoolean released=new AtomicBoolean();
        private final long amount;
        private Reservation(long amount) { this.amount=amount; }
        public long bytes() { return amount; }
        @Override public void close() {
            if(released.compareAndSet(false,true)) release(Budget.this,amount);
        }
    }
    private Budget(Budget parent,long bytes) {
        this.cancelled=parent.cancelled; this.bytes=bytes;
        this.start=parent.start; this.timeout=parent.timeout;
        this.parent=parent;
        global=parent.global;
        local=new AtomicLong();
    }
    public Budget worker(int jobs) {
        Data.require(parent==null && jobs>0,"Invalid worker budget");
        return new Budget(this,bytes/jobs);
    }
    public long remaining() { check(); return Math.max(1,timeout-(System.nanoTime()-start)); }
    private final long start, timeout;
    public final long bytes;
    private static void release(Budget owner,long amount) {
        Data.require(owner.local.addAndGet(-amount)>=0,"Memory reservation underflow");
        if(owner.local!=owner.global)
            Data.require(owner.global.addAndGet(-amount)>=0,"Global memory reservation underflow");
    }
    private Reservation acquire(long estimate) {
        check();
        Data.require(estimate>=0,"Negative memory reservation");
        while(true) {
            check();
            long mine=local.get();
            if(estimate>bytes-mine) return null;
            long next=Math.addExact(mine,estimate);
            if(!local.compareAndSet(mine,next)) continue;
            if(local==global) return new Reservation(estimate);
            try {
                while(true) {
                    check();
                    long all=global.get();
                    if(estimate>parent.bytes-all) {
                        local.addAndGet(-estimate);
                        return null;
                    }
                    if(global.compareAndSet(all,Math.addExact(all,estimate))) return new Reservation(estimate);
                }
            } catch(RuntimeException | Error failure) {
                local.addAndGet(-estimate);
                throw failure;
            }
        }
    }
    private final Budget parent;
    /** Reserve estimated live bytes across all model workers. */
    public Reservation reserve(long estimate) {
        var result=acquire(estimate);
        Data.require(result!=null,"Estimated working set exceeds budget: "+estimate);
        return result;
    }
    /** Reserve for optional work. A null result leaves the budget unchanged. */
    public Reservation tryReserve(long estimate) { return acquire(estimate); }
    public long reserved() { return global.get(); }
    public long workerReserved() { return local.get(); }
    public Budget(Duration duration,long bytes) {
        start=System.nanoTime();
        cancelled=new AtomicBoolean();
        // Discovery, compilation and validation can be nested in one converter operation.
        // Starting another phase must not restart the enclosing deadline.
        var outer=ACTIVE.get();
        timeout=outer==null?duration.toNanos():Math.min(duration.toNanos(),outer.remaining());
        Data.require(timeout>0 && bytes>=16L<<20,"Invalid duration or memory budget");
        this.bytes=bytes;
        parent=null;
        global=new AtomicLong();
        local=global;
    }
    public void cancel() { cancelled.set(true); }
    public void check() {
        if(cancelled.get() || Thread.currentThread().isInterrupted()) throw new CancellationException("Build cancelled");
        if(System.nanoTime()-start>=timeout) throw new CancellationException("Build timed out");
    }
    public void check(long estimate) {
        check();
        Data.require(estimate>=0 && estimate<=bytes,"Estimated working set exceeds budget: "+estimate);
    }
}

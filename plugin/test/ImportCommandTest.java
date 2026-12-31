package lab.modelcore;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ImportCommandTest {
    @Test void dispatchAndCallbacksRunOutsideTheLeaseAndRejectLateCompletion(@TempDir Path data) throws Exception {
        var queue=new java.util.concurrent.LinkedBlockingQueue<Runnable>();
        var lease=new java.util.concurrent.atomic.AtomicReference<ConverterService>();
        var reject=new java.util.concurrent.atomic.AtomicBoolean(true);
        var converter=new ConverterService(data,commit->{
            assertFalse(Thread.holdsLock(lease.get()));
            queue.add(commit);
            if(reject.getAndSet(false)) throw new java.util.concurrent.RejectedExecutionException("closed");
        });
        lease.set(converter);
        try {
            var build=ArtifactStore.Build.local(Catalog.defaults());
            converter.submit(null,()->build,r->fail("rejected result"));
            var stale=queue.poll(5,java.util.concurrent.TimeUnit.SECONDS);
            assertNotNull(stale);
            converter.prepare(()->true).toCompletableFuture().get(5,java.util.concurrent.TimeUnit.SECONDS);
            var results=new ArrayList<ConverterService.Result>();
            converter.submit(null,()->build,results::add);
            var pending=queue.poll(5,java.util.concurrent.TimeUnit.SECONDS);
            assertNotNull(pending);
            stale.run();
            converter.submit(null,()->build,result->{
                assertFalse(Thread.holdsLock(converter));
                assertNotNull(result.error());
                results.add(result);
            });
            assertEquals(1,results.size());
            pending.run();
            pending.run();
            assertEquals(2,results.size());
            assertSame(build,results.getLast().build());
        } finally { converter.close(); }
    }

    @Test void cancellationWhileWaitingForMainThreadCanNeverInstall(@TempDir Path data) throws Exception {
        var queue=new java.util.concurrent.LinkedBlockingQueue<Runnable>();
        var converter=new ConverterService(data,queue::add);
        var budget=new lab.modelcore.compiler.Budget(java.time.Duration.ofSeconds(30),64L<<20);
        var stage=java.nio.file.Files.createDirectory(data.resolve(".converter-cancel"));
        var delivered=new java.util.concurrent.atomic.AtomicReference<ConverterService.Result>();
        try {
            converter.timed(stage,budget,()->new ConverterService.Result(stage,
                ArtifactStore.Build.local(Catalog.defaults()),null),delivered::set);
            var pending=queue.poll(10,java.util.concurrent.TimeUnit.SECONDS);
            assertNotNull(pending);
            budget.cancel();
            pending.run();
            assertNull(delivered.get().build());
            assertTrue(delivered.get().error().contains("cancelled"));
            for(int i=0;i<200 && java.nio.file.Files.exists(stage);i++) Thread.sleep(10);
            assertFalse(java.nio.file.Files.exists(stage));
        } finally { converter.close(); }
    }

    @Test void guardedRouterNeverUsesClientProvidedPathsOrDispatchesMisspelledCommands() {
        var lines=new ArrayList<String>();
        boolean[] allowed={false};
        var sender=PacketDisplaysTest.proxy(CommandSender.class,(proxy,m,args)->switch(m.getName()) {
            case "sendMessage" -> { lines.add(((TextComponent)args[0]).content()); yield null; }
            case "hasPermission" -> allowed[0] && ModelCorePermissions.RELOAD.equals(args[0]);
            default -> throw new AssertionError(m);
        });
        var router=new ModelCoreCommand(null,null,new AdminCommand(null,null,null),null);
        var admin=new String[]{"admin",""};
        assertTrue(router.complete(sender,admin).isEmpty());
        assertTrue(router.execute(sender,new String[]{"admin","import"}));
        assertEquals(1,lines.size());
        assertTrue(lines.getFirst().contains("权限"));
        lines.clear();
        assertTrue(router.execute(sender,new String[]{"admin","status"}));
        assertTrue(lines.getFirst().contains("权限"));
        allowed[0]=true;
        assertTrue(router.complete(sender,admin).containsAll(List.of("scan","clips","check","import","inspect","nodes","pose","status")));
        for(String bad:List.of("import ../../foo","import maid","pose maid walk 1","nodes","clips","convert force","reloadd")) {
            lines.clear();
            router.execute(sender,("admin "+bad).split(" "));
            assertTrue(lines.stream().anyMatch(s->s.contains("admin scan")));
        }
    }

    @Test void pageIsBoundedAndSourceNamesCannotInjectChatLines() {
        var entries=new ArrayList<>(java.util.Collections.nCopies(10,"a"));
        entries.add("b\nc"+"字".repeat(500));
        var first=AdminCommand.page("nodes",entries,new String[0],0);
        assertEquals(11,first.lines().count());
        var second=AdminCommand.page("nodes",entries,new String[]{"2"},0);
        assertTrue(second.contains("2/2\nb c"));
        assertEquals(320,second.lines().toList().getLast().length());
        for(var n:List.of("0","-1","3","4294967296"))
            assertThrows(IllegalArgumentException.class,()->AdminCommand.page("nodes",entries,new String[]{n},0));
    }

    @Test void outputAndCacheCannotContainSources(@TempDir Path data) {
        Path output=data.resolve("generated"),cache=data.resolve(".model-cache");
        assertTrue(ModelCoreStorage.separate(data,data,output,cache));
        for(var folder:List.of("blueprints","models","pack","fashion","templates")) {
            assertFalse(ModelCoreStorage.separate(data,data,data.resolve(folder),cache));
            assertFalse(ModelCoreStorage.separate(data,data,output,data.resolve(folder+"/cache")));
        }
        Path project=data.resolve("project");
        assertTrue(ModelCoreStorage.separate(data,project,output,project.resolve(".model-cache")));
        assertFalse(ModelCoreStorage.separate(data,project,output,project.resolve("templates/images/cache")));
        assertFalse(ModelCoreStorage.separate(data,project,output,project.resolve("templates.yml")));
        assertFalse(ModelCoreStorage.separate(data,data,cache,cache));
        assertFalse(ModelCoreStorage.separate(data,cache.resolve("sources"),output,cache));
        assertFalse(ModelCoreStorage.separate(data,output.resolve("local"),output,cache));
        assertFalse(ModelCoreStorage.separate(data,data,output.resolve("deploy"),cache));
    }
}

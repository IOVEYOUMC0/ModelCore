package lab.modelcore.pack;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.zip.*;
import javax.imageio.ImageIO;
import lab.modelcore.pack.ResourceProject.Input;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ResourceProjectTest {
    @TempDir Path root;
    private static final Path EXAMPLE=Path.of("examples/machine-plugin/src/main/resources/modelcore");

    private Path jar(String... extra) throws IOException {
        var jar=Files.createTempFile(root,"plugin",".jar");
        try(var out=new ZipOutputStream(Files.newOutputStream(jar)); var files=Files.walk(EXAMPLE)) {
            for(var path:files.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new ZipEntry("modelcore/"+EXAMPLE.relativize(path).toString().replace('\\','/')));
                Files.copy(path,out);
                out.closeEntry();
            }
            for(String name:extra) {
                out.putNextEntry(new ZipEntry(name));
                out.write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return jar;
    }

    private Input directory(String name,String... deps) throws IOException {
        var dest=Files.createDirectories(root.resolve(name+"/modelcore/models"));
        try(var files=Files.list(EXAMPLE.resolve("models"))) {
            for(var file:files.toList()) Files.copy(file,dest.resolve(file.getFileName()));
        }
        return new Input(name,root.resolve(name),false,"modelcore",Set.of(deps));
    }

    @Test void sameNameIndependentJarDirectoryAndContentCache() throws Exception {
        var plugin=jar("modelcore/scenes/machine.json","ignored/not-a-model");
        var sources=List.of(new Input("workshop",plugin,true,"modelcore",Set.of()),directory("local"));
        var base=Files.createDirectory(root.resolve("project"));
        var work=root.resolve("stage");
        var entries=ResourceProject.assemble(base,work,sources);
        assertEquals(Set.of("workshop:crusher"),entries.get("workshop").keys());
        assertEquals(Set.of("local:crusher"),entries.get("local").keys());
        assertEquals("{}",entries.get("workshop").documents().get("scenes/machine.json"));
        assertFalse(Files.exists(work.resolve("contributions/workshop/ignored")));
        assertEquals(Set.of("local__crusher","workshop__crusher","local__crusher.native","workshop__crusher.native"),
            new HashSet<>(PackBuilder.catalog(work).stream().map(PackBuilder.Model::tag).toList()));
        var options=new PackBuilder.Options(1,900,Duration.ofMinutes(1),256L<<20,root.resolve("cache"));
        var original=root.resolve("initial");
        PackBuilder.build(work,original,options,null);
        var file=root.resolve("local/modelcore/models/crusher.png");
        var img=ImageIO.read(file.toFile());
        for(int i=0;i<8;i++) for(int j=0;j<8;j++) img.setRGB(i,j,0xffa95612);
        assertTrue(ImageIO.write(img,"png",file.toFile()));
        var changed=root.resolve("changed");
        ResourceProject.assemble(base,changed,sources);
        var after=root.resolve("after");
        assertEquals(2,PackBuilder.build(changed,after,options,null).cacheHits());
        assertNotEquals(-1,Files.mismatch(original.resolve(PackBuilder.PACK),after.resolve(PackBuilder.PACK)));
        Files.delete(root.resolve("local/modelcore/models/crusher.animation.json"));
        var third=root.resolve("removed");
        ResourceProject.assemble(base,third,sources);
        assertFalse(Files.exists(third.resolve("contributions/local/models/crusher.animation.json")));
        assertTrue(Files.exists(file));
        assertTrue(Files.isRegularFile(plugin));
    }

    @Test void dependencyCycleMissingParentAndConflicts() throws Exception {
        var a=directory("a","b");
        var b=directory("b","a");
        var base=Files.createDirectory(root.resolve("project"));
        var work=root.resolve("combined");
        for(var list:List.of(List.of(a,b),List.of(a),List.of(b,b)))
            assertThrows(IllegalArgumentException.class,()->ResourceProject.assemble(base,work,list));
        var source=directory("child");
        var file=root.resolve("child/modelcore/model-resources.json");
        Files.writeString(file,"""
            {"models":{"child:crusher":{"extends":"other:base"}}}
            """);
        var problem=assertThrows(IOException.class,()->ResourceProject.assemble(base,work,List.of(source)));
        assertTrue(problem.getMessage().contains("Undeclared dependency"));
        Files.writeString(file,"""
            {"models":{"child:crusher":{"file":"models/../outside.geo.json"}}}
            """);
        assertThrows(IOException.class,()->ResourceProject.assemble(base,root.resolve("other"),List.of(source)));
    }

    @Test void rejectArchiveAliasesTraversalAndLinks() throws Exception {
        int i=0;
        for(String malformed:List.of("models/../escape","models/CRUSHER.png","models//escape","models/file:stream","models/CON.txt")) {
            var src=new Input("a",jar("modelcore/"+malformed),true,"modelcore",Set.of());
            var dest=root.resolve("work"+i++);
            assertThrows(IOException.class,()->ResourceProject.assemble(root,dest,List.of(src)));
        }
        assertFalse(Files.exists(root.resolve("escape")));
        assertThrows(IllegalArgumentException.class,()->new Input("a",root,false,"../other",Set.of()));
        var link=directory("linked");
        var path=link.container().resolve("modelcore/models/link");
        try { Files.createSymbolicLink(path,root); }
        catch(FileSystemException | UnsupportedOperationException denied) { return; } // Windows without symlink rights
        assertThrows(IOException.class,()->ResourceProject.assemble(root,root.resolve("linkedWork"),List.of(link)));
    }
}

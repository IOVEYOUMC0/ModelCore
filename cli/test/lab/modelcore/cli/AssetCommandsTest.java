package lab.modelcore.cli;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import lab.modelcore.composer.Json;
import lab.modelcore.pack.PackBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.checks.TestWorkspace.V3;
import static org.junit.jupiter.api.Assertions.*;

class AssetCommandsTest {
    @TempDir Path root;
    private String jar(boolean expected,String...args) throws Exception {
        var exe=System.getProperty("os.name").startsWith("Windows")?"java.exe":"java";
        var cmd=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin",exe).toString(),
            "-jar",Path.of(System.getProperty("modelcore.jar")).toAbsolutePath().toString()));
        cmd.addAll(List.of(args));
        var output=Files.createTempFile(root,"output-",".txt");
        var child=new ProcessBuilder(cmd).directory(root.toFile()).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(child.waitFor(45,TimeUnit.SECONDS));
            var result=Files.readString(output).strip();
            assertEquals(expected,child.exitValue()==0,result);
            return result;
        } finally { child.destroyForcibly(); }
    }
    private void lantern() throws Exception {
        var dir=Files.createDirectories(root.resolve("blueprints"));
        Files.copy(V3.resolve("examples/lantern.bbmodel"),dir.resolve("lamp.bbmodel"));
        Files.writeString(dir.resolve("lamp.ui.json"),"""
            {"backend":"native","animation":"static"}
            """);
    }
    @Test void independentProcessesReadAndRejectProductsWithoutSources() throws Exception {
        lantern();
        var inspected=obj(Json.parse(jar(true,"inspect","--json","--model","lamp")));
        var row=obj(rows(inspected,"models").getFirst());
        var key=str(obj(rows(row,"products").getFirst()),"cacheKey","");
        assertEquals(64,key.length());
        var cold=obj(Json.parse(jar(true,"compile","--model","lamp","--output","first","--cache","cache")));
        var warm=obj(Json.parse(jar(true,"build-pack","--output","second","--cache","cache")));
        assertEquals(0,cold.get("cacheHits"));
        assertEquals(1,warm.get("cacheHits"));
        for(String artifact:PackBuilder.ARTIFACTS)
            assertEquals(-1,Files.mismatch(root.resolve("first/"+artifact),root.resolve("second/"+artifact)));
        Files.move(root.resolve("blueprints"),root.resolve("offline"));
        var read=obj(Json.parse(jar(true,"cache-inspect","--cache","cache","--key",key)));
        assertEquals("lamp",read.get("id"));
        assertEquals("native",read.get("backend"));
        assertEquals(1,sub(read,"versions").get("curves"));
        assertTrue(jar(false,"cache-inspect","--cache","cache","--key",key,"--target","1.21.11").contains("incompatible"));
        Path entry=root.resolve("cache/modelcore-v5/"+key+".zip");
        Files.writeString(entry,"truncated");
        assertTrue(jar(false,"cache-inspect","--cache","cache","--key",key).contains("corrupt"));
        assertEquals("truncated",Files.readString(entry));
        Files.move(root.resolve("offline"),root.resolve("blueprints"));
        assertEquals(0,obj(Json.parse(jar(true,"build-pack","--output","restored","--cache","cache"))).get("cacheHits"));
        assertEquals(-1,Files.mismatch(root.resolve("first/ModelCore.zip"),root.resolve("restored/ModelCore.zip")));
    }
    @Test void previewAndValidationLeaveSourcesIntactAndExplainErrors() throws Exception {
        lantern();
        assertTrue(jar(true,"validate","--human").contains("model:lamp [blueprints/lamp.bbmodel]"));
        var preview=obj(Json.parse(jar(true,"optimize","--output","suggestions")));
        assertTrue(Files.isRegularFile(root.resolve("suggestions/optimization.json")));
        assertEquals(true,sub(obj(rows(preview,"models").getFirst()),"cull").get("enabled"));
        assertEquals(-1,Files.mismatch(root.resolve("blueprints/lamp.bbmodel"),V3.resolve("examples/lantern.bbmodel")));
        Files.writeString(root.resolve("model-resources.json"),"""
              {"models":{"demo:lamp":{"extends":"demo:missing"}}}
              """);
        var failure=obj(Json.parse(jar(false,"validate")));
        var why=obj(rows(failure,"diagnostics").getFirst());
        assertEquals("model-resources.json",why.get("file"));
        assertTrue(why.get("reason").toString().contains("demo:lamp -> demo:missing"));
        assertFalse(why.get("suggestion").toString().isBlank());
        assertFalse(Files.exists(root.resolve("dist")));
    }
}

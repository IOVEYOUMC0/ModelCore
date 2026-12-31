package lab.modelcore.pack;

import java.awt.image.BufferedImage;
import java.nio.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import lab.modelcore.compiler.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class CachedProductTest {
    @TempDir Path root;
    @Test void staleProductAndOversizeLengthNeverReachDecoder() throws Exception {
        var budget=new Budget(Duration.ofSeconds(15),64L<<20);
        var cache=new ModelCache(root,budget);
        var key="f".repeat(64);
        var item=new Product(null,map(),map(),map("size",List.of(16,16),"backend","native"));
        byte[] png=PackBuilder.png(new BufferedImage(16,16,BufferedImage.TYPE_INT_ARGB));
        cache.write(key,item,png);
        var good=cache.readFiles(key);
        assertNotNull(cache.read(key));
        var versions=ModelCache.versions(PackTarget.MC_26_3,item.report());
        for(String changed:List.of("compiler","skeleton","curves","materials","product","backend","target")) {
            var fields=new LinkedHashMap<>(versions);
            fields.put(changed,"obsolete");
            good.put("versions.json",json(fields).getBytes(UTF_8));
            cache.writeFiles(key,good);
            assertNull(cache.read(key),changed);
        }
        cache.write(key,item,png);
        var path=root.resolve("modelcore-v5/"+key+".zip");
        byte[] zip=Files.readAllBytes(path);
        var central=ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN);
        int offset=0;
        while(central.getInt(offset)!=0x02014b50) offset++;
        central.putInt(offset+24,25<<20);
        Files.write(path,zip);
        assertNull(cache.readFiles(key));
        Files.write(path,Arrays.copyOf(zip,zip.length/2));
        assertNull(cache.readFiles(key));
        assertEquals(0,budget.reserved());
    }
    @Test void invalidGeometrySectionsFallBackWithoutPublishingPartialState() throws Exception {
        var project=Path.of("examples/roles").toRealPath();
        var opt=PackBuilder.Options.defaults();
        var model=PackBuilder.scan(project,opt).stream().filter(m->m.tag().equals("maid_a")).findFirst().orElseThrow();
        class Buffer implements ModelReader.GeometryCache {
            byte[] raw;
            @Override public byte[] geometry(String key) { return raw; }
            @Override public void saveGeometry(String key,byte[] data) { raw=data; }
            Scene read(boolean hit) throws Exception {
                var budget=new Budget(Duration.ofSeconds(15),64L<<20);
                try(var inputs=new Inputs(project,budget)) {
                    var reader=new ModelReader(inputs,inputs.local(project,model.file()),model.options());
                    var scene=reader.load(this);
                    assertEquals(hit,reader.geometryHit());
                    return scene;
                }
            }
        }
        var buffer=new Buffer();
        var reference=buffer.read(false);
        var good=buffer.raw;
        assertEquals(reference.bones.size(),buffer.read(true).bones.size());
        for(var data:List.of(Arrays.copyOf(good,good.length-2),new byte[0],
              ByteBuffer.allocate(8).putInt(1).putInt(Integer.MAX_VALUE).array(),
              ByteBuffer.allocate(8).putInt(255).putInt(2).array())) {
            buffer.raw=data;
            var recovered=buffer.read(false);
            assertEquals(reference.boxes.size(),recovered.boxes.size());
            assertEquals(reference.importReport(),recovered.importReport());
            assertArrayEquals(good,buffer.raw);
        }
    }
}

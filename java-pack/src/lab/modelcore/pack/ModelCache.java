package lab.modelcore.pack;

import lab.modelcore.compiler.*;
import lab.modelcore.composer.Json;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.zip.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;

/** The cache is optional. Keep only complete, digest-checked entries under our own namespace. */
final class ModelCache implements ModelReader.GeometryCache {
    private static String geometryKey(String id) {
        return Inputs.hash(("geometry/"+PackBuilder.VERSION+"/"+id).getBytes(UTF_8));
    }
    @Override public byte[] geometry(String id) {
        var files=readFiles(geometryKey(id));
        return files==null?null:files.get("geometry.dat");
    }
    @Override public void saveGeometry(String id,byte[] data) throws IOException {
        writeFiles(geometryKey(id),Map.of("geometry.dat",data));
    }
    static final long CAPACITY=256L<<20, MAX_ENTRY=24L<<20, AGE=30L*86400000;
    private final Path directory;
    private final Budget budget;
    ModelCache(Path cache,Budget budget) throws IOException {
        this.budget=budget;
        directory=cache==null?null:cache.resolve("modelcore-v5");
        if(directory!=null) {
            Files.createDirectories(directory);
            require(!Files.isSymbolicLink(directory),"Unsafe cache directory");
        }
    }
    static String key(Inputs in,Map<String,Object> options,int steps) {
        return key(in,options,steps,PackTarget.MC_26_3);
    }
    static String key(Inputs in,Map<String,Object> options,int steps,PackTarget target) {
        return Inputs.hash(json(map("compiler",PackBuilder.VERSION,"tile",5,"protocol","1.0",
            "client",target.client(),"pack",target.format(),"backend",str(options,"backend","ray"),
            "nativeReport","native".equals(options.get("backend"))?List.of(NativeRig.VERSION,NativeRig.SCALED_VERSION):0,
            "options",options,"raySteps",steps,"dependencies",in.dependencies)).getBytes(UTF_8));
    }
    // Face diagnostics now identify the affected directions. Version the report
    // independently of bone_source and of the content-addressed pack archives.
    static String reportKey(String source) {
        return Inputs.hash(("report-v5/"+source).getBytes(UTF_8));
    }
    record Entry(Product product,Map<String,PackBuilder.Sprite> sprites,Map<String,byte[]> frames) {
        byte[] png() { return sprites.get("d").png(); }
    }
    static Map<String,Object> versions(PackTarget target,Map<String,Object> report) {
        return map("compiler",PackBuilder.VERSION,"target",target.client(),"backend",str(report,"backend","unknown"),
            "skeleton",1,"curves",1,"materials",1,"product",1);
    }
    private static String checksum(String key,Map<String,byte[]> files) {
        StringBuilder s=new StringBuilder(key);
        files.forEach((name,data)->s.append(name.length()).append(':').append(name).append(Inputs.hash(data)));
        return Inputs.hash(s.toString().getBytes(UTF_8));
    }
    static String contentKey(String kind,Map<String,byte[]> files) {
        // Archive bytes are part of the cache contract. Bump only this namespace when
        // archive metadata changes so old model compilation entries remain reusable.
        return checksum("archive-v2/"+PackBuilder.VERSION+"/"+kind,new TreeMap<>(files));
    }
    private Map<String,Object> object(byte[] bytes) {
        return obj(Json.parse(new String(bytes,UTF_8),budget::check,500000));
    }
    Entry read(String key) {
        return read(key,PackTarget.MC_26_3);
    }
    Entry read(String key,PackTarget target) {
        return readFiles(key,data->{
            var report=object(data.get("report.json"));
            require(versions(target,report).equals(object(data.get("versions.json"))),"Stale cache product");
            var size=rows(report,"size");
            var sprites=new TreeMap<String,PackBuilder.Sprite>();
            var animated=rows(report,"animated_textures");
            var slots=new LinkedHashSet<>(animated);
            if(report.containsKey("native_block_textures")) {
                require("native".equals(report.get("backend")) && slots.isEmpty()
                    && flag(sub(report,"capabilities"),"client_block_textures",false),
                    "Invalid cached client block textures");
            } else slots.add("d");
            for(var raw:slots) {
                String slot=(String)raw;
                require(slot.matches("d|a[0-9]{1,2}"),"Cached texture slot");
                String name=slot.equals("d")?"image.png":slot+".png";
                byte[] pixels=data.get(name),meta=data.get(name+".mcmeta");
                require((meta!=null)==animated.contains(slot),"Cached animation metadata");
                var reader=ImageIO.getImageReadersByFormatName("png").next();
                try(var stream=new MemoryCacheImageInputStream(new ByteArrayInputStream(pixels))) {
                    reader.setInput(stream,true,true);
                    int w=reader.getWidth(0),h=reader.getHeight(0);
                    require(w>0 && h>0 && w<=4096 && h<=(meta==null?4096:16384),"Cached image dimensions");
                    if(slot.equals("d")) require(w==integer(size.get(0)) && h==integer(size.get(1)),"Cached sprite size");
                    if(meta!=null) NativeModel.validateAnimation(object(meta),w,h,target.sharedAtlas());
                    else if(target.sharedAtlas()) require(w%16==0 && h%16==0,"Cached shared atlas dimensions");
                    sprites.put(slot,new PackBuilder.Sprite(pixels,meta));
                } finally { reader.dispose(); }
            }
            var frames=new TreeMap<String,byte[]>();
            if(report.containsKey("native_frames")) {
                var plan=NativeFrames.read(report,NativeRig.read(report));
                var hashes=rows(sub(report,"native_frames"),"sha256");
                long total=0;
                for(int i=0;i<plan.clips();i++) if(plan.frameCount(i)>0) {
                    String name=NativeFrames.asset(str(report,"id",""),i);
                    byte[] bytes=data.get(name);
                    require(bytes!=null && (total+=bytes.length)<=NativeFrames.MAX_BYTES &&
                        Inputs.hash(bytes).equals(hashes.get(i)),"Invalid cached Native frames");
                    frames.put(name,bytes);
                }
            }
            return new Entry(new Product(null,object(data.get("item.json")),object(data.get("model.json")),report),sprites,frames);
        });
    }
    private interface Decoder<T> { T decode(Map<String,byte[]> files) throws IOException; }
    Map<String,byte[]> readFiles(String key) {
        return readFiles(key,files->files);
    }
    private <T> T readFiles(String key,Decoder<T> decoder) {
        if(directory==null) return null;
        try { return withLock(()->readLocked(key,decoder)); }
        catch(IOException error) { budget.check(); return null; }
    }
    private <T> T readLocked(String key,Decoder<T> decoder) {
        Path file=directory.resolve(key+".zip");
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) return null;
        var held=new ArrayList<Budget.Reservation>();
        try {
            require(Files.size(file)<=MAX_ENTRY,"Oversized cache file");
            var data=new TreeMap<String,byte[]>();
            long total=0;
            try(ZipFile zip=new ZipFile(file.toFile())) {
                require(zip.size()>=2 && zip.size()<=256,"Cache entry count");
                for(var entries=zip.entries();entries.hasMoreElements();) {
                    var entry=entries.nextElement();
                    var name=entry.getName();
                    require(!data.containsKey(name) && !name.contains("..") && !name.startsWith("/") &&
                            !name.contains("\\"),"Invalid cache path");
                    require(entry!=null && entry.getSize()>0 && entry.getSize()<=MAX_ENTRY,"Invalid cache entry");
                    total+=entry.getSize();
                    require(total<=MAX_ENTRY,"Expanded cache limit");
                    budget.check(total*6);
                    var reservation=budget.tryReserve(entry.getSize()*(name.endsWith(".json")?10:1));
                    if(reservation==null) return null;
                    held.add(reservation);
                    try(var stream=zip.getInputStream(entry)) {
                        byte[] raw=new byte[(int)entry.getSize()];
                        for(int at=0;at<raw.length;) {
                            budget.check();
                            int n=stream.read(raw,at,Math.min(65536,raw.length-at));
                            require(n>0,"Truncated cache");
                            at+=n;
                        }
                        require(stream.read()==-1,"Cache size mismatch");
                        data.put(name,raw);
                    }
                }
            }
            var expected=data.remove("checksum");
            require(expected!=null && checksum(key,data).equals(new String(expected,UTF_8)),"Bad cache checksum");
            T result=decoder.decode(data);
            Files.setLastModifiedTime(file,FileTime.fromMillis(System.currentTimeMillis()));
            return result;
        } catch(CancellationException error) { throw error; }
        catch(IOException | RuntimeException invalid) {
            budget.check();
            return null; // replaced atomically after successful recompilation
        } finally {
            for(int i=held.size();i-->0;) held.get(i).close();
        }
    }
    void write(String key,Product product,byte[] pixels) throws IOException {
        write(key,product,Map.of("d",new PackBuilder.Sprite(pixels,null)));
    }
    void write(String key,Product product,Map<String,PackBuilder.Sprite> sprites) throws IOException {
        write(key,product,sprites,Map.of());
    }
    void write(String key,Product product,Map<String,PackBuilder.Sprite> sprites,Map<String,byte[]> frames) throws IOException {
        if(directory==null) return;
        write(key,product,sprites,frames,PackTarget.MC_26_3);
    }
    void write(String key,Product product,Map<String,PackBuilder.Sprite> sprites,Map<String,byte[]> frames,
               PackTarget target) throws IOException {
        if(directory==null) return;
        var files=new TreeMap<>(frames);
        files.put("versions.json",Json.compact(versions(target,product.report())).getBytes(UTF_8));
        sprites.forEach((slot,sprite)->{
            String name=slot.equals("d")?"image.png":slot+".png";
            files.put(name,sprite.png());
            if(sprite.meta()!=null) files.put(name+".mcmeta",sprite.meta());
        });
        files.put("item.json",Json.write(product.item()).getBytes(UTF_8));
        files.put("model.json",Json.write(product.model()).getBytes(UTF_8));
        files.put("report.json",Json.write(product.report()).getBytes(UTF_8));
        writeFiles(key,files);
    }
    void writeFiles(String key,Map<String,byte[]> entries) throws IOException {
        if(directory==null) return;
        var files=new TreeMap<>(entries);
        long size=files.values().stream().mapToLong(a->a.length).sum();
        if(size+1024>MAX_ENTRY || size*6>budget.bytes) return;
        files.put("checksum",checksum(key,files).getBytes(UTF_8));
        try(var reserved=budget.tryReserve(256L<<10)) {
            if(reserved==null) return;
            Path temp=Files.createTempFile(directory,key+".",".tmp");
            try {
                try(var out=new BufferedOutputStream(Files.newOutputStream(temp))) {
                    PackBuilder.writeZip(out,files);
                }
                publish(temp,directory.resolve(key+".zip"));
            } finally { Files.deleteIfExists(temp); }
        }
    }
    private void publish(Path temp,Path target) throws IOException {
        withLock(()->{
            budget.check();
            try { Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch(AtomicMoveNotSupportedException e) { Files.move(temp,target,StandardCopyOption.REPLACE_EXISTING); }
            prune(CAPACITY,512);
            return null;
        });
    }
    // Store compressed archives verbatim, with a trailing digest bound to the input key.
    // A hit copies into private staging before publishing, never hard-links mutable output.
    private String transfer(String key,InputStream in,OutputStream out,long length) throws IOException {
        try {
            var digest=java.security.MessageDigest.getInstance("SHA-256");
            digest.update(key.getBytes(UTF_8));
            var block=new byte[65536];
            while(length>0) {
                budget.check();
                int n=in.read(block,0,(int)Math.min(length,block.length));
                if(n<=0) throw new EOFException();
                out.write(block,0,n);
                digest.update(block,0,n);
                length-=n;
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch(java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    boolean restore(String key,Path output) throws IOException {
        if(directory==null) return false;
        return withLock(()->restoreLocked(key,output));
    }
    private boolean restoreLocked(String key,Path output) throws IOException {
        Path file=directory.resolve(key+".bin");
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) return false;
        var temp=Files.createTempFile(output.getParent(),".restore-",".tmp");
        try {
            try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS);
                var out=Files.newOutputStream(temp)) {
                long size=Files.size(file);
                if(size<=64 || size>MAX_ENTRY) return false;
                var digest=transfer(key,in,out,size-64);
                if(!digest.equals(new String(in.readNBytes(64),UTF_8)) || in.read()!=-1) return false;
                Files.setLastModifiedTime(file,FileTime.fromMillis(System.currentTimeMillis()));
            } catch(IOException invalid) { budget.check(); return false; }
            budget.check();
            Files.move(temp,output);
            return true;
        } finally { Files.deleteIfExists(temp); }
    }
    void store(String key,Path output) throws IOException {
        if(directory==null || Files.size(output)>MAX_ENTRY-64) return;
        var temp=Files.createTempFile(directory,key+".",".tmp");
        try {
            try(var in=Files.newInputStream(output); var out=Files.newOutputStream(temp)) {
                out.write(transfer(key,in,out,Files.size(output)).getBytes(UTF_8));
            }
            publish(temp,directory.resolve(key+".bin"));
        } finally { Files.deleteIfExists(temp); }
    }
    void clean() throws IOException {
        if(directory!=null) withLock(()->{ prune(CAPACITY,512); return null; });
    }
    private interface Operation<T> { T run() throws IOException; }
    // Windows forbids replacing/deleting a ZIP while another build has it open.
    private <T> T withLock(Operation<T> op) throws IOException {
        try(var channel=FileChannel.open(directory.resolve(".lock"),StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
            while(true) {
                budget.check();
                try(var lock=channel.tryLock()) {
                    if(lock!=null) return op.run();
                } catch(OverlappingFileLockException busy) { /* another build in the same JVM */ }
                java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            }
        }
    }
    void prune(long capacity,int maxEntries) throws IOException {
        record File(Path path,long time,long bytes) {}
        long now=System.currentTimeMillis();
        var files=new PriorityQueue<File>(Comparator.comparingLong(File::time));
        long total=0;
        try(var paths=Files.newDirectoryStream(directory)) {
            for(Path p:paths) {
                budget.check();
                String name=p.getFileName().toString();
                if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)) continue;
                long stamp=Files.getLastModifiedTime(p).toMillis();
                if(name.matches("[a-f0-9]{64}[.][0-9]+[.]tmp") && now-stamp>86400000) {
                    Files.deleteIfExists(p);
                    continue;
                }
                if(!name.matches("[a-f0-9]{64}[.](zip|bin)")) continue;
                long bytes=Files.size(p);
                if(now-stamp>AGE || bytes>MAX_ENTRY) { Files.deleteIfExists(p); continue; }
                files.add(new File(p,stamp,bytes));
                total+=bytes;
                while(total>capacity || files.size()>maxEntries) {
                    var old=files.remove();
                    total-=old.bytes();
                    Files.deleteIfExists(old.path());
                }
            }
        }
    }
}

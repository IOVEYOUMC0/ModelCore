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
final class ModelCache {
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
        return Inputs.hash(json(map("compiler",PackBuilder.VERSION,"tile",5,"protocol","1.0",
            "client","26.3","pack",List.of(97,1),"backend",str(options,"backend","ray"),
            "nativeReport","native".equals(options.get("backend"))?List.of(NativeRig.VERSION,NativeRig.SCALED_VERSION):0,
            "options",options,"raySteps",steps,"dependencies",in.dependencies)).getBytes(UTF_8));
    }
    record Entry(Product product,byte[] png) {}
    private static String checksum(String key,Map<String,byte[]> files) {
        StringBuilder s=new StringBuilder(key);
        files.forEach((name,data)->s.append(name.length()).append(':').append(name).append(Inputs.hash(data)));
        return Inputs.hash(s.toString().getBytes(UTF_8));
    }
    static String contentKey(String kind,Map<String,byte[]> files) {
        return checksum(PackBuilder.VERSION+"/"+kind,new TreeMap<>(files));
    }
    private Map<String,Object> object(byte[] bytes) {
        return obj(Json.parse(new String(bytes,UTF_8),budget::check,500000));
    }
    Entry read(String key) {
        return readFiles(key,data->{
            var report=object(data.get("report.json"));
            var size=rows(report,"size");
            byte[] pixels=data.get("image.png");
            var reader=ImageIO.getImageReadersByFormatName("png").next();
            try(var stream=new MemoryCacheImageInputStream(new ByteArrayInputStream(pixels))) {
                reader.setInput(stream,true,true);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                require(w>0 && h>0 && w<=4096 && h<=4096 && w==integer(size.get(0)) &&
                    h==integer(size.get(1)),"Cached image dimensions");
                return new Entry(new Product(null,object(data.get("item.json")),object(data.get("model.json")),report),pixels);
            } finally { reader.dispose(); }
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
        if(directory==null) return;
        var files=new TreeMap<String,byte[]>();
        files.put("image.png",pixels);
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

package lab.modelcore.pack;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import lab.modelcore.compiler.Budget;
import lab.modelcore.composer.Json;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static lab.modelcore.compiler.Data.*;

/** Generic JSON list of model descriptors, with assets rooted under the supplied source directory. */
public record ManifestImporter(Path root,String manifest) implements ModelImporter {
    @Override public void read(Sink sink) throws IOException {
        var source=new Source(root);
        for(Object raw:source.rows(manifest)) {
            Budget.poll();
            var row=obj(raw);
            require(Set.of("model_id","key","display_name","kind","enabled","authorized","file","assets","options")
                .containsAll(row.keySet()),"Unknown manifest field in "+row.get("model_id"));
            String id=field(row,"model_id","");
            String file=field(row,"file","");
            require(file.endsWith(".bbmodel") || file.endsWith(".geo.json"),"Unsupported model "+file);
            var files=new LinkedHashMap<String,Asset>();
            files.put(file.endsWith(".bbmodel")?"model.bbmodel":"model.geo.json",source.asset(file));
            sub(row,"assets").forEach((name,path)->{
                require(path instanceof String && files.putIfAbsent(name,source.asset(path.toString()))==null,
                    "Invalid or duplicate asset "+name);
            });
            sink.accept(new Entry(id,field(row,"key",id),field(row,"display_name",id),field(row,"kind","model"),
                flag(row,"enabled",true),flag(row,"authorized",true),files,sub(row,"options"),List.of()));
        }
    }

    static String field(Map<String,Object> row,String key,String fallback) {
        Object value=row.getOrDefault(key,fallback);
        require(value instanceof String && !value.toString().isBlank(),"Missing "+key);
        return value.toString();
    }

    static final class Source {
        private final Path base;
        Source(Path root) throws IOException { base=root.toRealPath(); }
        private Path local(String name) throws IOException {
            require(!name.isBlank() && !name.contains(":") && !name.startsWith("\\")
                    && !Path.of(name).isAbsolute(),"Invalid source path "+name);
            Path file=base.resolve(name.replace('\\','/')).normalize();
            require(file.startsWith(base) && !file.equals(base),"Path escapes import directory "+name);
            for(Path p=file;!p.equals(base);p=p.getParent())
                require(!Files.isSymbolicLink(p),"Symbolic link in import "+name);
            return file;
        }
        private Path checked(String name) throws IOException {
            Path file=local(name);
            require(Files.isRegularFile(file,NOFOLLOW_LINKS) && file.toRealPath().equals(file),
                "Missing or redirected import file "+name);
            return file;
        }
        Asset asset(String name) {
            return ()->Files.newInputStream(checked(name),NOFOLLOW_LINKS);
        }
        List<Object> rows(String name) throws IOException {
            var models=list(Json.parse(readText(checked(name)),Budget::poll,200000));
            require(!models.isEmpty() && models.size()<=16384,"Expected 1..16384 import entries");
            return models;
        }
        String optionalText(String name) throws IOException {
            if(Files.notExists(local(name),NOFOLLOW_LINKS)) return "";
            return readText(checked(name));
        }
    }

    static String readText(Path path) throws IOException {
        Budget.poll();
        int limit=2<<20;
        require(Files.isRegularFile(path,NOFOLLOW_LINKS) && Files.size(path)<=limit,"Invalid import config "+path);
        try(var input=Files.newInputStream(path,NOFOLLOW_LINKS)) {
            byte[] raw=input.readNBytes(limit+1);
            require(raw.length<=limit,"Oversized import config "+path);
            return UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString();
        }
    }
}

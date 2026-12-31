package lab.modelcore.pack;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.zip.ZipFile;
import lab.modelcore.compiler.Budget;
import lab.modelcore.composer.Json;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static lab.modelcore.compiler.Data.*;

/**
 * Worker-only assembly of read-only plugin contributions into a temporary compiler
 * project. No server objects, no writes to source directories, no archive paths
 * outside the declared prefix. Model parsing, variants and caching stay in PackBuilder.
 */
public final class ResourceProject {
    private ResourceProject() {}
    public record Input(String namespace, Path container, boolean jar, String root, Set<String> requires) {
        public Input {
            requires=Set.copyOf(requires);
            require(namespace.matches("[a-z0-9_-]{1,32}") && !namespace.contains("__")
                && !namespace.endsWith("_"),"Invalid namespace "+namespace);
            relative(root);
        }
    }
    public record Content(Set<String> keys, Map<String,String> documents) {
        public Content { keys=Set.copyOf(keys); documents=Map.copyOf(documents); }
    }
    private static final Set<String> BASE=Set.of("blueprints","fashion","models","pack","templates","templates.yml");
    private static final Set<String> FOLDERS=Set.of("models","scenes","materials");
    private static final String MANIFEST="model-resources.json";
    private static final class Limit {
        int entries;
        long remaining,documents=8L<<20;
        Limit(long bytes) { remaining=bytes; }
        void visit() {
            Budget.poll();
            require(++entries<=32768,"Too many resource entries");
        }
        void copy(InputStream in,long length,Path target) throws IOException {
            require(length>=0 && length<=32L<<20 && length<=remaining,"Invalid resource size "+target.getFileName());
            remaining-=length;
            Files.createDirectories(target.getParent());
            try(var out=Files.newOutputStream(target,StandardOpenOption.CREATE_NEW)) {
                byte[] buffer=new byte[16384];
                for(long left=length;left>0;) {
                    Budget.poll();
                    int n=in.read(buffer,0,(int)Math.min(buffer.length,left));
                    if(n<=0) throw new EOFException("Truncated resource "+target);
                    out.write(buffer,0,n);
                    left-=n;
                }
                require(in.read()==-1,"Resource length changed "+target);
            }
        }
    }

    /** The caller owns the new temporary directory, including cleanup on failure. */
    public static Map<String,Content> assemble(Path project, Path work, List<Input> sources) throws IOException {
        require(!sources.isEmpty() && sources.size()<=128,"Expected 1..128 resource sources");
        var ordered=new LinkedHashMap<String,Input>();
        for(var source:sources) require(ordered.putIfAbsent(source.namespace,source)==null,
            "Duplicate resource namespace "+source.namespace);
        var done=new LinkedHashSet<String>();
        for(String key:ordered.keySet()) order(key,ordered,new LinkedHashSet<>(),done);
        Files.createDirectory(work);
        var baseLimit=new Limit(512L<<20);
        for(String name:new TreeSet<>(BASE)) {
            Path original=project.resolve(name);
            if(Files.notExists(original,NOFOLLOW_LINKS)) continue;
            copyTree(original,work.resolve(name),baseLimit);
        }
        var manifest=read(project.resolve(MANIFEST));
        require(Set.of("models","templates").containsAll(manifest.keySet()),"Invalid "+MANIFEST);
        var models=new LinkedHashMap<>(sub(manifest,"models"));
        var templates=new LinkedHashMap<>(sub(manifest,"templates"));
        var result=new LinkedHashMap<String,Content>();
        var limit=new Limit(128L<<20);
        for(String namespace:done) {
            Input source=ordered.get(namespace);
            String prefix="contributions/"+namespace+"/";
            Path dest=work.resolve(prefix);
            Files.createDirectories(dest);
            try {
                if(source.jar) fromZip(source,dest,limit);
                else {
                    Path folder=source.container;
                    checkedFolder(folder);
                    for(String name:source.root.split("/")) {
                        folder=folder.resolve(name);
                        checkedFolder(folder);
                    }
                    for(String name:List.of("models","materials","scenes",MANIFEST)) {
                        var p=folder.resolve(name);
                        if(Files.notExists(p,NOFOLLOW_LINKS)) continue;
                        copyTree(p,dest.resolve(name),limit);
                    }
                }
                result.put(namespace,collect(source,dest,prefix,models,templates,limit));
            } catch(IllegalArgumentException | IOException bad) {
                throw new IOException("Resource "+namespace+" ("+source.container+"!/"+source.root+"): "+bad.getMessage(),bad);
            }
        }
        Files.writeString(work.resolve(MANIFEST),Json.compact(map("models",models,"templates",templates)),StandardOpenOption.CREATE_NEW);
        ResourceVariants.load(work); // validates parent references and cycles before compilation
        return Map.copyOf(result);
    }

    private static void order(String id,Map<String,Input> inputs,Set<String> chain,Set<String> done) {
        if(done.contains(id)) return;
        require(chain.add(id),"Source cycle "+chain+" -> "+id);
        var input=inputs.get(id);
        require(input!=null,"Missing source dependency "+chain);
        for(String dep:new TreeSet<>(input.requires)) order(dep,inputs,chain,done);
        chain.remove(id);
        done.add(id);
    }

    private static void relative(String name) {
        require(!name.isEmpty() && name.length()<=384 && !name.contains("\\") && !name.contains(":")
            && name.chars().noneMatch(Character::isISOControl),"Invalid resource path "+name);
        String[] parts=name.split("/",-1);
        require(parts.length<=18,"Excessive resource depth "+name);
        for(String part:parts) require(!part.isBlank() && !part.endsWith(".") && !part.endsWith(" ")
            && !part.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?"),"Invalid resource path "+name);
    }
    private static void checkedFolder(Path path) throws IOException {
        var attrs=Files.readAttributes(path,BasicFileAttributes.class,NOFOLLOW_LINKS);
        require(attrs.isDirectory() && !attrs.isSymbolicLink() && !attrs.isOther(),"Expected local source directory "+path);
    }
    private static void copyTree(Path from,Path to,Limit limit) throws IOException {
        Files.walkFileTree(from,Set.of(),18,new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir,BasicFileAttributes attrs) throws IOException {
                limit.visit();
                checkedFolder(dir);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path path,BasicFileAttributes attrs) throws IOException {
                limit.visit();
                require(attrs.isRegularFile() && !attrs.isOther(),"Invalid resource or link "+path);
                String name=from.relativize(path).toString().replace('\\','/');
                if(!name.isEmpty()) relative(name);
                try(var stream=Files.newInputStream(path,NOFOLLOW_LINKS)) {
                    limit.copy(stream,attrs.size(),name.isEmpty()?to:to.resolve(name));
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }
    private static void fromZip(Input source,Path dest,Limit limit) throws IOException {
        String prefix=source.root+"/";
        require(Files.isRegularFile(source.container,NOFOLLOW_LINKS),"Expected a local plugin JAR");
        var seen=new HashSet<String>();
        try(var zip=new ZipFile(source.container.toFile())) {
            var entries=zip.entries();
            while(entries.hasMoreElements()) {
                var entry=entries.nextElement();
                if(!entry.getName().startsWith(prefix)) continue;
                limit.visit();
                String name=entry.getName().substring(prefix.length());
                if(name.isEmpty() && entry.isDirectory()) continue;
                if(entry.isDirectory()) name=name.substring(0,name.length()-1);
                relative(name);
                require(seen.add(name.toLowerCase(Locale.ROOT)),"Duplicate resource "+name);
                if(entry.isDirectory()) continue;
                if(!name.equals(MANIFEST) && !FOLDERS.contains(name.split("/",2)[0])) continue;
                try(var in=zip.getInputStream(entry)) { limit.copy(in,entry.getSize(),dest.resolve(name)); }
            }
        }
    }

    private static Map<String,Object> read(Path path) throws IOException {
        return Files.notExists(path,NOFOLLOW_LINKS)?map():obj(Json.parse(PackBuilder.config(path),Budget::poll,100000));
    }
    private static Content collect(Input source,Path dir,String prefix,Map<String,Object> models,
                                   Map<String,Object> templates,Limit limit) throws IOException {
        String ns=source.namespace+":";
        var keys=new LinkedHashSet<String>();
        var docs=new TreeMap<String,String>();
        var custom=read(dir.resolve(MANIFEST));
        require(Set.of("templates","models").containsAll(custom.keySet()),"Use templates and models in "+MANIFEST);
        for(String group:List.of("templates","models")) {
            for(var e:sub(custom,group).entrySet()) {
                String key=e.getKey();
                require(key.startsWith(ns),"Wrong namespace for "+key);
                var row=new LinkedHashMap<>(obj(e.getValue()));
                if(row.containsKey("file")) {
                    String file=str(row,"file","");
                    relative(file);
                    require(file.startsWith("models/"),"Files must be under models/");
                    row.put("file",prefix+file);
                }
                checkOptions(source,row);
                boolean model=group.equals("models");
                require((model?models:templates).putIfAbsent(key,row)==null,"Resource conflict "+key);
                if(model) keys.add(key);
            }
        }
        try(var paths=Files.walk(dir)) {
            for(Path file:paths.filter(Files::isRegularFile).sorted().toList()) {
                String path=dir.relativize(file).toString().replace('\\','/');
                if(path.startsWith("scenes/") || path.startsWith("materials/")) {
                    if(!path.matches(".*\\.(json|ya?ml)")) continue;
                    long bytes=Files.size(file);
                    require(bytes<=1L<<20 && (limit.documents-=bytes)>=0,"Document limit exceeded "+path);
                    docs.put(path,Files.readString(file));
                }
                if(custom.containsKey("models") || !path.startsWith("models/")
                        || !(path.endsWith(".bbmodel") || path.endsWith(".geo.json"))) continue;
                String filename=file.getFileName().toString();
                String stem=filename.substring(0,filename.length()-(filename.endsWith(".bbmodel")?8:9));
                var row=new LinkedHashMap<>(read(file.resolveSibling(stem+".ui.json")));
                if(!flag(row,"standalone",true)) continue;
                row.remove("standalone");
                String local=str(row,"id",stem);
                String key=ns+local;
                row.remove("id");
                require(!row.containsKey("file"),"Models use their own file path: "+key);
                row.put("file",prefix+path);
                if(Collections.disjoint(row.keySet(),Set.of("animations","animation","import_clips","extends")))
                    row.put("animations","all");
                checkOptions(source,row);
                require(models.putIfAbsent(key,row)==null,"Duplicate model "+key+" in "+path);
                keys.add(key);
            }
        }
        require(!keys.isEmpty() || !docs.isEmpty() || !sub(custom,"templates").isEmpty(),"No resources discovered");
        return new Content(keys,docs);
    }
    private static void checkOptions(Input source,Map<String,Object> row) {
        require(!row.containsKey("id"),"Catalog ids are derived from namespaced keys");
        var links=new ArrayList<>(sub(row,"references").values());
        if(row.containsKey("extends")) links.add(row.get("extends"));
        for(Object value:links) {
            String ref=Objects.toString(value,"");
            String dep=ref.split(":",2)[0];
            require(dep.equals(source.namespace) || source.requires.contains(dep),"Undeclared dependency "+ref);
        }
    }
}

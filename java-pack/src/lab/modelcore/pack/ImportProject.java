package lab.modelcore.pack;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.Inputs;
import lab.modelcore.composer.Json;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static lab.modelcore.compiler.Data.*;

/** Produces a fresh blueprints project. No source edits, script execution or replacement of live assets. */
public final class ImportProject {
    private ImportProject() {}
    public static final String INDEX="imports.json";
    public record Result(int models,int catalogEntries,int excluded,int warnings,int added,int changed,
                         int unchanged,int removed,long assetBytes) {}

    /** Exact source IDs or an explicit wildcard. Denials and upstream restrictions always win. */
    public record Policy(Set<String> allow,Set<String> deny,Set<String> kinds,Set<String> disabledNamespaces,
                         Map<String,Object> defaults,Map<String,Object> overrides) {
        public Policy {
            allow=Set.copyOf(allow);
            deny=Set.copyOf(deny);
            kinds=Set.copyOf(kinds);
            var namespaces=new HashSet<String>();
            for(String name:disabledNamespaces) {
                require(name.matches("[a-zA-Z0-9_.-]+"),"Invalid disabled namespace");
                namespaces.add(name.toLowerCase(Locale.ROOT));
            }
            disabledNamespaces=Set.copyOf(namespaces);
            defaults=Map.copyOf(defaults);
            overrides=Map.copyOf(overrides);
            require(!allow.isEmpty(),"Set allow to authorized model_id values or [\"*\"]");
        }
        public static Policy read(Path path) throws IOException {
            var policy=obj(Json.parse(ManifestImporter.readText(path),Budget::poll,100000));
            require(Set.of("allow","deny","kinds","disabled_namespaces","defaults","overrides")
                .containsAll(policy.keySet()),"Unknown import policy property");
            return new Policy(names(policy,"allow"),names(policy,"deny"),names(policy,"kinds"),
                names(policy,"disabled_namespaces"),sub(policy,"defaults"),sub(policy,"overrides"));
        }
        private static Set<String> names(Map<String,Object> policy,String key) {
            var result=new HashSet<String>();
            for(var item:rows(policy,key)) {
                require(item instanceof String s && !s.isBlank() && result.add(s),"Invalid or duplicate "+key);
            }
            return result;
        }
        private String exclusion(ModelImporter.Entry entry) {
            String id=entry.originalId();
            if(!entry.enabled()) return "disabled";
            if(!entry.authorized() || deny.contains(id) || !(allow.contains("*") || allow.contains(id)))
                return "not_authorized";
            if(disabledNamespaces.contains(id.split(":",2)[0].toLowerCase(Locale.ROOT))) return "disabled_namespace";
            if(!kinds.isEmpty() && !kinds.contains(entry.kind())) return "kind";
            return "";
        }
    }

    /** Always reserve room for .p256.native so changing export mode cannot change model IDs. */
    public static String stableId(String key) {
        validate(key,"key");
        String id=key.toLowerCase(Locale.ROOT);
        if(validId(id)) return id;
        String prefix=id.replaceAll("[^a-z0-9_-]+","_");
        return prefix.substring(0,Math.min(35,prefix.length()))+"_"+Inputs.hash(key.getBytes(UTF_8)).substring(0,16);
    }
    private static boolean validId(String id) {
        return id.matches("(?!.*\\.\\.)[a-z0-9_.-]{0,51}[a-z0-9_-]");
    }
    private static void validate(String value,String field) {
        require(value!=null && !value.isBlank() && value.length()<=512
            && value.codePoints().noneMatch(Character::isISOControl),"Invalid import "+field);
    }

    /** Run on a worker. A previous export is used only to compare fingerprints, never as a trusted file cache. */
    public static Result write(ModelImporter importer,Policy policy,Path output,Path previous,
                               PackBuilder.Options options) throws IOException {
        Path target=output.toAbsolutePath().normalize();
        require(target.getParent()!=null && Files.notExists(target,NOFOLLOW_LINKS),"Import requires a new output directory");
        var budget=new Budget(options.timeout(),options.memoryBudget());
        try(var scope=budget.enter()) {
            var history=new HashMap<String,String>();
            if(previous!=null) {
                var index=obj(Json.parse(ManifestImporter.readText(previous.resolve(INDEX)),Budget::poll,200000));
                require(integer(index.get("schema"))==1,"Unsupported previous import schema");
                var models=rows(index,"models");
                require(!models.isEmpty() && models.size()<=512,"Invalid previous import index");
                for(var item:models) {
                    var entry=obj(item);
                    String fingerprint=ManifestImporter.field(entry,"fingerprint","");
                    require(fingerprint.matches("[0-9a-f]{64}"),"Invalid previous fingerprint");
                    require(history.put(ManifestImporter.field(entry,"model_id",""),fingerprint)==null,
                        "Duplicate previous import ID");
                }
            }
            Path stage=Files.createTempDirectory(target.getParent(),".modelcore-import-");
            try {
                var writer=new Writer(stage,policy,history);
                importer.read(writer::accept);
                require(writer.seen.containsAll(policy.overrides.keySet()),"Unknown model_id in overrides");
                for(var id:policy.allow) require(id.equals("*") || writer.seen.contains(id),"Unknown allowed model_id "+id);
                require(!writer.entries.isEmpty(),"No enabled, authorized models matched the policy");
                int count=PackBuilder.catalog(stage,options.profile()).size();
                byte[] index=compactJson(map("schema",1,"models",writer.entries,"excluded",writer.excluded)).getBytes(UTF_8);
                require(index.length<=2<<20,"Import index exceeds 2 MiB. Select a smaller group.");
                Files.write(stage.resolve(INDEX),index,StandardOpenOption.CREATE_NEW);
                budget.check();
                Files.move(stage,target);
                return new Result(writer.entries.size(),count,writer.excluded.size(),writer.warnings,
                    writer.added,writer.changed,writer.unchanged,history.size(),writer.bytes);
            } catch(IOException | RuntimeException | Error failure) {
                try { clean(stage); } catch(IOException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }
    }

    private static final class Writer {
        final Path stage;
        final Policy policy;
        final Map<String,String> history;
        final Set<String> seen=new HashSet<>(),ids=new HashSet<>(),keys=new HashSet<>();
        final List<Object> entries=new ArrayList<>(),excluded=new ArrayList<>();
        final byte[] buffer=new byte[65536];
        int warnings,added,changed,unchanged,files;
        long bytes,configBytes,indexBytes=64;
        Writer(Path stage,Policy policy,Map<String,String> history) {
            this.stage=stage; this.policy=policy; this.history=history;
        }
        void accept(ModelImporter.Entry entry) throws IOException {
            Budget.poll();
            String original=entry.originalId(),key=entry.key();
            validate(original,"model_id"); validate(key,"key");
            require(seen.size()<16384 && seen.add(original),"Excessive or duplicate model_id "+original);
            String reason=policy.exclusion(entry);
            if(!reason.isEmpty()) {
                append(excluded,map("model_id",original,"reason",reason));
                return;
            }
            require(keys.add(key.toLowerCase(Locale.ROOT)),"Duplicate source key "+key);
            require(entries.size()<512,"Too many imported models. Select a smaller group.");
            validate(entry.name(),"display name");
            validate(entry.kind(),"kind");
            var settings=new LinkedHashMap<>(entry.options());
            var overrides=sub(policy.overrides,original);
            settings.putAll(policy.defaults);
            settings.putAll(overrides);
            String id=ManifestImporter.field(settings,"id",stableId(key));
            require(validId(id) && ids.add(id),"Invalid or duplicate internal ID "+id+" (maximum 52 characters)");
            var notes=new ArrayList<>(entry.warnings());
            require(notes.size()<=128,"Too many import warnings");
            for(String note:notes) validate(note,"warning");
            String label=ManifestImporter.field(settings,"name",entry.name());
            validate(label,"name");
            if(label.codePointCount(0,label.length())>24) {
                label=label.substring(0,label.offsetByCodePoints(0,24));
                notes.add("Catalog name shortened to 24 code points");
            }
            if(flag(entry.options(),"retain_hidden",false) && !flag(settings,"retain_hidden",false)
                    && !overrides.containsKey("initially_hidden") && !policy.defaults.containsKey("initially_hidden")) {
                settings.remove("initially_hidden");
                notes.add("Hidden branches excluded by policy");
            }
            settings.put("id",id);
            settings.put("name",label);
            require(!settings.containsKey("file") && !settings.containsKey("standalone"),"Invalid import model options");
            var assets=entry.files();
            require(assets.containsKey("model.bbmodel")!=assets.containsKey("model.geo.json"),
                "Expected exactly one model for "+original);
            require(assets.size()<=162,"Too many model assets for "+original);
            for(Object file:rows(settings,"animation_files"))
                require(file instanceof String s && assets.containsKey(s),"Missing animation asset "+file);
            for(String field:List.of("animation_file","texture")) if(settings.containsKey(field))
                require(settings.get(field) instanceof String s && assets.containsKey(s),"Missing "+field+" asset");
            byte[] config=compactJson(settings).getBytes(UTF_8);
            require(config.length<=2<<20 && (configBytes+=config.length)<=8L<<20,"Excessive import options for "+original);
            Path dir=Files.createDirectories(stage.resolve("blueprints").resolve("model-"+id));
            var hashes=new TreeMap<String,String>();
            var unique=new HashSet<String>();
            for(var pair:new TreeMap<>(assets).entrySet()) {
                String name=pair.getKey();
                validate(name,"asset");
                require(unique.add(name.toLowerCase(Locale.ROOT)) && safeName(name),"Unsafe or duplicate asset "+name);
                Path path=dir.resolve(name);
                Files.createDirectories(path.getParent());
                hashes.put(name,copy(pair.getValue(),path));
            }
            Files.write(dir.resolve("model.ui.json"),config,StandardOpenOption.CREATE_NEW);
            hashes.put("model.ui.json",Inputs.hash(config));
            String fingerprint=Inputs.hash(compactJson(hashes).getBytes(UTF_8));
            String before=history.remove(original);
            if(before==null) added++;
            else if(before.equals(fingerprint)) unchanged++;
            else changed++;
            warnings+=notes.size();
            append(entries,map("model_id",original,"key",key,"id",id,"display_name",entry.name(),
                "kind",entry.kind(),"fingerprint",fingerprint,"warnings",notes));
        }

        private void append(List<Object> list,Map<String,Object> row) {
            indexBytes+=compactJson(row).getBytes(UTF_8).length+1;
            require(indexBytes<=2L<<20,"Import index exceeds 2 MiB. Select a smaller group.");
            list.add(row);
        }

        private static boolean safeName(String name) {
            if(name.equals("model.bbmodel") || name.equals("model.geo.json")) return true;
            String lower=name.toLowerCase(Locale.ROOT);
            if(lower.endsWith(".ui.json") || lower.endsWith(".geo.json")
                    || !(lower.endsWith(".json") || lower.endsWith(".png") || lower.endsWith(".png.mcmeta"))) return false;
            String[] parts=name.split("/",-1);
            if(parts.length>12) return false;
            for(String p:parts)
                if(p.isBlank() || p.endsWith(".") || p.endsWith(" ") || p.contains("\\") || p.contains(":")
                    || p.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?")) return false;
            return true;
        }

        private String copy(ModelImporter.Asset asset,Path path) throws IOException {
            Budget.poll();
            require(++files<=16384,"Too many imported assets");
            MessageDigest hash;
            try { hash=MessageDigest.getInstance("SHA-256"); }
            catch(NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
            try(var in=asset.open();var out=Files.newOutputStream(path,StandardOpenOption.CREATE_NEW)) {
                long size=0;
                for(int n;(n=in.read(buffer))!=-1;) {
                    Budget.poll();
                    require(n>0 && (size+=n)<=32L<<20 && (bytes+=n)<=1L<<30,"Invalid or excessive import stream");
                    hash.update(buffer,0,n);
                    out.write(buffer,0,n);
                }
                require(size>0,"Empty import asset "+path.getFileName());
            }
            return HexFormat.of().formatHex(hash.digest());
        }
    }

    private static void clean(Path stage) throws IOException {
        Files.walkFileTree(stage,new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs) throws IOException {
                Files.delete(file); return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir,IOException error) throws IOException {
                if(error!=null) throw error;
                Files.delete(dir); return FileVisitResult.CONTINUE;
            }
        });
    }
}

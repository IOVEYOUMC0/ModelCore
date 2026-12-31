package lab.modelcore.pack;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.Inputs;
import lab.modelcore.compiler.RuntimeAnimation;
import lab.modelcore.compiler.RuntimeControllerSpec;
import lab.modelcore.composer.Json;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;

/** Read-only, recursively discovered sources. Existing models/ remains a flat directory. */
final class Blueprints {
    private Blueprints() {}

    static void append(Path root,List<Object> rows,PackBuilder.Profile profile) throws IOException {
        Path folder=root.resolve("blueprints");
        if(Files.notExists(folder,LinkOption.NOFOLLOW_LINKS)) return;
        var files=new ArrayList<Path>();
        var ordered=Comparator.comparing((Path p)->relative(root,p).toLowerCase(Locale.ROOT))
            .thenComparing(p->relative(root,p));
        Files.walkFileTree(folder,Set.of(),16,new SimpleFileVisitor<>() {
            int entries;
            private void check(Path file,BasicFileAttributes attrs) throws IOException {
                Budget.poll();
                require(++entries<=16384,"Too many entries in blueprints/");
                require(!attrs.isSymbolicLink() && !attrs.isOther(),"Unsupported link or special file "+file);
                if(attrs.isDirectory()) require(file.toRealPath().equals(root.toRealPath().resolve(root.relativize(file))),
                    "Redirected blueprint folder "+file);
            }
            @Override public FileVisitResult preVisitDirectory(Path dir,BasicFileAttributes attrs) throws IOException {
                check(dir,attrs);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs) throws IOException {
                check(file,attrs);
                require(!file.equals(folder) && attrs.isRegularFile(),"Invalid blueprint or nesting exceeds 16 levels: "+file);
                String name=file.getFileName().toString();
                String lower=name.toLowerCase(Locale.ROOT);
                require(!lower.endsWith(".ajmodel"),"Unsupported .ajmodel, export a .bbmodel first: "+file);
                if(lower.endsWith(".bbmodel") || lower.endsWith(".geo.json")) {
                    require(name.endsWith(".bbmodel") || name.endsWith(".geo.json"),"Use lowercase extension: "+file);
                    require(files.size()<512,"Too many blueprint sources");
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(ordered);
        long configBytes=0;
        for(var file:files) {
            Budget.poll();
            String name=file.getFileName().toString();
            String stem=name.substring(0,name.length()-(name.endsWith(".geo.json")?9:8));
            require(!stem.isBlank(),"Missing blueprint name "+file);
            String id=stem.matches("[A-Za-z0-9_.-]{1,64}") ? stem.toLowerCase(Locale.ROOT)
                : "bb_"+Inputs.hash(stem.getBytes(UTF_8)).substring(0,10);
            String label=stem.substring(0,stem.offsetByCodePoints(0,Math.min(24,stem.codePointCount(0,stem.length()))));
            var row=map("id",id,"name",label,"file",relative(root,file));
            Path side=file.resolveSibling(stem+".ui.json");
            if(!Files.notExists(side,LinkOption.NOFOLLOW_LINKS)) {
                long length=Files.size(side);
                require(length<=2L<<20 && (configBytes+=length)<=8L<<20
                    && Files.isRegularFile(side,LinkOption.NOFOLLOW_LINKS),"Invalid or excessive blueprint configuration "+side);
                try {
                    var settings=obj(Json.parse(Files.readString(side),Budget::poll,100000));
                    require(!settings.containsKey("file"),"file is determined by the blueprint name");
                    if(!flag(settings,"standalone",true)) {
                        require(settings.size()==1,"An attachment-only blueprint must be configured by its parent");
                        continue;
                    }
                    row.putAll(settings);
                    row.remove("standalone");
                } catch(IllegalArgumentException invalid) {
                    throw new IllegalArgumentException(relative(root,side)+": "+invalid.getMessage(),invalid);
                }
            }
            if(!row.containsKey("animation_file") && !row.containsKey("animation_files") && Files.exists(file.resolveSibling(stem+".animations.json"))) {
                require(Files.notExists(file.resolveSibling(stem+".animation.json")),
                    "Ambiguous animation sidecars for "+name+", set animation_file in .ui.json");
                row.put("animation_file",stem+".animations.json");
            }
            if(!row.containsKey("animation") && !row.containsKey("animations") && !row.containsKey("import_clips")
                && !("selected".equals(row.get("animation_import")) && RuntimeAnimation.enabled(row)
                    && !RuntimeControllerSpec.references(sub(row,"runtime_animation")).isEmpty()))
                row.put("animations","all");
            if(profile==PackBuilder.Profile.NATIVE_ONLY) row.putIfAbsent("backend","native");
            if("native".equals(row.get("backend")) && row.containsKey("import_clips"))
                row.putIfAbsent("native_motion",true);
                    require(rows.size()<PackBuilder.LOGICAL_MODEL_LIMIT,
                        "Too many logical models including blueprints (max "+PackBuilder.LOGICAL_MODEL_LIMIT+")");
            rows.add(row);
        }
    }

    private static String relative(Path root,Path file) {
        return root.relativize(file).toString().replace('\\','/');
    }
}

package lab.modelcore.cli;

import lab.modelcore.pack.*;
import lab.modelcore.composer.Json;
import java.nio.file.*;
import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** New CI commands emit one JSON value by default. Keep the existing build event stream untouched. */
final class AssetCommands {
    private AssetCommands() {}
    static final Set<String> NAMES=Set.of("validate","inspect","optimize","compile","build-pack","cache-inspect");
    static int run(String command,Path project,Path output,PackBuilder.Options options,
                   String model,String cacheKey,boolean human) {
        try {
            Map<String,Object> report;
            if(command.equals("cache-inspect")) {
                report=ResourceInspection.cached(options,cacheKey);
            } else if(command.equals("compile") || command.equals("build-pack")) {
                require(output!=null,command+" requires --output NEW_DIR");
                var result=PackBuilder.build(project,output,options,null,null,model.isBlank()?null:model,false);
                report=map("schema",1,"ok",true,"target",options.target().client(),"compiled",result.models(),
                    "packBytes",result.bytes(),"cacheHits",result.cacheHits(),"elapsedMs",result.elapsed().toMillis());
            } else {
                report=ResourceInspection.inspect(project,options,model,command.equals("optimize"));
                if(command.equals("optimize") && output!=null) {
                    Files.createDirectories(output);
                    require(Files.isDirectory(output,LinkOption.NOFOLLOW_LINKS),"Use a new or empty output directory");
                    try(var files=Files.list(output)) {
                        require(files.findAny().isEmpty(),"Use a new or empty output directory");
                    }
                    Files.writeString(output.resolve("optimization.json"),Json.write(report),StandardOpenOption.CREATE_NEW);
                }
            }
            return emit(report,human);
        } catch(Exception e) {
            String message=Objects.toString(e.getMessage(),e.getClass().getSimpleName());
            String file=message.contains("model-resources.json")?"model-resources.json":
                command.equals("cache-inspect")?"modelcore-v5/"+cacheKey+".zip":"project";
            return emit(map("schema",1,"ok",false,"diagnostics",List.of(map("level","error",
                "key",model.isBlank()?command:model,"file",file,"reason",message,
                "suggestion",command.equals("cache-inspect")?"Check target and key. Recompile only from original sources.":
                    "Check the referenced key, local path, target and output directory."))),human);
        }
    }

    private static int emit(Map<String,Object> report,boolean human) {
        boolean ok=Boolean.TRUE.equals(report.get("ok"));
        if(!human) System.out.println(Json.compact(report));
        else {
            System.out.println(ok?"OK":"FAILED");
            for(var raw:rows(report,"models")) {
                var row=obj(raw);
                System.out.printf("%s [%s] %s cubes, %s bones, %s tracks, %s RGBA bytes%n",
                    row.get("key"),row.get("file"),row.get("cubes"),row.get("bones"),
                    row.get("tracks"),row.get("textureBytesRGBA"));
                if(row.containsKey("cull")) System.out.println("  cull "+row.get("cull"));
                for(var warning:rows(row,"warnings")) System.out.println("  ! "+warning);
                for(var item:rows(row,"products")) System.out.println("  "+item);
            }
            for(var raw:rows(report,"diagnostics")) {
                var d=obj(raw);
                System.out.printf("%s [%s] %s%n  %s%n",d.get("key"),d.get("file"),d.get("reason"),d.get("suggestion"));
            }
            if(report.containsKey("compiled") || report.containsKey("cacheKey")) System.out.println(report);
        }
        return ok?0:1;
    }
}

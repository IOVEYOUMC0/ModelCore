package lab.modelcore.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import lab.modelcore.composer.Json;
import lab.modelcore.pack.*;
import static lab.modelcore.compiler.Data.*;

final class ImportCommand {
    private ImportCommand() {}
    static int run(String[] args) throws IOException {
        var options=new LinkedHashMap<String,String>();
        for(int i=1;i<args.length;i+=2) {
            String key=args[i];
            require(Set.of("--format","--project","--manifest","--policy","--output","--previous","--roles").contains(key)
                && i+1<args.length && !args[i+1].isBlank() && !args[i+1].startsWith("--")
                && options.put(key,args[i+1])==null,"Unknown, duplicate or incomplete option "+key);
        }
        require(options.keySet().containsAll(Set.of("--format","--project","--policy","--output")),
            "import requires --project, --format, --policy and --output");
        Path root=Path.of(options.get("--project"));
        ModelImporter importer=switch(options.get("--format")) {
            case "manifest" -> new ManifestImporter(root,options.getOrDefault("--manifest","models.json"));
            case "maid-tales" -> {
                require(!options.containsKey("--manifest"),"maid-tales uses runtime/tlm_models.json");
                yield new MaidTalesImporter(root);
            }
            default -> throw new IllegalArgumentException("Unknown import format "+options.get("--format"));
        };
        Path previous=options.containsKey("--previous")?Path.of(options.get("--previous")):null;
        var roles=options.containsKey("--roles")?TemplateConfig.load(Path.of(options.get("--roles"))):null;
        var result=ImportProject.write(importer,ImportProject.Policy.read(Path.of(options.get("--policy"))),
            Path.of(options.get("--output")),previous,PackBuilder.Options.defaults());
        var report=map("level","info","ok",true,"models",result.models(),
            "catalogEntries",result.catalogEntries(),"excluded",result.excluded(),"warnings",result.warnings(),
            "added",result.added(),"changed",result.changed(),"unchanged",result.unchanged(),"removed",result.removed(),
            "assetBytes",result.assetBytes(),"index",ImportProject.INDEX);
        if(roles!=null) report.put("preflight",RolePreflight.scan(Path.of(options.get("--output")),
            PackBuilder.Options.defaults(),roles));
        System.out.println(Json.compact(report));
        return 0;
    }
}

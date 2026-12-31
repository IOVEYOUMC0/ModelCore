package lab.modelcore.pack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import lab.modelcore.compiler.Budget;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.pack.ManifestImporter.field;

/** Optional adapter for the exported runtime manifest. No dependency on the source plugin. */
public record MaidTalesImporter(Path root) implements ModelImporter {
    @Override public void read(Sink sink) throws IOException {
        var source=new ManifestImporter.Source(root);
        var disabled=new HashSet<String>();
        source.optionalText("runtime/disabled-model-packs.txt").lines().map(String::strip)
            .filter(s->!s.isEmpty()).map(s->s.toLowerCase(Locale.ROOT)).forEach(disabled::add);
        for(Object raw:source.rows("runtime/tlm_models.json")) {
            Budget.poll();
            var row=obj(raw);
            String id=field(row,"model_id",""),key=field(row,"key","");
            require(key.matches("[a-zA-Z0-9_.-]+") && !key.contains(".."),
                "Invalid model key "+key);
            var files=new LinkedHashMap<String,Asset>();
            files.put("model.bbmodel",source.asset("models/"+key+".bbmodel"));
            var settings=map("retain_hidden",true,"bone_aliases",sub(row,"bone_aliases"));
            // Effective visibility includes inherited hiding. Only the self set can be
            // applied independently when a parent is shown again during playback.
            settings.put("initially_hidden",rows(row,row.containsKey("self_hidden_bones")?
                "self_hidden_bones":"hidden_bones"));
            if(row.containsKey("render_entity_scale")) settings.put("world",map("scale",num(row.get("render_entity_scale"))));
            if(row.containsKey("render_item_scale")) settings.put("scale",num(row.get("render_item_scale")));
            if(flag(row,"gecko",false)) {
                files.put("model.animation.json",source.asset("runtime/gecko/"+key+".json"));
                settings.put("animation_files",List.of("model.animation.json"));
            }
            var warnings=new ArrayList<String>();
            if(!rows(row,"procedural_animations").isEmpty())
                warnings.add("External animation scripts not executed: "+rows(row,"procedural_animations").size());
            if(!rows(row,"extra_textures").isEmpty())
                warnings.add("Alternate textures require separate models: "+rows(row,"extra_textures").size());
            boolean enabled=flag(row,"enabled",true) && !disabled.contains(id.split(":",2)[0].toLowerCase(Locale.ROOT));
            sink.accept(new Entry(id,key,field(row,"display_name",id),field(row,"kind",""),enabled,
                flag(row,"authorized",true),files,settings,warnings));
        }
    }
}

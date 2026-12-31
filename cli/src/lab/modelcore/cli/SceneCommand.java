package lab.modelcore.cli;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import lab.modelcore.composer.Json;
import lab.modelcore.composer.SceneDocument;

import static lab.modelcore.compiler.Data.*;

/** Read-only scene validation against the same artifact used by the server. */
final class SceneCommand {
    private SceneCommand() {}
    static int run(String[] args) throws IOException {
        Path file=null,output=null;
        for(int i=1;i<args.length;i+=2) {
            if(i+1==args.length) throw new IllegalArgumentException("Expected value for "+args[i]);
            if(args[i].equals("--file") && file==null) file=Path.of(args[i+1]);
            else if(args[i].equals("--output") && output==null) output=Path.of(args[i+1]);
            else throw new IllegalArgumentException("Unknown or duplicate option "+args[i]);
        }
        if(file==null) throw new IllegalArgumentException("scene --file LESSON.json [--output COMPILED_DIR]");
        SceneDocument doc;
        try(var in=Files.newInputStream(file)) { doc=SceneDocument.read(file.toString(),in); }
        if(output!=null) {
            Path report=output.resolve("models-report.json");
            if(Files.size(report)>128L<<20) throw new IOException("Report exceeds 128 MiB");
            var library=new HashMap<String,SceneDocument.Resource>();
            for(var raw:Json.list(Json.parse(Files.readString(report)),"models-report")) {
                var row=obj(raw);
                var clips=new HashSet<String>();
                var anchors=new HashSet<String>();
                var layouts=new HashSet<String>();
                for(var entry:rows(row,"animations")) clips.add(str(obj(entry),"name",""));
                var paths=new ArrayList<String>();
                for(var entry:rows(row,"component_nodes")) {
                    var node=list(entry);
                    anchors.add((String)node.get(0));
                    anchors.add((String)node.get(1));
                    anchors.add((String)node.get(2));
                    int parent=((Number)node.get(3)).intValue();
                    if(parent< -1 || parent>=paths.size()) throw new IllegalArgumentException("Invalid component parent "+parent);
                    String path=(parent<0?"":paths.get(parent)+"/")+node.get(2);
                    paths.add(path);
                    anchors.add(path);
                }
                for(var entry:rows(sub(sub(row,"native_motion"),"controls"),"nodes")) {
                    anchors.add(str(obj(entry),"key",""));
                    anchors.add(str(obj(entry),"name",""));
                }
                for(var entry:rows(row,"menu_viewports")) layouts.add((String)entry);
                var resource=new SceneDocument.Resource(str(row,"backend",""),clips,anchors,layouts);
                String id=str(row,"id","");
                if(library.putIfAbsent(id,resource)!=null) throw new IllegalArgumentException("Duplicate catalog id "+id);
            }
            doc.validate(id->library.get(id.replace(":","__")));
        }
        System.out.println(Json.compact(map("scene",doc.id(),"version",1,"duration",doc.duration(),
            "models",doc.nodes().size(),"actions",doc.events().size(),"tracks",doc.tracks().size(),
            "steps",doc.marks(),"waits",List.copyOf(doc.waits()),"catalog_checked",output!=null)));
        return 0;
    }
}

package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** Resolve one source element, including all physical cubes split from that element. */
final class CubeSelectors {
    private final Map<String,List<Integer>> index=new HashMap<>();
    private final Scene scene;

    CubeSelectors(Scene scene) {
        this.scene=scene;
        for(int i=0;i<scene.boxes.size();i++) {
            var source=scene.elements.get(scene.boxes.get(i));
            if(source==null) continue;
            for(var key:List.of("uuid","name")) {
                var id=str(source,key,"");
                if(!id.isBlank()) index.computeIfAbsent(key+":"+id,k->new ArrayList<>()).add(i);
            }
        }
    }
    List<Integer> resolve(Object target,String at) {
        var matches=index.get(target);
        require(matches!=null,at+" missing cube "+target+" (use uuid: or name:)");
        var original=scene.elements.get(scene.boxes.get(matches.getFirst()));
        for(int n:matches)
            require(original==scene.elements.get(scene.boxes.get(n)),at+" ambiguous cube "+target+" (use uuid:)");
        return matches;
    }
}

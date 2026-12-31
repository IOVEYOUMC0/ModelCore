package lab.modelcore;

import java.nio.file.*;
import java.util.List;
import lab.modelcore.pack.PackBuilder;

/** Reuse a freshly built deployment if supplied. Default tests isolate the named blueprint. */
final class TrailRoverFixture {
    private TrailRoverFixture() {}
    static ArtifactStore.Build load(Path project) throws Exception {
        var supplied=System.getenv("MODELCORE_TRAIL_PACK");
        if(supplied!=null && !supplied.isBlank()) return ArtifactStore.validate(Path.of(supplied));
        var folder=Files.createDirectories(project.resolve("blueprints/wayfarers"));
        for(var suffix:List.of(".bbmodel",".ui.json")) {
            String name="trail_rover"+suffix;
            Files.copy(Path.of("blueprints/wayfarers",name),folder.resolve(name));
        }
        var output=project.resolve("trail-output");
        PackBuilder.build(project,output,PackBuilder.Options.defaults(),null);
        return ArtifactStore.validate(output);
    }
}

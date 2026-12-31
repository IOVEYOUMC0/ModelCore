package lab.modelcore.cli;

import lab.modelcore.composer.Json;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.Inputs;
import lab.modelcore.compiler.ModelReader;
import lab.modelcore.pack.PackBuilder;
import lab.modelcore.pack.PackTarget;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import static lab.modelcore.compiler.Data.map;

/** Standalone, Bukkit-free compiler entry point. */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        int status;
        try { status = run(args); }
        catch (Exception | LinkageError error) {
            System.err.println("{\"level\":\"error\",\"message\":\"" + quote(error.toString()) + "\"}");
            status = 1;
        }
        if (status != 0) System.exit(status);
    }

    static int run(String[] args) throws Exception {
        if (args.length == 0 || args[0].equals("--help") || args[0].equals("-h")) {
            System.out.println("""
                    ModelCore Java compiler
                      import  --project DIR --format manifest|maid-tales --policy FILE --output NEW_DIR
                              [--manifest RELATIVE_PATH] [--previous IMPORT_DIR] [--roles TEMPLATE_FILE]
                      build   [--project DIR] [--output DIR] [--jobs N] [--ray-steps N]
                              [--timeout SECONDS] [--memory-mb N] [--cache DIR]
                              [--profile mixed|native-only] [--target VERSION]
                      validate | inspect [--project DIR] [--model ID] [--human|--json]
                      optimize [--project DIR] [--model ID] [--output NEW_DIR] [--human|--json]
                      compile [--model ID] | build-pack --output NEW_DIR [build flags] [--human|--json]
                      cache-inspect --cache DIR --key SHA256 [--target VERSION] [--human|--json]
                      native  [--project DIR] [--output ZIP] [--target VERSION]
                      check   --output DIR [--target VERSION]
                      scene   --file LESSON.json [--output COMPILED_DIR]
                      version
                    Read-only source queries (JSON, no resource pack required)
                      roles   Check source roles in templates.yml and group mapping problems.
                      scan    List model IDs, names, files and backends.
                      clips   --model ID    List all source actions before import filtering.
                      diagnose --animations --model ID   Bind every source clip in isolation, without compiling a pack.
                      nodes   --model ID
                      pose    --model ID --node SELECTOR [--clip NAME] [--seconds N]
                      All queries accept [--project DIR] [--profile mixed|native-only] [--target VERSION]
                                       [--timeout SECONDS] [--memory-mb N]
                      Use a selector from nodes. Pose defaults to the primary clip at 0 seconds.
                      Coordinates are in author pixels. The matrix is a row-major 3x4 model-space transform.
                    Default and mixed target: 26.3
                    Native-only build and standalone native export: %s
                    Use item_display=fixed on 1.21.x and none on 26.x.
                    """.formatted(PackTarget.releases()));
            return 0;
        }
        String command = args[0].toLowerCase(Locale.ROOT);
        if(command.equals("import")) return ImportCommand.run(args);
        if(command.equals("scene")) return SceneCommand.run(args);
        boolean query = command.equals("roles") || command.equals("scan") || command.equals("nodes") || command.equals("pose") || command.equals("clips") || command.equals("diagnose");
        boolean assets=AssetCommands.NAMES.contains(command), human=false;
        boolean writes=command.equals("compile") || command.equals("build-pack");
        String model = "", node = "", clip = "", cacheKey="";
        double seconds = 0;
        Path project = Path.of(".").toAbsolutePath().normalize();
        Path output = null;
        int jobs = PackBuilder.Options.defaults().jobs(), raySteps = 900, timeout = 600;
        long memory = 512;
        Path cache = null;
        PackBuilder.Profile profile = PackBuilder.Profile.MIXED;
        PackTarget target = null;
        for (int i = 1; i < args.length; i++) {
            String key = args[i];
            if (key.equals("--project")) project = Path.of(value(args, ++i));
            else if (assets && key.equals("--human")) human=true;
            else if (assets && key.equals("--json")) human=false;
            else if (command.equals("cache-inspect") && key.equals("--key")) cacheKey=value(args, ++i);
            else if (assets && !command.equals("build-pack") && !command.equals("cache-inspect") && key.equals("--model"))
                model=value(args, ++i).strip().toLowerCase(Locale.ROOT);
            else if (!query && (!assets || writes || command.equals("optimize")) && key.equals("--output")) output = Path.of(value(args, ++i));
            else if (!query && key.equals("--jobs")) jobs = Integer.parseInt(value(args, ++i));
            else if (!query && key.equals("--ray-steps")) raySteps = Integer.parseInt(value(args, ++i));
            else if (key.equals("--timeout")) timeout = Integer.parseInt(value(args, ++i));
            else if (key.equals("--memory-mb")) memory = Long.parseLong(value(args, ++i));
            else if (!query && (!assets || writes || command.equals("cache-inspect")) && key.equals("--cache")) cache = Path.of(value(args, ++i));
            else if (key.equals("--model") && query && !command.equals("scan") && !command.equals("roles"))
                model = value(args, ++i).strip().toLowerCase(Locale.ROOT);
            else if (key.equals("--animations") && command.equals("diagnose")) continue;
            else if (key.equals("--node") && command.equals("pose")) node = value(args, ++i);
            else if (key.equals("--clip") && command.equals("pose")) clip = value(args, ++i);
            else if (key.equals("--seconds") && command.equals("pose")) {
                seconds = Double.parseDouble(value(args, ++i));
                if (!Double.isFinite(seconds) || seconds < 0)
                    throw new IllegalArgumentException("--seconds must be finite and nonnegative");
            }
            else if (key.equals("--target")) target = PackTarget.parse(value(args, ++i));
            else if (key.equals("--profile")) profile = switch (value(args, ++i).toLowerCase(Locale.ROOT)) {
                case "mixed" -> PackBuilder.Profile.MIXED;
                case "native-only", "native_only" -> PackBuilder.Profile.NATIVE_ONLY;
                default -> throw new IllegalArgumentException("unknown profile " + args[i]);
            };
            else throw new IllegalArgumentException("unknown option " + key);
        }
        if (command.equals("version")) {
            System.out.println(PackBuilder.VERSION);
            return 0;
        }
        if (command.equals("check")) {
            if (output == null) throw new IllegalArgumentException("check requires --output");
            if (target==null) PackBuilder.verify(output);
            else PackBuilder.verify(output,target);
            System.out.println("{\"level\":\"info\",\"ok\":true}");
            return 0;
        }
        if (!query && !assets && !command.equals("build") && !command.equals("native"))
            throw new IllegalArgumentException("unknown command " + command);
        if (!query && !assets && output == null) output = project.resolve(command.equals("native")
                ? "ModelCore-Native.zip" : "dist");
        if(cache!=null && !cache.isAbsolute()) cache=project.resolve(cache).normalize();
        if (command.equals("native") && profile != PackBuilder.Profile.MIXED)
            throw new IllegalArgumentException("native exports a standalone ZIP and does not accept --profile");
        if (target==null) target=PackTarget.MC_26_3;
        var options = new PackBuilder.Options(jobs, raySteps, Duration.ofSeconds(timeout),
                Math.multiplyExact(memory,1L << 20), cache, profile, target);
        // Interrupting the build thread reaches Budget.check in every model and sample loop.
        Thread buildThread = Thread.currentThread();
        Thread shutdown = new Thread(buildThread::interrupt, "ModelCore cancellation");
        Runtime.getRuntime().addShutdownHook(shutdown);
        try {
            if (assets) return AssetCommands.run(command,project,output,options,model,cacheKey,human);
            if (query) {
                query(command, project, options, model, clip, node, seconds);
                return 0;
            }
            var result = command.equals("native")
                    ? PackBuilder.buildNativeOnly(project, output, options, (done, total, current) ->
                        progress(done, total, current))
                    : PackBuilder.build(project, output, options, (done, total, current) ->
                        progress(done, total, current));
            System.out.println("{\"level\":\"info\",\"ok\":true,\"models\":" + result.models().size()
                    + ",\"outfits\":" + result.outfits() + ",\"packBytes\":" + result.bytes()
                    + ",\"cacheHits\":" + result.cacheHits()
                    + ",\"target\":\"" + target.client() + "\",\"itemDisplay\":\"" + (target.fixed()?"fixed":"none") + "\""
                    + ",\"elapsedMs\":" + result.elapsed().toMillis() + "}");
        } finally {
            try { Runtime.getRuntime().removeShutdownHook(shutdown); } catch (IllegalStateException ignored) {}
        }
        return 0;
    }

    private static void query(String command, Path project, PackBuilder.Options options,
                              String model, String clip, String node, double seconds) throws IOException {
        var result = map("level", "info", "ok", true, "target", options.target().client());
        if (command.equals("roles")) {
            result.putAll(lab.modelcore.pack.RolePreflight.scan(project,options,
                lab.modelcore.pack.TemplateConfig.load(project.resolve("templates.yml"))));
        } else if (command.equals("scan")) {
            result.put("models", PackBuilder.scan(project, options).stream().map(m ->
                map("id", m.tag(), "name", m.label(), "file", m.file(),
                    "backend", m.options().getOrDefault("backend", "ray"),
                    "nativeMotion", Boolean.TRUE.equals(m.options().get("native_motion")))).toList());
        } else {
            if (model.isBlank()) throw new IllegalArgumentException(command + " requires --model");
            result.put("model", model);
            if (command.equals("clips")) result.put("clips", PackBuilder.clips(project, options, model));
            else if (command.equals("diagnose")) {
                var budget=new Budget(options.timeout(),options.memoryBudget());
                try(var scope=budget.enter();var inputs=new Inputs(project,budget)) {
                    var entry=PackBuilder.scan(project,options).stream().filter(m->m.tag().equalsIgnoreCase(model))
                        .findFirst().orElseThrow(()->new IllegalArgumentException("Unknown model ID "+model));
                    var source=new ModelReader(inputs,inputs.local(inputs.root,entry.file()),entry.options());
                    result.putAll(source.diagnoseAnimations());
                }
            }
            else if (command.equals("nodes")) result.put("nodes", PackBuilder.nodes(project, options, model));
            else {
                if (node.isBlank()) throw new IllegalArgumentException("pose requires --node");
                var p = PackBuilder.pose(project, options, model, clip, node, seconds);
                result.putAll(map("clip", p.clip(), "node", p.node(), "locator", p.locator(),
                    "seconds", p.seconds(), "visible", p.visible(), "unit", "author_pixel",
                    "x", p.x(), "y", p.y(), "z", p.z(), "matrix", p.matrix()));
            }
        }
        System.out.println(Json.compact(result));
    }

    private static void progress(int done, int total, String current) {
        System.out.println("{\"level\":\"progress\",\"completed\":" + done + ",\"total\":" + total
                + ",\"model\":\"" + quote(current) + "\"}");
    }

    private static String value(String[] args, int index) {
        if (index >= args.length) throw new IllegalArgumentException("missing option value");
        return args[index];
    }
    private static String quote(String value) {
        var out=new StringBuilder(value.length()+16);
        for(char c:value.toCharArray()) {
            switch(c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if(c<0x20) out.append(String.format("\\u%04x",(int)c));
                    else out.append(c);
                }
            }
        }
        return out.toString();
    }
}

package lab.modelcore;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import lab.modelcore.RuntimeDiagnosis.Fact;
import lab.modelcore.api.NativeDisplay.Representation;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Presentation of admin-only visibility evidence. Never forwards raw platform diagnostics. */
final class DiagnosisCommand {
    private static final List<String> OPTIONS = List.of("details", "--clip", "--view");
    private static final List<String> VIEWS = List.of("parts", "frames", "ray");
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_.-]{1,128}");
    private static final Pattern ACTION = Pattern.compile("[\\p{L}\\p{M}\\p{N}_. -]{1,128}");
    private static final Pattern UUID = Pattern.compile("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}");
    private static final Pattern DIGEST = Pattern.compile("(?:catalog-)?([a-f0-9]{12})[a-f0-9]{0,52}");

    private DiagnosisCommand() {}

    record Options(String selector, String clip, Representation view, boolean details) {
        static Options parse(String[] args) {
            if (args.length < 3) throw new IllegalArgumentException();
            String selector = null, clip = null;
            Representation view = null;
            boolean details = false;
            for (int i = 3; i < args.length; ++i) {
                String value = args[i];
                switch (value.toLowerCase(Locale.ROOT)) {
                    case "details", "full" -> {
                        if (details) throw new IllegalArgumentException();
                        details = true;
                    }
                    case "--clip" -> {
                        if (clip != null || ++i == args.length) throw new IllegalArgumentException();
                        clip = args[i];
                        if ((clip.startsWith("\"") && !clip.endsWith("\"")) || clip.equals("\"")) {
                            var quoted = new StringBuilder(clip);
                            while (++i < args.length) {
                                quoted.append(' ').append(args[i]);
                                if (args[i].endsWith("\"")) break;
                            }
                            if (i == args.length) throw new IllegalArgumentException();
                            clip = quoted.toString();
                        }
                        if (clip.length() >= 2 && clip.startsWith("\"") && clip.endsWith("\""))
                            clip = clip.substring(1, clip.length() - 1);
                        if (clip.isBlank()) throw new IllegalArgumentException();
                    }
                    case "--view" -> {
                        if (view != null || ++i == args.length) throw new IllegalArgumentException();
                        view = Representation.valueOf(args[i].toUpperCase(Locale.ROOT));
                    }
                    default -> {
                        if (selector != null || !RuntimeDiagnosis.validSelector(value)) throw new IllegalArgumentException();
                        selector = value;
                    }
                }
            }
            if (view != null && selector == null) throw new IllegalArgumentException();
            return new Options(selector, clip, view, details);
        }
    }

    static boolean execute(Plugin plugin, ModelCoreRuntime runtime, CommandSender sender, String[] args) {
        if (RuntimeThreads.REGIONS) {
            message(runtime, sender, NamedTextColor.RED, "regions", Map.of());
            return true;
        }
        if(args.length>=2 && args[1].equalsIgnoreCase("cost") && (args.length==2 ||
                args[2].equalsIgnoreCase("start") || args[2].equalsIgnoreCase("top") || args[2].equalsIgnoreCase("clear"))) {
            try {
                var costs=runtime.costs();
                if(args.length>=3 && args[2].equalsIgnoreCase("start")) {
                    if(!runtime.modules().on(RuntimeModules.Key.WORLD)) throw new IllegalArgumentException();
                    costs.start(args.length==4?Integer.parseInt(args[3]):200);
                } else if(args.length>=3 && args[2].equalsIgnoreCase("clear")) costs.clear();
                var order=args.length==4 && args[2].equalsIgnoreCase("top")?
                    SceneCosts.Metric.valueOf(args[3].toUpperCase(Locale.ROOT)):SceneCosts.Metric.BYTES;
                for(var line:costs.report(order)) sender.sendMessage(Component.text(line,NamedTextColor.GRAY));
            } catch(IllegalArgumentException bad) {
                sender.sendMessage(Component.text("diagnose cost start [1..1200] | top "+List.of(SceneCosts.Metric.values())+" | clear",NamedTextColor.RED));
            }
            return true;
        }
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException usage) {
            message(runtime, sender, NamedTextColor.RED, "help", Map.of());
            return true;
        }
        try {
            var viewer = plugin.getServer().getPlayerExact(args[1]);
            if (viewer == null || !RuntimeThreads.connected(plugin, viewer)) {
                renderReason(runtime, sender, RuntimeDiagnosis.Blocker.OFFLINE);
                return true;
            }
            var evidence = runtime.diagnose(viewer, args[2], options.selector, options.clip, options.view);
            render(runtime, sender, evidence, options.details);
        } catch (RuntimeException | LinkageError unavailable) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Unable to read ModelCore diagnosis", unavailable);
            message(runtime, sender, NamedTextColor.RED, "failed", Map.of());
        }
        return true;
    }

    static List<String> choices(Plugin plugin, ModelCoreRuntime runtime, String[] args) {
        if (runtime == null || RuntimeThreads.REGIONS) return List.of();
        if (args.length == 2) return plugin.getServer().getOnlinePlayers().stream().map(Player::getName).toList();
        if (args.length == 3) return runtime.catalog().ids().stream().filter(DiagnosisCommand::safeId).toList();
        if (args.length > 3 && args[args.length - 2].equalsIgnoreCase("--clip"))
            return runtime.diagnosisClips(args[2]).stream().filter(clip -> safeAction(clip) && !clip.contains(" ")).toList();
        if (args.length > 3 && args[args.length - 2].equalsIgnoreCase("--view")) return VIEWS;
        var choices = new ArrayList<>(OPTIONS);
        // UUIDs are accepted as explicit selectors and never offered as completions.
        boolean hasSelector = false;
        for (int i = 3; i < args.length - 1; i++) {
            if (args[i].equalsIgnoreCase("--clip") || args[i].equalsIgnoreCase("--view")) i++;
            else if (RuntimeDiagnosis.validSelector(args[i])) hasSelector = true;
        }
        if (hasSelector) return choices;
        choices.remove("--view");
        choices.addAll(runtime.diagnosisIds(args[2]));
        return choices;
    }

    private static void render(ModelCoreRuntime runtime, CommandSender sender, RuntimeDiagnosis evidence, boolean details) {
        if (details) {
            var modules = evidence.modules();
            var pack = evidence.pack();
            var support = evidence.support();
            message(runtime, sender, NamedTextColor.AQUA, "title", Map.of("model", id(evidence.model())));
            line(runtime, sender, "model", Map.of("exists", fact(runtime, Fact.of(evidence.model() != null)),
                "backend", id(evidence.catalogBackend()), "world", fact(runtime, evidence.worldResource()), "actions", evidence.actions(),
                "action", action(evidence.action().name()), "found", fact(runtime, evidence.action().exists())));
            line(runtime, sender, "modules", Map.of("world", enabled(runtime, modules, RuntimeModules.Key.WORLD),
                "api", enabled(runtime, modules, RuntimeModules.Key.API), "provider", enabled(runtime, modules, RuntimeModules.Key.PROVIDER),
                "elements", enabled(runtime, modules, RuntimeModules.Key.ELEMENTS), "packets", enabled(runtime, modules, RuntimeModules.Key.PACKETS)));
            line(runtime, sender, "pack", Map.of("source", label(runtime, "source", pack.source()), "expected", version(pack.expected()),
                "deployed", version(pack.deployed()), "state", name(pack.state()), "loaded", fact(runtime, pack.loaded())));
            line(runtime, sender, "support", Map.of("status", support.status(), "backend", action(support.backend())));
            if (evidence.instance() != null) renderInstance(runtime, sender, evidence.instance(), evidence.view());
            else line(runtime, sender, evidence.instanceRequested() ? "missing-instance" : "no-instance", Map.of());
            line(runtime, sender, "client", Map.of());
        }
        renderReason(runtime, sender, evidence.blocker());
    }

    private static void renderInstance(ModelCoreRuntime runtime, CommandSender sender, RuntimeDiagnosis.Instance display,
                                       RuntimeDiagnosis.View view) {
        line(runtime, sender, "instance", Map.of("model", id(display.physicalModel()), "backend", id(display.backend()),
            "action", action(display.action()), "scope", label(runtime, "scope", display.scope()), "transport", name(display.transport()),
            "preferred", name(display.preferred()), "representation", display.representation() == null
                ? runtime.message("diagnosis.single-item") : name(display.representation()),
            "fallback", label(runtime, "fallback", display.fallback()), "support", display.support().status()));
        line(runtime, sender, "observed", Map.of("world", fact(runtime, display.sameWorld()),
            "loaded", fact(runtime, display.chunkLoaded()), "sent", fact(runtime, display.chunkSent()),
            "delivered", fact(runtime, display.delivered()), "isolation", label(runtime, "isolation", display.isolation())));
        line(runtime, sender, "inferred", Map.of("tracking", fact(runtime, display.tracking()), "permission", fact(runtime, display.permission())));
        if (view.requested() != null) line(runtime, sender, "view", Map.of("view", view.requested(), "available", fact(runtime, view.available())));
    }

    private static void renderReason(ModelCoreRuntime runtime, CommandSender sender, RuntimeDiagnosis.Blocker blocker) {
        String key = key(blocker);
        message(runtime, sender, NamedTextColor.YELLOW, "blocker", Map.of("reason", runtime.message("diagnosis.reason." + key)));
        message(runtime, sender, NamedTextColor.GREEN, "next", Map.of("step", runtime.message("diagnosis.step." + key)));
    }

    private static void line(ModelCoreRuntime runtime, CommandSender sender, String key, Map<String, ?> args) {
        message(runtime, sender, NamedTextColor.GRAY, key, args);
    }

    private static void message(ModelCoreRuntime runtime, CommandSender sender, NamedTextColor color, String key, Map<String, ?> args) {
        sender.sendMessage(Component.text(runtime.message("diagnosis." + key, args), color));
    }

    private static String key(Enum<?> value) { return value.name().toLowerCase(Locale.ROOT).replace('_', '-'); }
    private static String label(ModelCoreRuntime runtime, String key, Enum<?> value) {
        return value == null ? "—" : runtime.message("diagnosis." + key + "." + key(value));
    }
    private static String enabled(ModelCoreRuntime runtime, RuntimeModules flags, RuntimeModules.Key key) {
        return fact(runtime, Fact.of(flags.on(key)));
    }
    private static String fact(ModelCoreRuntime runtime, Fact fact) { return label(runtime, "fact", fact); }
    private static String name(Enum<?> value) { return value == null ? "—" : value.name(); }
    private static boolean safeId(String value) { return value != null && ID.matcher(value).matches() && !UUID.matcher(value).find(); }
    private static boolean safeAction(String value) { return value != null && ACTION.matcher(value).matches() && !UUID.matcher(value).find(); }
    static String id(String value) { return safeId(value) ? value : "—"; }
    static String action(String value) { return safeAction(value) ? value : "—"; }
    private static String version(String value) {
        var digest = DIGEST.matcher(Objects.requireNonNullElse(value, ""));
        return digest.matches() ? digest.group(1) : "—";
    }
}

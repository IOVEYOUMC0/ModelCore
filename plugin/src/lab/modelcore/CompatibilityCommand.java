package lab.modelcore;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import lab.modelcore.CompatibilityTrials.Failure;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Only the invited Player connection can start or confirm a private compatibility trial. */
final class CompatibilityCommand {
    private CompatibilityCommand() {}

    static boolean offer(ModelCoreRuntime runtime, CommandSender sender, String[] args) {
        if (args.length < 3) return send(runtime, sender, "help", NamedTextColor.AQUA);
        if (RuntimeThreads.REGIONS) return reject(runtime, sender, Failure.UNAVAILABLE);
        var viewer = runtime.plugin().getServer().getPlayerExact(args[1]);
        if (viewer == null) return reject(runtime, sender, Failure.PLAYER);
        try {
            var invite = runtime.compatibility().offer(sender, viewer, args[2], action(args, 3));
            viewer.sendMessage(Component.text(runtime.message("compat.invitation", fields(invite.model(), invite.action())), NamedTextColor.AQUA));
            button(runtime, viewer, "accept", invite.token());
            return send(runtime, sender, "offered", NamedTextColor.GREEN);
        } catch (CompatibilityTrials.Rejected refused) {
            return reject(runtime, sender, refused.failure);
        } catch (RuntimeException | LinkageError unavailable) {
            return send(runtime, sender, "failed", NamedTextColor.RED);
        }
    }

    static boolean execute(ModelCoreRuntime runtime, CommandSender sender, String[] args) {
        if (!(sender instanceof Player viewer)) return reject(runtime, sender, Failure.PLAYER);
        if (RuntimeThreads.REGIONS) return reject(runtime, sender, Failure.UNAVAILABLE);
        if (args.length == 0) return send(runtime, viewer, "player-help", NamedTextColor.AQUA);
        var trials = runtime.compatibility();
        try {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "reset" -> {
                    if (args.length != 1) break;
                    trials.reset(viewer);
                    return send(runtime, viewer, "reset", NamedTextColor.GREEN);
                }
                case "accept" -> {
                    if (args.length != 2) break;
                    var started = trials.accept(viewer, UUID.fromString(args[1]));
                    viewer.sendMessage(Component.text(runtime.message("compat.started", fields(started.model(), started.action())), NamedTextColor.AQUA));
                    button(runtime, viewer, "confirm", started.token());
                    return true;
                }
                case "confirm" -> {
                    if (args.length != 2) break;
                    trials.confirm(viewer, UUID.fromString(args[1]));
                    return send(runtime, viewer, "confirmed", NamedTextColor.GREEN);
                }
                case "show" -> {
                    if (args.length < 2) break;
                    var started = trials.show(viewer, args[1], action(args, 2));
                    viewer.sendMessage(Component.text(runtime.message("compat.showing", fields(started.model(), started.action())), NamedTextColor.AQUA));
                    return true;
                }
                default -> { }
            }
        } catch (CompatibilityTrials.Rejected refused) {
            return reject(runtime, viewer, refused.failure);
        } catch (IllegalArgumentException invalid) {
            return reject(runtime, viewer, Failure.STALE);
        } catch (RuntimeException | LinkageError unavailable) {
            return send(runtime, viewer, "failed", NamedTextColor.RED);
        }
        return send(runtime, viewer, "player-help", NamedTextColor.AQUA);
    }

    static List<String> choices(ModelCoreRuntime runtime, String[] args) {
        if (args.length <= 3) return DiagnosisCommand.choices(runtime.plugin(), runtime, args);
        return args.length == 4 ? runtime.diagnosisClips(args[2]).stream().filter(clip -> DiagnosisCommand.action(clip).equals(clip)).toList() : List.of();
    }

    private static String action(String[] args, int from) {
        return args.length == from ? null : String.join(" ", java.util.Arrays.copyOfRange(args, from, args.length));
    }

    private static Map<String, ?> fields(String model, String action) {
        return Map.of("model", DiagnosisCommand.id(model), "action", DiagnosisCommand.action(action));
    }

    private static void button(ModelCoreRuntime runtime, Player viewer, String verb, UUID token) {
        viewer.sendMessage(Component.text(runtime.message("compat." + verb), NamedTextColor.GREEN)
            .clickEvent(ClickEvent.runCommand("/modelcore compat " + verb + " " + token)));
    }

    private static boolean reject(ModelCoreRuntime runtime, CommandSender sender, Failure failure) {
        return send(runtime, sender, "failure." + failure.name().toLowerCase(Locale.ROOT).replace('_', '-'), NamedTextColor.RED);
    }

    private static boolean send(ModelCoreRuntime runtime, CommandSender sender, String key, NamedTextColor color) {
        sender.sendMessage(Component.text(runtime.message("compat." + key), color));
        return true;
    }
}

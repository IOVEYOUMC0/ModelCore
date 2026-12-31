package lab.modelcore;

import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;

/** The pack group is an allow-list over the existing build worker and permission checks.
 * No file names, paths or arbitrary admin verbs can be dispatched through it. */
final class PackCommand {
    private static final List<String> ACTIONS=List.of("scan","check","build","import","clips","nodes","pose");
    private final AdminCommand admin;

    PackCommand(AdminCommand admin) { this.admin=admin; }

    static boolean source(String action) {
        return action.equals("convert") || !action.equals("build") && ACTIONS.contains(action);
    }

    private static String[] translate(String[] args) {
        if(args.length==0 || !ACTIONS.contains(args[0].toLowerCase(Locale.ROOT))) return null;
        if(!args[0].equalsIgnoreCase("build")) return args;
        var command=args.clone();
        command[0]="convert";
        return command;
    }

    boolean execute(CommandSender sender,String[] args) {
        if(!sender.hasPermission(ModelCorePermissions.RELOAD)) return admin.deny(sender);
        var command=translate(args);
        if(command==null || !AdminCommand.validSource(command)) return help(sender);
        return admin.execute(sender,command);
    }

    boolean help(CommandSender sender) {
        if(!sender.hasPermission(ModelCorePermissions.RELOAD)) return admin.deny(sender);
        for(String line:ACTIONS)
            sender.sendMessage(Component.text(admin.message("pack."+line),NamedTextColor.AQUA));
        return true;
    }

    List<String> complete(CommandSender sender,String[] args) {
        if(!sender.hasPermission(ModelCorePermissions.RELOAD)) return List.of();
        if(args.length==0) return ACTIONS;
        if(args.length==1) {
            String prefix=args[0].toLowerCase(Locale.ROOT);
            return ACTIONS.stream().filter(key->key.startsWith(prefix)).toList();
        }
        var command=translate(args);
        return command==null?List.of():admin.complete(sender,command);
    }
}

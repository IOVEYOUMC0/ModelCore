package lab.modelcore;

import java.util.List;
import java.util.Set;
import java.lang.reflect.Proxy;
import org.bukkit.command.CommandSender;

/** Permission-aware root completion and grouped help without a running server. */
public final class CommandRouterTest {
    private static int checks;

    public static void main(String[] args) {
        Set<String> visitorPermissions = Set.of(ModelCorePermissions.PREVIEW);
        List<String> root = ModelCoreCommand.rootNames(visitorPermissions::contains);
        check(root.equals(List.of("preview", "catalog", "help")), "visitor command groups");
        check(ModelCoreCommand.rootNames(visitorPermissions::contains, false).equals(List.of("catalog", "help")),
            "world-only catalog remains available without GUI completion");
        check(!root.contains("dialog") && !root.contains("reload"), "legacy commands hidden");
        check(!ModelCoreCommand.rootNames(permission -> false).contains("catalog"), "catalog requires preview");
        check(!root.contains("world") && !root.contains("reload") && !root.contains("convert"),
            "restricted commands hidden");
        List<String> adminOnly = ModelCoreCommand.rootNames(Set.of(ModelCorePermissions.RELOAD)::contains);
        check(adminOnly.equals(List.of("admin", "help")), "admin does not need preview permission");

        Set<String> staffPermissions = Set.of(ModelCorePermissions.PREVIEW, ModelCorePermissions.WORLD,
            ModelCorePermissions.WORLD_CLEAR_ALL, ModelCorePermissions.RELOAD, ModelCorePermissions.ITEM);
        List<String> all = ModelCoreCommand.rootNames(staffPermissions::contains);
        check(all.equals(List.of("preview", "catalog", "item", "world", "admin", "help")), "all command groups visible");
        check(all.indexOf("world") < all.indexOf("admin"),
            "stable grouped order");
        checkOldSyntaxIsRejected();
        System.out.println("Command router: " + checks + " checks");
    }

    private static void checkOldSyntaxIsRejected() {
        int[] messages = {0};
        CommandSender sender = (CommandSender) Proxy.newProxyInstance(
            CommandRouterTest.class.getClassLoader(), new Class<?>[]{CommandSender.class}, (proxy, method, args) -> {
                if (method.getName().equals("sendMessage")) messages[0]++;
                if (method.getReturnType() == boolean.class) return false;
                if (method.getReturnType() == int.class) return 0;
                return null;
            });
        ModelCoreCommand router = new ModelCoreCommand(null, null, null, null);
        check(router.execute(sender, new String[]{"menu"}), "old preview command is handled");
        check(router.execute(sender, new String[]{"reload"}), "old admin command is handled");
        check(router.execute(sender, new String[]{"world", "post_fox"}), "old world layout is handled");
        check(router.execute(sender, new String[]{"world"}), "world without an action prints usage");
        check(messages[0] == 4, "old and incomplete commands never reach a module");
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        ++checks;
    }
}

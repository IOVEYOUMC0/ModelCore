package lab.modelcore;

import java.util.List;
import java.util.Set;

/** Permission-aware root completion and grouped help without a running server. */
public final class CommandRouterTest {
    private static int checks;

    public static void main(String[] args) {
        Set<String> visitorPermissions = Set.of(ModelCorePermissions.PREVIEW);
        List<String> root = ModelCoreCommand.rootNames(visitorPermissions::contains);
        check(root.contains("dialog") && root.contains("camera") && root.contains("help"), "public commands");
        check(root.contains("info") && PreviewCommand.MODES.contains("info"), "model info and completion");
        check(!ModelCoreCommand.rootNames(permission -> false).contains("info"), "info requires preview");
        check(!root.contains("world") && !root.contains("reload") && !root.contains("convert"),
            "restricted commands hidden");
        List<String> adminOnly = ModelCoreCommand.rootNames(Set.of(ModelCorePermissions.RELOAD)::contains);
        check(adminOnly.equals(List.of("reload", "convert", "help")), "admin does not need preview permission");

        Set<String> staffPermissions = Set.of(ModelCorePermissions.PREVIEW, ModelCorePermissions.WORLD,
            ModelCorePermissions.WORLD_CLEAR_ALL, ModelCorePermissions.RELOAD);
        List<String> all = ModelCoreCommand.rootNames(staffPermissions::contains);
        check(all.contains("world") && all.contains("reload") && all.contains("convert"), "admin commands visible");
        check(all.indexOf("world") < all.indexOf("list") && all.indexOf("list") < all.indexOf("reload"),
            "stable grouped order");
        System.out.println("Command router: " + checks + " checks");
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        ++checks;
    }
}

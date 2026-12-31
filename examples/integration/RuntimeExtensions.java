package example;

import java.util.*;
import lab.modelcore.api.*;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/** Run on Paper's main thread. The rotor and the lamp strip use independent example packs. */
public final class RuntimeExtensions implements AutoCloseable {
    /** Load examples/native-light first. Keep the handle and call remove() when the display is no longer needed. */
    public static WorldDisplay lamps(Plugin owner, Location at) {
        var api = owner.getServer().getServicesManager().load(ModelCoreService.class);
        if (api == null || !api.features().contains(ModelCoreService.Feature.MODEL_DISPLAY)
                || !api.details("demo_lamps").map(d -> d.capabilities().contains("emissive_faces")).orElse(false)) {
            throw new IllegalStateException("Enable the world display API and deploy the Native lamp pack");
        }
        return api.place(owner, at, "demo_lamps", DisplayAnimation.standard(0), 1.4f);
    }

    public static ModelCoreService service(Plugin owner) {
        var api = owner.getServer().getServicesManager().load(ModelCoreService.class);
        if (api == null || !api.features().containsAll(EnumSet.of(
                ModelCoreService.Feature.MODEL_DISPLAY, ModelCoreService.Feature.BONE_POINTS, ModelCoreService.Feature.CHANNEL_MASKS,
                ModelCoreService.Feature.BONE_SPRINGS, ModelCoreService.Feature.DYNAMIC_ATTACHMENTS,
                ModelCoreService.Feature.VIEWER_APPEARANCE))) {
            throw new IllegalStateException("Enable the ModelCore API 2 revision 3 Native packet features first");
        }
        var support = api.runtimeSupport("demo_rotor", ModelDisplay.Renderer.NATIVE,
            ModelCoreService.Feature.DYNAMIC_ATTACHMENTS);
        if (!support.supported()) throw new IllegalStateException(support.status() + " " + support.detail());
        return api;
    }

    /** No display or logical event. The caller owns the root and output arrays. */
    public static void sample(ModelCoreService api, double phase, double[] root, double[] out) {
        var cursor = api.nativeSampler("demo_rotor").orElseThrow().bones();
        cursor.sample(0, phase, root);
        cursor.point("tip").matrix(BonePoint.Space.WORLD, out, 0);
    }

    private final Plugin owner;
    private final NativeDisplay rotor;
    private final BonePoint tip;
    private final BoneSpring spring;
    private final ModelAttachment badge;

    public RuntimeExtensions(Plugin owner, Location at, ItemStack stack) {
        this.owner = owner;
        rotor = service(owner).placeNative(owner, at, "demo_rotor", DisplayAnimation.looping(0), 1);
        try {
            tip = rotor.point("tip");
            spring = rotor.springs().values().stream().findFirst().orElseGet(
                () -> rotor.spring("tab", BoneSpring.Settings.defaults()));
            spring.drive(new BoneSpring.Axes(0, 0, 10));
            badge = rotor.attachItem("badge", "tip", stack, ModelAttachment.Placement.IDENTITY);
            tilt(true);
        } catch (RuntimeException | Error failure) {
            rotor.remove();
            throw failure;
        }
    }

    /** For example, call tilt(false) four ticks into the initial ten-tick fade. */
    public void tilt(boolean up) {
        var track = new AnimationController.Track("tilt", up ? "lift" : "lower",
            AnimationController.Loop.HOLD, AnimationController.Blend.OVERRIDE, 10, "", 1, 1, .5, false);
        rotor.controller().play(track, AnimationController.Replay.RESTART,
            List.of(AnimationController.Channels.rotation("hinge", false)));
        spring.drive(new BoneSpring.Axes(0, 0, up ? 10 : -6));
    }

    public void readWorld(double[] out) { tip.matrix(BonePoint.Space.WORLD, out, 0); }

    /** Keep the returned handle across ticks. Closing it only changes A's view. */
    public ViewerAppearance.Handle showLift(Player a) {
        return rotor.appearance(owner, a, 10, ViewerAppearance.action("lift"));
    }

    /** Supply an independent Native packet display from this plugin and world.
     * Closing the slot detaches BORROW and removes TRANSFER. The child's clock
     * and any synchronization binding remain independent of the parent's. */
    public ModelAttachment mount(NativeDisplay child, ModelAttachment.Ownership ownership) {
        var local = new ModelAttachment.Placement(0, .25, 0, new BoneOverride.Rotation(0, 0, 0, 1),
            .5, true, true);
        return rotor.attachModel("detail", "tip", child, ownership, local);
    }

    public void driveTab(double localDegrees) {
        spring.drive(new BoneSpring.Axes(0, 0, localDegrees));
    }

    public void resetTab() { spring.reset(); }

    /** B keeps a hidden badge until its handle closes. A temporarily sees an alternate action. */
    public void compare(Player a, Player b, Runnable inspect) {
        try (var hideB = hideBadge(b)) {
            try (var showA = showLift(a)) {
                if (badge.status(a) == ModelAttachment.Status.VISIBLE &&
                    badge.status(b) == ModelAttachment.Status.HIDDEN) inspect.run();
            } // A now uses the current base pose. B is still hidden.
        }
    }

    /** Keep this handle for as long as B should see the difference, across multiple ticks. */
    public ViewerAppearance.Handle hideBadge(Player b) {
        return rotor.appearance(owner, b, 10, ViewerAppearance.attachment("badge", false));
    }

    /** Pure ModelCore API, even for the optional furniture integration. */
    public static boolean setHostedTilt(ModelCoreService api, UUID host, String element) {
        if (!api.features().contains(ModelCoreService.Feature.HOSTED_MODELS)) return false;
        var model = api.hostedModels(host).get(element); // "blueprint" or "rotor" in this pack
        if (model == null || !model.modelId().equals("demo_rotor")) return false;
        model.controller().play(AnimationController.Track.loop("accent", "lift"));
        return true;
    }

    @Override public void close() { rotor.remove(); } // Also closes owned slots, springs and layers.
}

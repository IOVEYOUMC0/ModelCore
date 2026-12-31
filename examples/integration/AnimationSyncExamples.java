package example;

import lab.modelcore.api.AnimationDriver;
import lab.modelcore.api.AnimationSync;
import lab.modelcore.api.Binding;
import lab.modelcore.api.BindingRequest;
import java.util.List;
import lab.modelcore.api.Drivers;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.ModelCoreService;
import lab.modelcore.api.NativeDisplay;
import lab.modelcore.api.Rebind;
import lab.modelcore.api.SyncBinding;
import lab.modelcore.api.SyncGroup;
import org.bukkit.Location;
import org.bukkit.plugin.Plugin;

/**
 * Small public-API examples. All methods run on the Paper main thread.
 * The caller owns the displays and closes them after the synchronization group.
 */
public final class AnimationSyncExamples {
    private AnimationSyncExamples() {}

    /**
     * The self-contained examples/sync project. Keep this object between inputs.
     * Call close() from the owner's onDisable or when its scene ends. No per-display
     * scheduler is needed. Each method runs on the Paper primary thread.
     */
    public static final class Dials implements AutoCloseable {
        private final Plugin owner;
        private final ModelCoreService api;
        private final AnimationSync sync;
        private final String id;
        private final java.util.ArrayList<NativeDisplay> displays = new java.util.ArrayList<>();
        private SyncGroup group;
        private SyncBinding second;
        private boolean closed;

        public Dials(Plugin owner, String id, Location a, Location b) {
            this.owner = owner;
            this.id = id;
            api = owner.getServer().getServicesManager().load(ModelCoreService.class);
            if (api == null || !api.features().contains(ModelCoreService.Feature.ANIMATION_SYNC))
                throw new IllegalStateException("No ModelCore animation sync service");
            sync = api.animationSync().orElseThrow();
            try {
                group = sync.create(owner, id, Drivers.timeCyclesPerSecond(1));
                var bindings = group.bindAll(List.of(
                    request(a, Binding.loop("spin2")),
                    request(b, Binding.loop("spin3").ratio(-.5))));
                second = bindings.get(1);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private BindingRequest request(Location at, Binding mapping) {
            var display = api.placeNative(owner, at, "dial", DisplayAnimation.looping(0), 1);
            displays.add(display);
            var plan = sync.inspect(display, mapping, NativeDisplay.Representation.PARTS);
            if (!plan.supported()) throw new IllegalArgumentException(plan.reason());
            return new BindingRequest(display, mapping);
        }

        public SyncBinding join(Location c) {
            if (closed || displays.size() != 2) throw new IllegalStateException("Expected the first two dials");
            try {
                var late = request(c, Binding.loop("spin5").ratio(1.5).offsetCycles(.25));
                return group.bind(late.display(), late.binding());
            } catch (RuntimeException | Error failure) {
                if (displays.size() == 3) displays.removeLast().close();
                throw failure;
            }
        }

        public SyncGroup group() { return group; }
        public NativeDisplay display(int index) { return displays.get(index); }
        public void changeRatio() { second.setRatio(-.25, Rebind.KEEP_POSE); }
        public void removeFirst() { displays.getFirst().remove(); }

        /** After C has joined, use the two surviving displays with non-looping actions. */
        public void manualProgress() {
            if (closed || displays.size() != 3 || displays.getFirst().isAlive())
                throw new IllegalStateException("Join C and remove A first");
            group.close(); // Park both displays at their exact previous phases.
            group = sync.create(owner, id, Drivers.progress());
            try {
                group.bindAll(List.of(
                    new BindingRequest(displays.get(1), Binding.progress("sweep2")),
                    new BindingRequest(displays.get(2), Binding.progress("sweep3"))));
            } catch (RuntimeException | Error failure) {
                group.close();
                throw failure;
            }
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            if (group != null) group.close();
            displays.forEach(NativeDisplay::close);
        }
    }

    /** Independent caller-owned display. Supply signed cumulative distance in blocks. */
    public static SyncGroup distance(Plugin owner, ModelCoreService service, NativeDisplay dial) {
        var group = service.animationSync().orElseThrow().create(owner, "travel", Drivers.distance(4));
        try {
            group.bind(dial, Binding.loop("spin2"));
            group.setDistance(-1); // -0.25 cycles. Future calls can go in either direction.
            return group;
        } catch (RuntimeException | Error failure) {
            group.close();
            throw failure;
        }
    }

    /** Set group.setData(Map.of("input", value)) from the owner thread. */
    public static SyncGroup custom(Plugin owner, ModelCoreService service, NativeDisplay dial) {
        var driver = Drivers.custom(input -> input.data().getOrDefault("input", 0.0) / 360.0);
        var group = service.animationSync().orElseThrow().create(owner, "angle", driver);
        try {
            group.bind(dial, Binding.loop("spin2"));
            return group;
        } catch (RuntimeException | Error failure) {
            group.close();
            throw failure;
        }
    }

    // Existing catalog examples. Retain the display handles via bindings() before closing the group.
    public static SyncGroup time(Plugin owner, ModelCoreService service, String modelId,
                                 int clip, Location firstAt, Location secondAt) {
        AnimationSync sync = service.animationSync().orElseThrow();
        var animation = DisplayAnimation.looping(clip);
        var created = new java.util.ArrayList<NativeDisplay>();
        SyncGroup group = null;
        try {
            NativeDisplay first = service.placeNative(owner, firstAt, modelId, animation, 1);
            created.add(first);
            NativeDisplay second = service.placeNative(owner, secondAt, modelId, animation, 1);
            created.add(second);
            group = sync.create(owner, "turntable-demo", Drivers.timeCyclesPerSecond(1));
            // The bundled brass_skiff pages expose idle, cruise and bank.
            group.bind(first, Binding.loop("cruise").ratio(1));
            group.bind(second, Binding.loop("cruise").ratio(-.5).offsetCycles(.25));
            group.setRate(.5);
            group.pause();
            group.resume();
            NativeDisplay late = service.placeNative(owner, firstAt.clone().add(2, 0, 0), modelId, animation, 1);
            created.add(late);
            group.bind(late, Binding.loop("cruise").ratio(1));
            return group;
        } catch (RuntimeException | Error failure) {
            if (group != null) group.close();
            created.forEach(NativeDisplay::close);
            throw failure;
        }
    }

    public static SyncGroup manualProgress(Plugin owner, ModelCoreService service, String modelId,
                                           int clip, Location firstAt, Location secondAt) {
        AnimationSync sync = service.animationSync().orElseThrow();
        var animation = DisplayAnimation.looping(clip);
        var created = new java.util.ArrayList<NativeDisplay>();
        SyncGroup group = null;
        try {
            NativeDisplay first = service.placeNative(owner, firstAt, modelId, animation, 1);
            created.add(first);
            NativeDisplay second = service.placeNative(owner, secondAt, modelId, animation, 1);
            created.add(second);
            group = sync.create(owner, "progress-demo", Drivers.progress());
            // The bundled tide_coffer pages expose the bounded open action.
            group.bind(first, Binding.progress("open"));
            group.bind(second, Binding.progress("open").ratio(1));
            group.driver().setProgress(.3);
            group.driver().setProgress(1);
            group.driver().setProgress(.4);
            return group;
        } catch (RuntimeException | Error failure) {
            if (group != null) group.close();
            created.forEach(NativeDisplay::close);
            throw failure;
        }
    }

    public static SyncGroup distanceOrCustom(Plugin owner, ModelCoreService service, String modelId,
                                             int clip, Location at, double distance) {
        AnimationSync sync = service.animationSync().orElseThrow();
        var created = new java.util.ArrayList<NativeDisplay>();
        SyncGroup group = null;
        try {
            NativeDisplay display = service.placeNative(owner, at, modelId, DisplayAnimation.looping(clip), 1);
            created.add(display);
            AnimationDriver driver = Drivers.distance(4);
            group = sync.create(owner, "distance-demo", driver);
            // The bundled post_fox pages expose idle, walk and sniff.
            SyncBinding binding = group.bind(display, Binding.loop("walk"));
            driver.setDistance(distance, 4);
            binding.setRatio(-.5, Rebind.KEEP_POSE);
            return group;
        } catch (RuntimeException | Error failure) {
            if (group != null) group.close();
            created.forEach(NativeDisplay::close);
            throw failure;
        }
    }
}

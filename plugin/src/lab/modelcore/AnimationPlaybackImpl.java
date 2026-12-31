package lab.modelcore;

import lab.modelcore.api.AnimationInfo;
import lab.modelcore.api.AnimationPlayback;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.ModelInfo;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;

final class AnimationPlaybackImpl implements AnimationPlayback {
    private final Catalog.Model source;
    private final ModelInfo model;
    private final AnimationInfo animation;
    private final DisplayAnimation state;
    private final World world;
    private final long startedAt;

    private final java.util.function.BooleanSupplier valid;

    AnimationPlaybackImpl(Catalog.Model source, ModelInfo model, DisplayAnimation state, World world,
                          java.util.function.BooleanSupplier valid) {
        this(source, model, state, world, valid, world.getGameTime());
    }

    AnimationPlaybackImpl(Catalog.Model source, ModelInfo model, DisplayAnimation state, World world,
                          java.util.function.BooleanSupplier valid, long start) {
        this.valid = valid;
        this.source = source;
        this.model = model;
        animation = ApiBridge.animationInfo(source, state.animation());
        this.state = state;
        this.world = world;
        startedAt = start;
    }

    /**
     * Rebase the server-side clock without rebuilding the carrier item.
     *
     * <p>This is used after a same-world teleport. The client-side carrier already
     * contains the correct clock and sending it again would create a needless
     * entity-metadata packet. A cross-world move still needs the normal carrier
     * rebuild because game time belongs to the destination world.
     */
    AnimationPlaybackImpl rebase(World nextWorld, long start) {
        if (nextWorld == world && start == startedAt) return this;
        return new AnimationPlaybackImpl(source, model, state, nextWorld, valid, start);
    }

    @Override public ModelInfo model() {
        return model;
    }

    @Override public AnimationInfo animation() {
        return animation;
    }

    @Override public DisplayAnimation state() {
        return state;
    }

    @Override public long startedAt() {
        return startedAt;
    }

    private void check() {
        ExternalDisplays.requireMain();
        if (!valid.getAsBoolean() || org.bukkit.Bukkit.getWorld(world.getUID()) != world)
            throw new IllegalStateException("Playback retired or world unloaded");
    }

    private PlaybackMath.State snapshot() {
        check();
        return PlaybackMath.at(animation, state, startedAt, world.getGameTime());
    }

    @Override public double elapsedSeconds() {
        double elapsed = totalElapsedSeconds();
        return state.speed() == DisplayAnimation.Speed.PAUSED ? elapsed : elapsed % 1200;
    }

    @Override public double totalElapsedSeconds() {
        return snapshot().elapsedSeconds();
    }

    @Override public double progress() {
        check();
        return PlaybackMath.progress(animation,state,startedAt,world.getGameTime());
    }

    @Override public double durationSeconds() {
        return animation.seconds();
    }

    @Override public boolean finished() {
        return snapshot().finished();
    }

    @Override public ItemStack itemStack() {
        return itemStack(WorldPreview::item);
    }

    ItemStack itemStack(java.util.function.BiFunction<Catalog.Model,WorldTag,ItemStack> items) {
        return items.apply(source, WorldTag.decode(carrier().rgb()));
    }

    @Override public long nextUpdateTick() { return carrier().nextUpdateTick(); }

    @Override public lab.modelcore.api.CarrierData carrier() {
        check();
        var wire = PlaybackMath.carrier(animation, state, startedAt, world.getGameTime());
        return new lab.modelcore.api.CarrierData(model.itemModel(), wire.tag().encode(), wire.next());
    }
}

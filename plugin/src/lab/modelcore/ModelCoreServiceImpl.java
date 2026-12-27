package lab.modelcore;

import java.util.*;
import lab.modelcore.PreviewViews.Target;
import lab.modelcore.PreviewViews.View;
import lab.modelcore.api.*;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

final class ModelCoreServiceImpl implements ModelCoreService {
    record Snapshot(ArtifactStore.Build build, PreviewSessions sessions, ExternalDisplays displays,
                    PackPublisher packs, List<ModelInfo> models) {
        int index(String id) { return build.catalog().find(Objects.requireNonNull(id).strip()); }
        int nativeIndex(String id) {
            int index=index(id);
            if(index<0) return -1;
            String key=models.get(index).id();
            var details=build.details().get(key);
            return details!=null && details.capabilities().contains("native_variant")?index(key+".native"):index;
        }
        Catalog.Model find(String id) {
            int index = index(id);
            if (index < 0) throw new IllegalArgumentException("unknown ModelCore model: " + id);
            return build.catalog().get(index);
        }
    }

    private volatile Snapshot active;

    ModelCoreServiceImpl(Catalog catalog, PreviewSessions sessions, ExternalDisplays displays) {
        this(ArtifactStore.Build.local(catalog), sessions, displays, null);
    }

    ModelCoreServiceImpl(ArtifactStore.Build build, PreviewSessions sessions, ExternalDisplays displays, PackPublisher packs) {
        publish(snapshot(build, sessions, displays, packs));
    }

    static Snapshot snapshot(ArtifactStore.Build build, PreviewSessions sessions, ExternalDisplays displays, PackPublisher packs) {
        Catalog catalog = build.catalog();
        return new Snapshot(build, sessions, displays, packs, java.util.stream.IntStream.range(0, catalog.size())
            .mapToObj(index -> ApiBridge.info(catalog.get(index))).toList());
    }

    void publish(Snapshot next) { active = next; }
    void close() { active = null; }
    Snapshot current() {
        Snapshot snapshot = active;
        if (snapshot == null) throw new IllegalStateException("ModelCore is disabled");
        return snapshot;
    }

    @Override public int apiVersion() { return API_VERSION; }
    @Override public List<ModelInfo> models() { return current().models(); }

    @Override public List<ModelInfo> modelsWith(String capability) {
        Objects.requireNonNull(capability);
        var s=current();
        return s.models().stream().filter(m->{
            var details=s.build().details().get(m.id());
            return details!=null && details.capabilities().contains(capability);
        }).toList();
    }
    @Override public Optional<ModelImage> image(String id) {
        var s=current();
        int index=s.index(id);
        if(index<0) return Optional.empty();
        var model=s.models().get(index);
        var details=s.build().details().get(model.id());
        if(details!=null && !details.capabilities().contains("text_image")) return Optional.empty();
        return Optional.of(new ModelImage(model));
    }
    @Override public Optional<ModelInfo> modelForBackend(String id,String backend) {
        var s=current();
        int index="native".equals(backend)?s.nativeIndex(id):s.index(id);
        if(index<0) return Optional.empty();
        var model=s.models().get(index);
        var details=s.build().details().get(model.id());
        return details!=null && details.backend().equals(backend)?Optional.of(model):Optional.empty();
    }
    @Override public Optional<NativeMotionInfo> nativeMotion(String id) {
        var s=current();
        int index=s.nativeIndex(id);
        if(index<0) return Optional.empty();
        var rig=s.build().rigs().get(s.models().get(index).id());
        return rig==null?Optional.empty():Optional.of(s.displays().nativeDisplays.info(rig));
    }
    @Override public Optional<NativeSampler> nativeSampler(String id) {
        var s=current();
        int index=s.nativeIndex(id);
        if(index<0) return Optional.empty();
        String key=s.models().get(index).id();
        var rig=s.build().rigs().get(key);
        if(rig==null) return Optional.empty();
        String version=s.build().rigVersions().get(key);
        String context=s.build().module()!=null && lab.modelcore.pack.PackTarget.parse(s.build().module().client()).fixed()?"fixed":"none";
        var parts=java.util.stream.IntStream.range(0,rig.groups()).mapToObj(i->
            new NativeSampler.Part("modelcore:"+lab.modelcore.compiler.NativeRig.path(key,i),rig.cubes(i))).toList();
        return Optional.of(new NativeSampler() {
            public String version() { return version; }
            public String itemDisplayContext() { return context; }
            public List<Part> parts() { return parts; }
            public boolean changes(int clip,int part) { return rig.changes(clip,part); }
            public void sample(int clip,int part,double phase,float[] dst) {
                if(dst.length<10) throw new IllegalArgumentException("Native sample needs ten floats");
                rig.pose(clip,part,phase,dst);
            }
        });
    }
    @Override public ModelDisplay attach(Plugin owner, org.bukkit.entity.Entity source, String id,
                                         ModelDisplay.Renderer renderer, DisplayAnimation animation,
                                         float scale, EntityAttachment attachment) {
        ExternalDisplays.requireMain();
        if (!source.isValid()) throw new IllegalArgumentException("Attachment source is not valid");
        var start = EntityBinding.position(source.getLocation(), attachment);
        start.checkFinite();
        if (!PacketDisplays.loaded(start)) throw new IllegalArgumentException("Attachment needs a loaded chunk");
        var displays = current().displays();
        var display = display(owner, start, id, renderer, animation, scale);
        try {
            if (!source.isValid() || source.getWorld() != start.getWorld() || !display.isAlive())
                throw new IllegalStateException("Attachment source or display lost during placement");
            displays.follow(new EntityBinding(source, attachment, start, display));
            return display;
        } catch (RuntimeException | Error failure) {
            try { display.remove(); }
            catch (RuntimeException | LinkageError cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    @Override public NativeDisplay placeNative(Plugin owner,Location at,String id,DisplayAnimation animation,float scale) {
        ExternalDisplays.requireMain();
        var s=current();
        int index=s.nativeIndex(id);
        if(index<0) throw new IllegalArgumentException("Unknown Native model: "+id);
        var model=s.build().catalog().get(index);
        var rig=s.build().rigs().get(model.id());
        if(rig==null) throw new IllegalArgumentException("Model has no native_motion rig: "+model.id());
        return s.displays().nativeDisplays.place(owner.getName(),owner,at,model,rig,animation,scale);
    }

    @Override public Optional<ModelInfo> model(String id) {
        Snapshot s = current();
        int index = s.index(id);
        return index < 0 ? Optional.empty() : Optional.of(s.models().get(index));
    }

    @Override public Optional<ModelDetails> details(String id) {
        Snapshot s = current();
        int index = s.index(id);
        return index < 0 ? Optional.empty() : Optional.ofNullable(s.build().details().get(s.models().get(index).id()));
    }

    @Override public Optional<ShaderModule> shaderModule() {
        var build = current().build();
        return build.module() == null || build.module().nativeOnly() ? Optional.empty() :
            Optional.of(new ShaderModule(build.pack().hash(), build.module()));
    }

    @Override public Optional<String> resourceVersion() {
        return Optional.ofNullable(current().build().pack()).map(PackPublisher.Published::hash);
    }

    @Override public PackState packState(Player player) {
        ExternalDisplays.requireMain();
        return current().packs().state(player);
    }

    @Override public boolean confirmPack(Player player, String version) {
        ExternalDisplays.requireMain();
        return current().packs().confirm(player, version);
    }

    @Override public boolean openPreview(Player player, String modelId, int animation) {
        ExternalDisplays.requireMain();
        Snapshot s = current();
        Catalog.Model model = s.find(modelId);
        ApiBridge.animation(model, animation);
        int preview = s.sessions().catalog().find(model.id());
        if (preview < 0 || !s.sessions().supports(View.DIALOG)) return false;
        if (!player.isOnline() || !player.hasPermission(ModelCorePermissions.PREVIEW) || !s.packs().ready(player)) return false;
        s.sessions().show(player, new Target(View.DIALOG, preview).play(animation));
        return true;
    }

    @Override public ItemStack createItem(String modelId, DisplayAnimation animation, World world) {
        return playback(modelId, animation, world).itemStack();
    }

    @Override public AnimationPlayback playback(String modelId, DisplayAnimation animation, World world) {
        ExternalDisplays.requireMain();
        Snapshot s = current();
        return session(s, s.find(modelId), animation, world);
    }

    private AnimationPlaybackImpl session(Snapshot s, Catalog.Model model, DisplayAnimation animation, World world) {
        if(s.build().rigs().containsKey(model.id()))
            throw new IllegalArgumentException("Grouped Native motion requires placeNative: "+model.id());
        ApiBridge.animation(model, animation.animation());
        return new AnimationPlaybackImpl(model, s.models().get(s.index(model.id())), animation, world, () -> active == s);
    }

    @Override public WorldDisplay place(Plugin owner, Location location, String modelId, DisplayAnimation animation,
                                        float scale) {
        ExternalDisplays.requireMain();
        Snapshot s = current();
        WorldPreview.scale(scale);
        Catalog.Model model = s.find(modelId);
        return s.displays().place(owner, location.clone(), model, session(s, model, animation,
            Objects.requireNonNull(location.getWorld())), scale);
    }

    @Override public int clear(Plugin owner) {
        ExternalDisplays.requireMain();
        return current().displays().clear(owner.getName());
    }
}

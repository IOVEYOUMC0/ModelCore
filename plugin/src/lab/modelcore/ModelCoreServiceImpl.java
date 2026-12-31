package lab.modelcore;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import lab.modelcore.PreviewViews.Target;
import lab.modelcore.PreviewViews.View;
import lab.modelcore.api.*;
import lab.modelcore.RuntimeModules.Key;
import lab.modelcore.render.menu.PreviewSprites;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

final class ModelCoreServiceImpl implements ModelCoreService {
    record Snapshot(ArtifactStore.Build build, PreviewSessions sessions, ExternalDisplays displays,
                    PackPublisher packs, List<ModelInfo> models, PreviewSprites sprites) {
        Snapshot(ArtifactStore.Build build, PreviewSessions sessions, ExternalDisplays displays,
                 PackPublisher packs, List<ModelInfo> models) {
            this(build,sessions,displays,packs,models,new PreviewSprites());
        }

        record Clip(ModelInfo model,int index) {
            static final int UNKNOWN=-1,AMBIGUOUS=-2;
        }
        Clip clip(ModelInfo base,String action) {
            if(action.isEmpty()) return new Clip(base,0);
            Clip result=null;
            for(String id:build.libraries().getOrDefault(base.id(),List.of(base.id()))) {
                var model=models.get(index(id));
                for(var animation:model.animationInfo()) if(animation.name().equalsIgnoreCase(action)) {
                    if(result!=null) return new Clip(base,Clip.AMBIGUOUS);
                    result=new Clip(model,animation.index());
                }
            }
            return result==null?new Clip(base,Clip.UNKNOWN):result;
        }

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
    private final ConverterService converter;
    private final TemplateRegistry templates;
    private final boolean internal;
    private Object publication=new Object();

    private static RuntimeModules modules(Snapshot s) {
        return s.displays()==null?RuntimeModules.DEFAULTS:s.displays().modules();
    }
    private void world() {
        var s=current();
        if(!internal) modules(s).require(Key.WORLD);
    }

    /** A local packet producer shares only the verified build and immutable model list. */
    ModelCoreServiceImpl(Snapshot source,ExternalDisplays displays,PackPublisher packs) {
        this.converter=null;
        this.templates=null;
        this.internal=false;
        publish(new Snapshot(source.build(),null,displays,packs,source.models()));
    }

    ModelCoreServiceImpl(Catalog catalog, PreviewSessions sessions, ExternalDisplays displays) {
        this(ArtifactStore.Build.local(catalog), sessions, displays, null);
    }

    ModelCoreServiceImpl(ArtifactStore.Build build, PreviewSessions sessions, ExternalDisplays displays, PackPublisher packs) {
        this(build,sessions,displays,packs,null);
    }

    ModelCoreServiceImpl(ArtifactStore.Build build, PreviewSessions sessions, ExternalDisplays displays,
                         PackPublisher packs,ConverterService converter) {
        this(build, sessions, displays, packs, converter, null);
    }

    ModelCoreServiceImpl(ArtifactStore.Build build, PreviewSessions sessions, ExternalDisplays displays,
                         PackPublisher packs, ConverterService converter, TemplateRegistry templates) {
        this(snapshot(build,sessions,displays,packs),converter,templates,false);
    }

    ModelCoreServiceImpl(Snapshot snapshot,ConverterService converter,TemplateRegistry templates,boolean internal) {
        this.converter=converter;
        this.templates=templates;
        this.internal=internal;
        publish(snapshot);
    }

    /** The exported registration has its own lifetime. Its removal does not invalidate CE or command users. */
    ModelCoreServiceImpl export() {
        return new ModelCoreServiceImpl(current(),converter,templates,false);
    }

    static Snapshot snapshot(ArtifactStore.Build build, PreviewSessions sessions, ExternalDisplays displays, PackPublisher packs) {
        Catalog catalog = build.catalog();
        return new Snapshot(build, sessions, displays, packs, java.util.stream.IntStream.range(0, catalog.size())
            .mapToObj(index -> {
                var model = catalog.get(index);
                var analysis = build.analyses().get(model.id());
                return analysis == null ? ApiBridge.info(model) : analysis.model();
            }).toList());
    }

    void publish(Snapshot next) { publication=new Object(); active = next; }
    void preview(Snapshot next) { active=next; }
    void close() { active = null; }
    Snapshot current() {
        Snapshot snapshot = active;
        if (snapshot == null) throw new IllegalStateException("ModelCore is disabled");
        return snapshot;
    }

    @Override public void viewerBudget(Player player,ViewerBudget policy) {
        ExternalDisplays.requireMain();
        world();
        var s=current();
        if(s.packs()==null || s.packs().virtual==null || RuntimeThreads.REGIONS)
            throw new UnsupportedOperationException("Requires Paper packets");
        if(!player.isOnline()) throw new IllegalStateException("Retired connection");
        s.packs().virtual.budget(player,Objects.requireNonNull(policy));
    }
    @Override public Optional<ViewerBudget.Report> viewerBudget(Player player) {
        ExternalDisplays.requireMain();
        var s=current();
        return s.packs()==null || s.packs().virtual==null?Optional.empty():s.packs().virtual.budget(player);
    }

    @Override public Set<Feature> features() {
        var s=active;
        if(s==null) return Set.of();
        var enabled=modules(s);
        var result=EnumSet.of(Feature.CPU_MOLANG,Feature.CPU_LAYERS,Feature.CPU_BONE_CONTROL,Feature.ANIMATION_TIMELINE,
            Feature.CLIP_PAGES,Feature.IMPORT_STATISTICS,Feature.CPU_TRANSITION,Feature.ISOLATED_PREVIEW,Feature.GUI_SLOT,Feature.MODEL_TOOLTIP,
            Feature.MODEL_DISPLAY,Feature.ENTITY_ATTACHMENT,Feature.NATIVE_BONE_CONTROL,Feature.GEOMETRY_LOD,
            Feature.RUNTIME_ANIMATION,Feature.ENTITY_BINDING,Feature.ENTITY_REPLACEMENT,Feature.PERSISTENT_BINDING,
            Feature.ANIMATION_SYNC,Feature.BONE_POINTS,Feature.CHANNEL_MASKS,Feature.BONE_SPRINGS,Feature.DYNAMIC_ATTACHMENTS,Feature.VIEWER_APPEARANCE,Feature.HOSTED_MODELS,
            Feature.MODEL_ROLES, Feature.PART_INTERACTIONS, Feature.MENU_PREVIEW,Feature.COMPONENT_SELECTION);
        if(templates==null) result.remove(Feature.MODEL_ROLES);
        if(converter!=null && converter.resources!=null && enabled.on(Key.API) && enabled.on(Key.CONVERTER))
            result.add(Feature.PLUGIN_RESOURCES);
        if(s.packs()!=null && s.packs().virtual!=null && s.packs().privateViews!=null
                && !RuntimeThreads.REGIONS && enabled.on(Key.WORLD)) result.add(Feature.PRIVATE_PREVIEW);
        if(s.sessions()==null || s.sessions().menus()==null) result.remove(Feature.MENU_PREVIEW);
        if(s.displays()==null || s.displays().parts==null) result.remove(Feature.PART_INTERACTIONS);
        result.removeIf(feature->!enabled.supports(feature));
        if(!result.contains(Feature.MENU_PREVIEW)) result.remove(Feature.COMPONENT_SELECTION);
        return Set.copyOf(result);
    }
    @Override public ModelResources registerResources(Plugin owner,ModelResources.Source source) {
        ExternalDisplays.requireMain();
        if(!features().contains(Feature.PLUGIN_RESOURCES))
            throw new UnsupportedOperationException("Requires the Paper API and converter.enabled");
        return converter.resources.register(Objects.requireNonNull(owner),Objects.requireNonNull(source));
    }
    @Override public Map<String,NativeDisplay> hostedModels(UUID host) {
        ExternalDisplays.requireMain();
        var bridge=current().displays().furniture;
        return bridge==null?Map.of():bridge.models(Objects.requireNonNull(host));
    }
    @Override public Optional<ModelRole> role(String model) {
        var s=current();
        if(templates==null || !modules(s).supports(Feature.MODEL_ROLES)) return Optional.empty();
        return DeployedRoles.resolve(s,model,templates.config(),null,modules(s).on(Key.POINTS));
    }
    @Override public Optional<ModelRole> role(String model,Map<String,?> mapping) {
        var s=current();
        if(!modules(s).supports(Feature.MODEL_ROLES)) return Optional.empty();
        return DeployedRoles.resolve(s,model,null,Objects.requireNonNull(mapping),modules(s).on(Key.POINTS));
    }
    @Override public Optional<PartInteractions> partInteractions() {
        var s=active;
        return s!=null && s.displays()!=null && modules(s).supports(Feature.PART_INTERACTIONS)
            ? Optional.ofNullable(s.displays().parts) : Optional.empty();
    }
    @Override public Optional<MenuPreview> openMenuPreview(Plugin owner,Player viewer,MenuPreview.Page page,
            ModelAccessProvider access,MenuPreview.Factory factory) {
        ExternalDisplays.requireMain();
        var s=current();
        var menus=s.sessions()==null?null:s.sessions().menus();
        return menus==null || !modules(s).supports(Feature.MENU_PREVIEW) ? Optional.empty()
            : menus.open(s,owner,viewer,page,access,factory);
    }
    @Override public Optional<ReadOnlyMenu> openReadOnlyMenu(Plugin owner,Player viewer,MenuPreview.Page page,
            ModelAccessProvider access,MenuPreview.Factory factory,ReadOnlyMenu.Layout layout,
            ReadOnlyMenu.Button buttons,Runnable closed) {
        Objects.requireNonNull(layout);
        Objects.requireNonNull(buttons);
        Objects.requireNonNull(closed);
        return openMenuPreview(owner,viewer,page,access,factory)
            .map(handle->MenuPreviews.guard(handle,layout,buttons,closed));
    }
    @Override public Optional<AnimationSync> animationSync() {
        var s=active;
        return s==null || s.displays()==null || !modules(s).sync()?Optional.empty():Optional.of(s.displays().animationSync);
    }
    private BoundEntities bindings() {
        ExternalDisplays.requireMain();
        if(RuntimeThreads.REGIONS) throw new UnsupportedOperationException("Managed bindings currently require Paper");
        world();
        return current().displays().bindings;
    }
    @Override public CompletionStage<Void> submit(ModelDisplay display,java.util.function.Consumer<ModelDisplay> task) {
        if(RuntimeThreads.REGIONS) return ModelCoreService.super.submit(display,task);
        try { return current().displays().submit(Objects.requireNonNull(display),Objects.requireNonNull(task)); }
        catch(RuntimeException error) { return CompletableFuture.failedFuture(error); }
    }
    @Override public ModelBinding bindEntity(Plugin owner,org.bukkit.entity.LivingEntity host,String model,BindingOptions options) {
        return bindings().bind(owner,host,model,options,this::current);
    }
    @Override public Optional<ModelBinding> binding(Plugin owner,org.bukkit.entity.LivingEntity host) {
        return bindings().find(owner,host);
    }
    @Override public Optional<ModelBinding> restoreBinding(Plugin owner,org.bukkit.entity.LivingEntity host,
                                                           BindingOptions.ViewerPolicy policy) {
        return bindings().restore(owner,host,policy,this::current);
    }
    @Override public boolean clearBinding(Plugin owner,org.bukkit.entity.LivingEntity host) {
        return bindings().clear(owner,host);
    }
    @Override public List<Action> actions(String library) {
        var s=current();
        int index=s.index(library);
        if(index<0) return List.of();
        var first=s.models().get(index);
        var pages=s.build().libraries().getOrDefault(first.id(),List.of(first.id()));
        var actions=new ArrayList<Action>();
        for(String key:pages) for(var clip:s.models().get(s.index(key)).animationInfo())
            actions.add(new Action(key,clip));
        return List.copyOf(actions);
    }

    @Override public int apiVersion() { return API_VERSION; }
    @Override public int apiRevision() { return API_REVISION; }
    @Override public List<ModelInfo> models() {
        var s=current();
        return s.build().catalog().filtered()?s.models().stream().filter(m->s.index(m.id())>=0).toList():s.models();
    }

    @Override public List<ModelInfo> modelsWith(String capability) {
        Objects.requireNonNull(capability);
        var s=current();
        return s.models().stream().filter(m->{
            var details=s.build().details().get(m.id());
            return details!=null && details.capabilities().contains(capability) && s.index(m.id())>=0;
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
    @Override public RuntimeSupport runtimeSupport(String id,ModelDisplay.Renderer renderer,Feature feature) {
        Objects.requireNonNull(renderer);
        Objects.requireNonNull(feature);
        var s=active;
        if(s==null) return new RuntimeSupport(RuntimeSupport.Status.RETIRED,"","Service disabled");
        if(!modules(s).supports(feature)) return RuntimeSupport.unsupported("Module disabled: "+feature);
        if(s.packs()!=null && s.packs().pendingCatalog())
            return new RuntimeSupport(RuntimeSupport.Status.NOT_READY,"","Catalog validation pending");
        int index=s.index(id);
        if(index<0) return new RuntimeSupport(RuntimeSupport.Status.MISSING_RESOURCE,"","Unknown model "+id);
        int nativeIndex=s.nativeIndex(id);
        var rig=nativeIndex<0?null:s.build().rigs().get(s.models().get(nativeIndex).id());
        var chosen=s.models().get(index).id();
        var details=s.build().details().get(chosen);
        if(renderer!=ModelDisplay.Renderer.CATALOG && renderer!=ModelDisplay.Renderer.NATIVE &&
                (details==null || !details.backend().equalsIgnoreCase(renderer.name())))
            return new RuntimeSupport(RuntimeSupport.Status.MISSING_RESOURCE,renderer.name(),"No matching renderer for "+id);
        if(feature==Feature.MODEL_ROLES) {
            var resolved=role(chosen);
            return resolved.map(r->new RuntimeSupport(r.ready()?RuntimeSupport.Status.SUPPORTED:
                    RuntimeSupport.Status.MISSING_RESOURCE,r.role(),String.join(", ",r.issues())))
                .orElseGet(()->new RuntimeSupport(RuntimeSupport.Status.MISSING_RESOURCE,"","No mapping for "+chosen));
        }
        if(feature==Feature.MENU_PREVIEW) {
            if(s.sessions()==null || s.sessions().menus()==null)
                return RuntimeSupport.unsupported("Menu sessions unavailable");
            var menu=renderer==ModelDisplay.Renderer.NATIVE && nativeIndex>=0 ?
                s.build().details().get(s.models().get(nativeIndex).id()):details;
            if(menu!=null && menu.capabilities().contains("model_tooltip"))
                return new RuntimeSupport(RuntimeSupport.Status.SUPPORTED,"Ray","Requires an accepted pack and private chest");
            if(menu!=null && menu.capabilities().contains("menu_thumbnail"))
                return new RuntimeSupport(RuntimeSupport.Status.APPROXIMATE,menu.backend(),"Static thumbnail only");
            return new RuntimeSupport(RuntimeSupport.Status.MISSING_RESOURCE,"","No menu portrait or thumbnail");
        }
        if(feature==Feature.PART_INTERACTIONS) {
            if(rig!=null && rig.controls()!=null && modules(s).on(Key.POINTS)
                && (renderer==ModelDisplay.Renderer.NATIVE || renderer==ModelDisplay.Renderer.CATALOG && nativeIndex==index))
                return new RuntimeSupport(RuntimeSupport.Status.SUPPORTED,"Native PARTS","Logical bone and fixed regions");
            return new RuntimeSupport(RuntimeSupport.Status.APPROXIMATE,renderer.name(),"Explicit fixed display-root regions only");
        }
        if(rig==null) return new RuntimeSupport(RuntimeSupport.Status.MISSING_RESOURCE,"Native PARTS",
            "Recompile "+id+" with native_motion or a motion native_variant");
        var result=NativeDisplays.support(rig,s.packs()!=null && s.packs().virtual!=null,feature);
        if(!result.supported() || renderer==ModelDisplay.Renderer.NATIVE ||
                renderer==ModelDisplay.Renderer.CATALOG && nativeIndex==index) return result;
        return new RuntimeSupport(RuntimeSupport.Status.REQUIRES_NATIVE,"Native PARTS",
            "Select Renderer.NATIVE explicitly for "+id);
    }
    @Override public Optional<NativeMotionInfo> nativeMotion(String id) {
        var s=current();
        int index=s.nativeIndex(id);
        if(index<0) return Optional.empty();
        var rig=s.build().rigs().get(s.models().get(index).id());
        return rig==null?Optional.empty():Optional.of(s.displays().nativeDisplays.info(rig));
    }
    @Override public CompletionStage<BoneSampler> prepareBones(String id,List<String> nodes) {
        ExternalDisplays.requireMain();
        try {
            if(nodes.isEmpty() || nodes.size()>128)
                throw new IllegalArgumentException("Expected 1..128 bones or locators");
            var snapshot=current();
            modules(snapshot).require(Key.POINTS);
            var issued=snapshot.displays()==null?null:snapshot.displays().boneGeneration;
            var model=snapshot.find(id);
            String name=model.id(),key=snapshot.build().boneSources().get(name);
            if(key==null || converter==null)
                throw new IllegalStateException("Reimport "+name+" with the ModelCore converter before preparing bones");
            return converter.prepareBones(name,key,model.clips(),nodes).thenApply(sampler->{
                if(snapshot.displays()!=null && issued!=snapshot.displays().boneGeneration)
                    throw new IllegalStateException("Bone query retired");
                var now=current();
                if(now.index(name)<0 || !key.equals(now.build().boneSources().get(name)))
                    throw new IllegalStateException("Model changed while preparing bones for "+name);
                return sampler;
            });
        } catch(RuntimeException failure) { return CompletableFuture.failedFuture(failure); }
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
        boolean points=modules(s).on(Key.POINTS);
        var parts=java.util.stream.IntStream.range(0,rig.groups()).mapToObj(i->
            new NativeSampler.Part("modelcore:"+lab.modelcore.compiler.NativeRig.path(key,i),rig.cubes(i))).toList();
        return Optional.of(new NativeSampler() {
            public String version() { return version; }
            public String itemDisplayContext() { return context; }
            public List<Part> parts() { return parts; }
            public List<BoneNode> boneNodes() { return points?NativeBonePose.describe(rig.controls()):List.of(); }
            public Bones bones() {
                if(!points || rig.controls()==null) return NativeSampler.super.bones();
                return NativeBonePose.offline(rig.controls());
            }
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
        return attach(owner,source,id,renderer,animation,scale,attachment,null,null);
    }

    @Override public ModelDisplay attach(Plugin owner,org.bukkit.entity.Entity source,String id,
                                         ModelDisplay.Renderer renderer,Locomotion motion,
                                         float scale,EntityAttachment attachment) {
        ExternalDisplays.requireMain();
        world();
        var physical=worldModel(id,renderer).orElseThrow(()->new IllegalArgumentException("Missing "+renderer+" resource for "+id));
        var model=current().find(physical.id());
        var rig=current().build().rigs().get(model.id());
        if(rig!=null && rig.runtimeAnimation()!=null)
            throw new IllegalArgumentException("Runtime animation and legacy Locomotion cannot own the same attachment");
        return attach(owner,source,physical.id(),ModelDisplay.Renderer.CATALOG,
            EntityBinding.idle(model,Objects.requireNonNull(motion)),scale,attachment,motion,model);
    }

    private ModelDisplay attach(Plugin owner,org.bukkit.entity.Entity source,String id,
                                ModelDisplay.Renderer renderer,DisplayAnimation animation,
                                float scale,EntityAttachment attachment,Locomotion motion,Catalog.Model boundModel) {
        ExternalDisplays.requireMain();
        world();
        RuntimeThreads.requireEntity(source);
        if (!source.isValid()) throw new IllegalArgumentException("Attachment source is not valid");
        var start = EntityBinding.position(source.getLocation(), attachment);
        start.checkFinite();
        if (!PacketDisplays.loaded(start)) throw new IllegalArgumentException("Attachment needs a loaded chunk");
        var displays = current().displays();
        var display = display(owner, start, id, renderer, animation, scale);
        try {
            if (!source.isValid() || source.getWorld() != start.getWorld() || !display.isAlive())
                throw new IllegalStateException("Attachment source or display lost during placement");
            displays.follow(motion==null ? new EntityBinding(source,attachment,start,display)
                : new EntityBinding(source,attachment,start,display,motion,boundModel,
                    ()->current().build().catalog()));
            return display;
        } catch (RuntimeException | Error failure) {
            try { display.remove(); }
            catch (RuntimeException | LinkageError cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    @Override public NativeDisplay placeNative(Plugin owner,Location at,String id,DisplayAnimation animation,float scale) {
        ExternalDisplays.requireMain();
        world();
        var s=current();
        int index=s.nativeIndex(id);
        if(index<0) throw new IllegalArgumentException("Unknown Native model: "+id);
        var model=s.build().catalog().get(index);
        var rig=s.build().rigs().get(model.id());
        if(rig==null) throw new IllegalArgumentException("Model has no native_motion rig: "+model.id());
        var display=s.displays().nativeDisplays.place(owner.getName(),owner,at,model,rig,animation,scale);
        if(!internal) s.displays().exported(display);
        return display;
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

    @Override public Optional<ModelAnalysis> inspect(String id) {
        Snapshot s = current();
        int index = s.index(id);
        return index < 0 ? Optional.empty() : Optional.ofNullable(s.build().analyses().get(s.models().get(index).id()));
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
        RuntimeThreads.requireEntity(player);
        return current().packs().state(player);
    }

    @Override public RenderPlan.Mode renderMode(Player player) {
        if(RuntimeThreads.REGIONS) RuntimeThreads.requireEntity(player);
        else ExternalDisplays.requireMain();
        return current().packs().preferences.mode(player);
    }
    @Override public RenderPlan renderPlan(Player player,String id,SceneCapabilities.Target target,Components.Style requested) {
        var mode=renderMode(player);
        var packs=current().packs();
        String permission=target==SceneCapabilities.Target.WORLD?ModelCorePermissions.WORLD:ModelCorePermissions.PREVIEW;
        if(!player.isOnline() || !player.hasPermission(permission))
            return new RenderPlan(mode,target,id,RenderPlan.Backend.UNAVAILABLE,Components.Style.NONE,
                List.of("player_or_permission_unavailable"),permission);
        return RenderPlan.resolve(this,mode,target,id,packs.state(player),requested,
            packs.privateViews!=null && packs.virtual!=null && !RuntimeThreads.REGIONS);
    }
    @Override public PrivatePreview previewPrivately(Plugin owner,Player viewer,String id,String action) {
        ExternalDisplays.requireMain();
        world();
        var handler=current().packs().privateViews;
        if(handler==null) throw new UnsupportedOperationException("Requires private packet transport");
        return handler.preview(Objects.requireNonNull(owner),viewer,id,action,null);
    }

    @Override public boolean confirmPack(Player player, String version) {
        ExternalDisplays.requireMain();
        RuntimeThreads.requireEntity(player);
        return current().packs().confirm(player, version);
    }

    @Override public ModelTooltip tooltip(ModelPreviewOptions options, PackState state,
            net.kyori.adventure.text.Component fallback) {
        return tooltipFrom(active, options, state, fallback);
    }

    @Override public ModelTooltip tooltip(ModelPreviewOptions options, String clientVersion, String loadedResourceVersion,
            net.kyori.adventure.text.Component fallback) {
        var snapshot = active;
        if (snapshot == null) return ModelTooltip.fallback(ModelTooltip.Status.UNAVAILABLE, fallback);
        var build = snapshot.build();
        if (build.module() == null || build.pack() == null)
            return ModelTooltip.fallback(ModelTooltip.Status.UNSUPPORTED_PACK, fallback);
        if (!build.module().client().equals(clientVersion))
            return ModelTooltip.fallback(ModelTooltip.Status.UNSUPPORTED_CLIENT, fallback);
        var state = build.pack().hash().equals(loadedResourceVersion) ? PackState.LOADED : PackState.WAITING;
        return tooltipFrom(snapshot, options, state, fallback);
    }

    @Override public ModelTooltip tooltip(Player viewer, ModelPreviewOptions options,
            net.kyori.adventure.text.Component fallback) {
        if (RuntimeThreads.REGIONS) RuntimeThreads.requireEntity(viewer);
        else ExternalDisplays.requireMain();
        var snapshot = active;
        if(snapshot!=null && snapshot.packs()!=null && snapshot.packs().preferences.mode(viewer)==RenderPlan.Mode.COMPATIBILITY)
            return ModelTooltip.fallback(ModelTooltip.Status.UNSUPPORTED_CLIENT,fallback);
        var state = snapshot != null && snapshot.packs() != null && snapshot.packs().loaded(viewer, snapshot.build().pack())
            ? PackState.LOADED : PackState.WAITING;
        return tooltipFrom(snapshot, options, state, fallback);
    }

    @Override public ModelTooltip renderTemplate(ModelTemplate template, PackState state,
            net.kyori.adventure.text.Component fallback) {
        var snapshot = active;
        if (snapshot == null) return ModelTooltip.fallback(ModelTooltip.Status.UNAVAILABLE, fallback);
        if(!modules(snapshot).on(Key.TEMPLATES)) return ModelTooltip.fallback(ModelTooltip.Status.UNAVAILABLE,fallback);
        var result = TemplateRenderer.render(snapshot, template, state, fallback);
        return active == snapshot ? result : ModelTooltip.fallback(ModelTooltip.Status.PACK_NOT_LOADED, fallback);
    }

    @Override public ModelTooltip renderTemplate(Player viewer, ModelTemplate template,
            net.kyori.adventure.text.Component fallback) {
        if (RuntimeThreads.REGIONS) RuntimeThreads.requireEntity(viewer);
        else ExternalDisplays.requireMain();
        var snapshot = active;
        var state = snapshot != null && snapshot.packs() != null
            && snapshot.packs().loaded(viewer, snapshot.build().pack()) ? PackState.LOADED : PackState.WAITING;
        return renderTemplate(template, state, fallback);
    }

    @Override public List<String> templateIds() {
        var s=active;
        return templates==null || s==null || !modules(s).on(Key.TEMPLATES)?List.of():templates.ids();
    }

    @Override public Optional<ModelTemplate> template(String id, Map<String, String> variables) {
        var s=active;
        if(templates==null || s==null || !modules(s).on(Key.TEMPLATES)) return Optional.empty();
        try {
            return Optional.of(templates.resolve(id, variables));
        } catch (java.io.IOException | RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private ModelTooltip tooltipFrom(Snapshot snapshot, ModelPreviewOptions options, PackState state,
            net.kyori.adventure.text.Component fallback) {
        var result = TooltipRenderer.render(snapshot, options, state, fallback);
        return active == snapshot ? result : ModelTooltip.fallback(ModelTooltip.Status.PACK_NOT_LOADED, fallback);
    }

    @Override public boolean openPreview(Player player, String modelId, int animation) {
        ExternalDisplays.requireMain();
        if(!modules(current()).on(Key.PREVIEW)) return false;
        RuntimeThreads.requireEntity(player);
        Snapshot s = current();
        Catalog.Model model = s.find(modelId);
        ApiBridge.animation(model, animation);
        int preview = s.sessions().catalog().find(model.id());
        if (preview < 0 || !s.sessions().supports(View.DIALOG)) return false;
        if (!player.isOnline() || !player.hasPermission(ModelCorePermissions.PREVIEW) || !s.packs().ready(player)) return false;
        s.sessions().show(player, new Target(View.DIALOG, preview).play(animation));
        return true;
    }

    @Override public boolean supportsStandalonePreview() {
        var sessions = current().sessions();
        return modules(current()).on(Key.PREVIEW) && sessions != null && sessions.standalone() != null && sessions.catalog().size() > 0;
    }

    @Override public Optional<PreviewSession> openPreview(Plugin owner, Player viewer, PreviewOptions options,
            ModelAccessProvider access, java.util.function.Consumer<PreviewResult> result) {
        ExternalDisplays.requireMain();
        if(!modules(current()).on(Key.PREVIEW)) return Optional.empty();
        RuntimeThreads.requireEntity(viewer);
        var sessions = current().sessions();
        var standalone = sessions == null ? null : sessions.standalone();
        return standalone == null ? Optional.empty() : standalone.open(owner, viewer, options, access, result);
    }

    private Catalog.Model guiModel(Snapshot snapshot, Player viewer, String id, int clip, ModelAccessProvider access) {
        if (!modules(snapshot).on(Key.PREVIEW) || snapshot.sessions() == null || snapshot.packs() == null) return null;
        var catalog = snapshot.sessions().catalog();
        int index = catalog.find(id.strip());
        if (index < 0 || !StandalonePreviews.ready(viewer, snapshot.packs())) return null;
        var model = catalog.get(index);
        if (!access.allowed(viewer, model.id()) || active != snapshot
                || !StandalonePreviews.ready(viewer, snapshot.packs())) return null;
        ApiBridge.animation(model, clip);
        return model;
    }

    @Override public net.kyori.adventure.text.Component guiComponent(Player viewer, PreviewOptions options,
            ModelAccessProvider access, net.kyori.adventure.text.Component fallback) {
        ExternalDisplays.requireMain();
        RuntimeThreads.requireEntity(viewer);
        var snapshot = current();
        if (snapshot.sessions() == null || snapshot.sessions().standalone() == null
                || snapshot.packs()!=null && snapshot.packs().preferences.mode(viewer)==RenderPlan.Mode.COMPATIBILITY) return fallback;
        var model = guiModel(snapshot, viewer, options.modelId(), options.animation(), access);
        return model == null ? fallback : PreviewViews.standaloneImage(model, options);
    }

    private static boolean privateChest(Player viewer, org.bukkit.inventory.Inventory chest) {
        if (!viewer.isOnline() || viewer.getOpenInventory().getTopInventory() != chest) return false;
        var viewers = chest.getViewers();
        return viewers.size() == 1 && viewers.getFirst() == viewer
            && chest.getType() == org.bukkit.event.inventory.InventoryType.CHEST;
    }

    @Override public GuiSlotResult setGuiSlot(Player viewer, org.bukkit.inventory.Inventory chest, int slot,
            String id, DisplayAnimation animation, ModelAccessProvider access, ItemStack fallback) {
        ExternalDisplays.requireMain();
        RuntimeThreads.requireEntity(viewer);
        if (!modules(current()).supports(Feature.GUI_SLOT) || !privateChest(viewer, chest)) return GuiSlotResult.STALE;
        Objects.checkIndex(slot, chest.getSize());
        var snapshot = current();
        var model = guiModel(snapshot, viewer, id, animation.animation(), access);
        // External permission providers may close the inventory or reload the catalog.
        if (active != snapshot || !privateChest(viewer, chest)) return GuiSlotResult.STALE;
        ItemStack item = model == null ? fallback
            : WorldPreview.item(model, ApiBridge.tag(animation, viewer.getWorld().getGameTime()));
        if (!Objects.equals(chest.getItem(slot), item)) chest.setItem(slot, item);
        return model == null ? GuiSlotResult.FALLBACK : GuiSlotResult.MODEL;
    }

    @Override public ItemStack createItem(String modelId, DisplayAnimation animation, World world) {
        return playback(modelId, animation, world).itemStack();
    }

    @Override public AnimationPlayback playback(String modelId, DisplayAnimation animation, World world) {
        ExternalDisplays.requireMain();
        Snapshot s = current();
        modules(s).require(Key.ITEMS);
        return session(s, s.find(modelId), animation, world);
    }

    private AnimationPlaybackImpl session(Snapshot s, Catalog.Model model, DisplayAnimation animation, World world) {
        if(s.build().rigs().containsKey(model.id()))
            throw new IllegalArgumentException("Grouped Native motion requires placeNative: "+model.id());
        ApiBridge.animation(model, animation.animation());
        var generation=publication;
        var issued=s.displays()==null?null:s.displays().itemGeneration;
        return new AnimationPlaybackImpl(model,s.models().get(s.index(model.id())),animation,world,
            ()->active!=null && publication==generation && (s.displays()==null || issued==s.displays().itemGeneration));
    }

    @Override public WorldDisplay place(Plugin owner, Location location, String modelId, DisplayAnimation animation,
                                        float scale) {
        ExternalDisplays.requireMain();
        world();
        Snapshot s = current();
        WorldPreview.scale(scale);
        Catalog.Model model = s.find(modelId);
        var display=s.displays().place(owner,location.clone(),model,session(s,model,animation,
            Objects.requireNonNull(location.getWorld())),scale);
        if(!internal) s.displays().exported(display);
        return display;
    }

    @Override public int clear(Plugin owner) {
        ExternalDisplays.requireMain();
        return current().displays().clear(owner);
    }
}

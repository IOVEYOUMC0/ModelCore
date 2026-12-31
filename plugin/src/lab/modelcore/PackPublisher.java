package lab.modelcore;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;
import lab.modelcore.api.PackState;
import lab.modelcore.render.packet.DeliveryPolicy;
import net.kyori.adventure.resource.*;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.event.player.PlayerResourcePackStatusEvent.Status;
import org.bukkit.plugin.Plugin;
import org.bukkit.inventory.ItemStack;
import lab.modelcore.compiler.NativeRig;
import lab.modelcore.api.ModelDisplay.Geometry;

/** One request UUID per deployment, including A -> B -> A. */
final class PackPublisher implements Listener {
    record Published(String hash) {}
    record Delivery(UUID id, String version, ResourcePackRequest request) {}
    private final Plugin plugin;
    final PacketDisplays virtual;
    final DeliveryPolicy policy;
    final double maxCullingExtent;
    final SceneCosts costs=new SceneCosts();
    final RenderPreferences preferences=new RenderPreferences();
    CompatibilityTrials privateViews;
    String backend(String id) {
        var item=details.get(id);
        return item==null?"unknown":item.backend();
    }
    private record Receipt(Player player, Delivery delivery, PackState state) {}
    private final Map<UUID, Receipt> states = RuntimeThreads.REGIONS
        ? new java.util.concurrent.ConcurrentHashMap<>() : new HashMap<>();
    private final Map<UUID, ItemDisplay> displays = new HashMap<>();
    private final Set<UUID> managedParts = new HashSet<>();
    java.util.function.Consumer<Player> revoke;
    private final Map<UUID, Set<UUID>> hidden = new HashMap<>();
    private volatile Delivery current;
    boolean trace;
    private PackPublisher readiness;
    private Map<String, lab.modelcore.api.ModelDetails> details = Map.of();

    private Map<String,lab.modelcore.pack.NativeFrames> frames=Map.of();
    private Map<String,lab.modelcore.pack.NativeLod> lods=Map.of();
    private Map<String,String> boneSources=Map.of();
    String boneSource(String id) { return boneSources.get(id); }
    private Catalog catalog;
    private Map<String,NativeRig> rigs=Map.of();
    private Map<String,List<String>> banks=Map.of();
    private final Map<String,PacketDisplays.ItemSelection[]> levels=new HashMap<>();
    private final java.util.function.Function<String,ItemStack> nativeItems;
    final java.util.function.BiFunction<Catalog.Model,WorldTag,ItemStack> carriers;
    Catalog.Model nativeModel(String id) {
        int i=catalog==null?-1:catalog.find(id);
        if(i<0) throw new IllegalArgumentException("Missing Native model "+id);
        var model=catalog.get(i);
        var info=details.get(model.id());
        if(info!=null && info.capabilities().contains("native_variant")) {
            i=catalog.find(model.id()+".native");
            if(i>=0) model=catalog.get(i);
        }
        if(!rigs.containsKey(model.id())) throw new IllegalArgumentException("Missing Native motion for "+id);
        return model;
    }
    NativeRig rig(String id) { return rigs.get(id); }
    PacketDisplays.ItemSelection items(String id,int level) {
        var plan=lods.get(id);
        var cache=levels.computeIfAbsent(id,k->new PacketDisplays.ItemSelection[plan==null?1:plan.levels().size()]);
        if(cache[level]==null) {
            var refs=plan==null ? java.util.stream.IntStream.range(0,rigs.get(id).groups())
                .mapToObj(i->NativeRig.path(id,i)).toList() : plan.levels().get(level).items();
            cache[level]=new PacketDisplays.ItemSelection(level,refs.stream().map(nativeItems).toArray(ItemStack[]::new));
        }
        return cache[level];
    }
    PacketDisplays.ItemSelector selector(String id,java.util.function.IntSupplier forced) {
        var plan=lods.get(id);
        if(plan==null) return null;
        return (viewer,distance,previous)->{
            int level=forced.getAsInt();
            return items(id,level<0?plan.choose(distance,previous):level);
        };
    }
    Geometry geometry(String id,PacketDisplays.Group packet,Player viewer,int forced,boolean alternate) {
        RuntimeThreads.requireEntity(viewer);
        var plan=lods.get(id);
        int level=alternate?-1:packet==null?0:packet.lod(viewer);
        var reason=alternate?Geometry.Reason.OTHER_REPRESENTATION:level<0?Geometry.Reason.NOT_TRACKED:
            plan==null?Geometry.Reason.NO_LOD:packet==null?Geometry.Reason.BUKKIT_SHARED:
            forced>=0?Geometry.Reason.FORCED:Geometry.Reason.DISTANCE;
        return new Geometry(level,plan==null?1:plan.levels().size(),
            plan==null || level<0?-1:plan.levels().get(level).faces(),
            packet==null?0:packet.switches(viewer),forced,reason);
    }
    void checkLevel(String id,PacketDisplays.Group packet,int level) {
        if(packet==null || !lods.containsKey(id)) throw new UnsupportedOperationException("Requires packet Native geometry_lod");
        if(level< -1 || level>=lods.get(id).levels().size()) throw new IllegalArgumentException("Unknown geometry level "+level);
        if(level>=0) items(id,level);
    }
    record Action(Catalog.Model model,lab.modelcore.api.DisplayAnimation choice) {}
    List<String> actionPages(String id) { return banks.getOrDefault(id, List.of(id)); }
    Action action(Catalog.Model current,String name) {
        var pages=actionPages(current.id());
        if(!banks.containsKey(current.id())) return new Action(current,ApiBridge.named(current,name));
        String key=name.strip();
        for(boolean shortName:List.of(false,true)) {
            Action result=null;
            for(var id:pages) {
                var page=catalog.get(catalog.find(id));
                for(int i=0;i<page.clips().size();i++) {
                    String clip=page.clips().get(i);
                    if(shortName) clip=clip.substring(clip.lastIndexOf('.')+1);
                    if(!clip.equalsIgnoreCase(key) || key.isEmpty()) continue;
                    if(result!=null) throw new IllegalArgumentException("Ambiguous animation "+name);
                    result=new Action(page,lab.modelcore.api.DisplayAnimation.standard(i));
                }
            }
            if(result!=null) return result;
        }
        throw new IllegalArgumentException("Unknown animation "+name+" on "+current.id());
    }
    static Map<String,List<String>> banks(ArtifactStore.Build build) {
        var index=new HashMap<String,List<String>>();
        for(var pages:build.libraries().values()) for(var id:pages) index.put(id,pages);
        return Map.copyOf(index);
    }
    void metadata(ArtifactStore.Build build) { metadata(build,banks(build)); }
    void metadata(ArtifactStore.Build build,Map<String,List<String>> bankIndex) {
        details=build.details();
        catalog=build.catalog();
        rigs=build.rigs();
        levels.clear();
        banks=bankIndex;
        frames=build.frames();
        lods=build.lods();
        boneSources=build.boneSources();
    }

    lab.modelcore.pack.NativeFrames frames(String id) { return frames.get(id); }
    lab.modelcore.pack.NativeLod lod(String id) { return lods.get(id); }
    Catalog.Model rayVariant(String id) {
        if(catalog==null || !id.endsWith(".native")) return null;
        String base=id.substring(0,id.length()-".native".length());
        var info=details.get(base);
        if(info==null || !info.backend().equals("ray") || !info.capabilities().contains("native_variant")) return null;
        return catalog.get(catalog.find(base));
    }

    double radius(Catalog.Model model) {
        var value=details.get(model.id());
        if(value==null) return Math.max(1,model.blocks());
        var b=value.bounds();
        return Math.hypot(Math.hypot(Math.max(Math.abs(b.minX()),Math.abs(b.maxX())),
            Math.max(Math.abs(b.minZ()),Math.abs(b.maxZ()))),Math.max(Math.abs(b.minY()),Math.abs(b.maxY())));
    }

    void bounds(DisplayPart entity, Catalog.Model model, float scale) {
        var value = details.get(model.id());
        entity.setDisplayWidth(0);
        entity.setDisplayHeight(0);
        if (value == null) {
            entity.setViewRange(WorldPreview.range(model.blocks(), scale));
            return;
        }
        var box = value.bounds();
        double x = Math.max(Math.abs(box.minX()), Math.abs(box.maxX()));
        double z = Math.max(Math.abs(box.minZ()), Math.abs(box.maxZ()));
        double width = Math.hypot(x, z) * 2 * scale + .02;
        double height = box.maxY() * scale + .02;
        entity.setViewRange(WorldPreview.range(Math.max(width, box.maxY()*scale - box.minY()*scale), 1));
        // Vanilla's display box starts at the entity's feet. A negative lower bound cannot be covered.
        if (box.minY() >= .001 && entity.getPitch() == 0 && Math.max(width, height) <= maxCullingExtent) {
            entity.setDisplayWidth((float) width);
            entity.setDisplayHeight((float) height);
        }
    }

    PackPublisher(Plugin plugin) { this(plugin,null); }
    PackPublisher(Plugin plugin,DisplayPackets transport,PackPublisher readiness) {
        this(plugin,transport,readiness.nativeItems,readiness.carriers,readiness.policy,readiness.maxCullingExtent);
        this.readiness=Objects.requireNonNull(readiness);
    }
    PackPublisher(Plugin plugin,DisplayPackets transport) {
        this(plugin,transport,DeliveryPolicy.DEFAULT,128);
    }
    PackPublisher(Plugin plugin,DisplayPackets transport,DeliveryPolicy policy,double maxCullingExtent) {
        this(plugin,transport,ref->{
            var stack=ItemStack.of(org.bukkit.Material.PAPER);
            stack.editMeta(meta->meta.setItemModel(new org.bukkit.NamespacedKey("modelcore",ref)));
            return stack;
        },WorldPreview::item,policy,maxCullingExtent);
    }
    PackPublisher(Plugin plugin,DisplayPackets transport,java.util.function.Function<String,ItemStack> nativeItems) {
        this(plugin,transport,nativeItems,WorldPreview::item);
    }
    PackPublisher(Plugin plugin,DisplayPackets transport,java.util.function.Function<String,ItemStack> nativeItems,
                  java.util.function.BiFunction<Catalog.Model,WorldTag,ItemStack> carriers) {
        this(plugin,transport,nativeItems,carriers,DeliveryPolicy.DEFAULT,128);
    }
    private PackPublisher(Plugin plugin,DisplayPackets transport,java.util.function.Function<String,ItemStack> nativeItems,
                  java.util.function.BiFunction<Catalog.Model,WorldTag,ItemStack> carriers,DeliveryPolicy policy,double maxCullingExtent) {
        this.nativeItems=Objects.requireNonNull(nativeItems);
        this.carriers=Objects.requireNonNull(carriers);
        this.plugin=plugin;
        this.policy=Objects.requireNonNull(policy);
        this.maxCullingExtent=maxCullingExtent;
        virtual=transport==null?null:new PacketDisplays(plugin,this,transport);
    }

    static Published hash(Path archive) throws IOException {
        return new Published(ArtifactStore.hash(archive, "SHA-1"));
    }

    static Delivery prepare(Published pack, String url, String prompt, boolean force) {
        UUID id = UUID.randomUUID();
        if (url == null || url.isBlank()) return new Delivery(id, pack.hash(), null);
        URI uri;
        try {
            uri = URI.create(url.strip().replace("{sha1}",pack.hash()));
        } catch(IllegalArgumentException bad) {
            // A signed URL may include credentials. Do not put it in exceptions or chat.
            throw new IllegalArgumentException("Invalid HTTP(S) resource pack URL");
        }
        if (uri.getHost() == null || !Set.of("http","https").contains(uri.getScheme().toLowerCase(Locale.ROOT)))
            throw new IllegalArgumentException("Expected HTTP(S) resource pack URL");
        var info = ResourcePackInfo.resourcePackInfo(id, uri, pack.hash());
        var request = ResourcePackRequest.resourcePackRequest().packs(info).replace(false).required(force)
            .prompt(Component.text(prompt == null ? "" : prompt)).build();
        return new Delivery(id, pack.hash(), request);
    }

    RuntimeDiagnosis.Pack observe(Player player, Published pack) {
        var deployment=current;
        var expected=pack==null?null:pack.hash();
        var version=deployment==null?null:deployment.version();
        var source=deployment==null?RuntimeDiagnosis.Source.UNMANAGED:version==null?RuntimeDiagnosis.Source.PENDING:
            deployment.request()==null?RuntimeDiagnosis.Source.EXTERNAL:RuntimeDiagnosis.Source.MODELCORE;
        var state=player==null?null:state(player,deployment);
        var loaded=RuntimeDiagnosis.Fact.UNKNOWN;
        var blocker=RuntimeDiagnosis.Blocker.NONE;
        if(source==RuntimeDiagnosis.Source.PENDING) blocker=RuntimeDiagnosis.Blocker.CATALOG_PENDING;
        else if(!Objects.equals(expected,version)) {
            blocker=RuntimeDiagnosis.Blocker.PACK_VERSION_MISMATCH;
            if(player!=null) loaded=RuntimeDiagnosis.Fact.NO;
        } else if(state!=null && state!=PackState.UNMANAGED) {
            loaded=RuntimeDiagnosis.Fact.of(state==PackState.LOADED);
            blocker=switch(state) {
                case WAITING -> RuntimeDiagnosis.Blocker.PACK_WAITING;
                case SENT, DOWNLOADING, DOWNLOADED -> RuntimeDiagnosis.Blocker.PACK_IN_PROGRESS;
                case DECLINED -> RuntimeDiagnosis.Blocker.PACK_DECLINED;
                case FAILED -> RuntimeDiagnosis.Blocker.PACK_FAILED;
                default -> RuntimeDiagnosis.Blocker.NONE;
            };
        }
        return new RuntimeDiagnosis.Pack(source,expected,version,state,loaded,blocker);
    }

    RuntimeDiagnosis.Instance inspectSingle(Player viewer, Catalog.Model model, DisplayPart part, String action,
                                            RuntimeDiagnosis.Scope scope) {
        var modelDetails=details.get(model.id());
        String backend=modelDetails==null?null:modelDetails.backend();
        var packet=part.group;
        var at=packet==null?part.real.getLocation():packet.at;
        var isolation=packet!=null && packet.restrictedAudience()?RuntimeDiagnosis.Isolation.PACKET:RuntimeDiagnosis.Isolation.PUBLIC;
        var representation = "ray".equals(backend) ? lab.modelcore.api.NativeDisplay.Representation.RAY : null;
        return RuntimeDiagnosis.inspect(viewer,model.id(),backend,action,scope,at,packet,List.of(part),this,isolation,
            RuntimeDiagnosis.Audience.UNKNOWN,representation,representation,RuntimeDiagnosis.Fallback.NONE,
            new lab.modelcore.api.RuntimeSupport(lab.modelcore.api.RuntimeSupport.Status.REQUIRES_NATIVE,
                "Native PARTS","Runtime controllers require a Native motion rig"), representation == null ? Set.of() : Set.of(representation));
    }

    boolean excluded(DisplayPart part,Player player) {
        return hidden.getOrDefault(part.getUniqueId(),Set.of()).contains(player.getUniqueId());
    }

    PackState state(Player player) { return state(player,current); }

    private PackState state(Player player,Delivery delivery) {
        if(delivery==null) return PackState.UNMANAGED;
        var receipt=states.get(player.getUniqueId());
        return receipt!=null && receipt.delivery==delivery && receipt.player==player ? receipt.state : PackState.WAITING;
    }

    // The catalog is published just before delivery during reload. Never pair the
    // previous delivery's LOADED state with a newly published pack on another region.
    boolean loaded(Player player, Published pack) {
        var delivery = current;
        return pack != null && delivery != null && pack.hash().equals(delivery.version())
            && RuntimeThreads.connected(plugin, player) && state(player) == PackState.LOADED && current == delivery;
    }

    boolean ready(Player player) {
        if(readiness!=null) return readiness.ready(player);
        return current == null || state(player) == PackState.LOADED;
    }
    ItemDisplay.ItemDisplayTransform itemContext() {
        return lab.modelcore.pack.PackTarget.parse(plugin.getServer().getMinecraftVersion()).fixed()
            ? ItemDisplay.ItemDisplayTransform.FIXED : ItemDisplay.ItemDisplayTransform.NONE;
    }

    DisplayPart single(org.bukkit.Location at,org.bukkit.inventory.ItemStack item,float scale,
                       java.util.function.Consumer<UUID> lost,java.util.function.Consumer<ItemDisplay> configure) {
        var transform=new org.bukkit.util.Transformation(new org.joml.Vector3f(),new org.joml.Quaternionf(),
            new org.joml.Vector3f(scale),new org.joml.Quaternionf());
        if(virtual!=null) {
            var group=virtual.create(at,(g,reason)->lost.accept(g.firstId()),null);
            var part=group.add(item,transform);
            group.track();
            return part;
        }
        var entity=at.getWorld().spawn(at,ItemDisplay.class,display->{
            display.setVisibleByDefault(false);
            display.setPersistent(false);
            display.setItemDisplayTransform(itemContext());
            display.setBillboard(org.bukkit.entity.Display.Billboard.FIXED);
            display.setItemStack(item);
            display.setTransformation(transform);
            configure.accept(display);
        });
        if(!entity.isValid()) throw new IllegalStateException("Display spawn cancelled");
        return new DisplayPart(entity);
    }

    void track(DisplayPart part) { track(part,false); }
    void track(DisplayPart part,boolean managed) {
        if(part.real==null) return;
        ItemDisplay display=part.real;
        displays.put(display.getUniqueId(), display);
        if(managed) {
            managedParts.add(display.getUniqueId());
            return;
        }
        // All managed displays are spawned hidden. There is no visibility state
        // to revoke while a player is still downloading the pack.
        for (Player player : plugin.getServer().getOnlinePlayers()) if (ready(player)) player.showEntity(plugin, display);
    }

    void forget(UUID id) { displays.remove(id); hidden.remove(id); managedParts.remove(id); }

    void managedVisibility(DisplayPart part,Player viewer,boolean visible) {
        if(!managedParts.contains(part.getUniqueId())) throw new IllegalStateException("Unmanaged display");
        if(visible) viewer.showEntity(plugin,part.real);
        else viewer.hideEntity(plugin,part.real);
    }

    void visible(DisplayPart part, Player player, boolean visible) {
        if(part.real==null) { part.group.visible(player,visible); return; }
        ItemDisplay display=part.real;
        var excluded = hidden.computeIfAbsent(display.getUniqueId(), ignored -> new HashSet<>());
        if (visible) excluded.remove(player.getUniqueId());
        else excluded.add(player.getUniqueId());
        refresh(player, display);
    }

    private void refresh(Player player, ItemDisplay entity) {
        if(managedParts.contains(entity.getUniqueId())) return;
        if (ready(player) && !hidden.getOrDefault(entity.getUniqueId(), Set.of()).contains(player.getUniqueId()))
            player.showEntity(plugin, entity);
        else player.hideEntity(plugin, entity);
    }

    boolean pendingCatalog() { var delivery=current; return delivery!=null && delivery.version()==null; }
    void waiting() { current = new Delivery(UUID.randomUUID(), null, null); }

    void deploy(Delivery next) {
        Delivery old = current;
        if (unchanged(next)) return;
        current = next;
        // A region can already have acknowledged the new external deployment.
        // Remove only receipts belonging to retired generations.
        states.entrySet().removeIf(entry -> entry.getValue().delivery!=next);
        if(trace && next!=null) {
            var url=next.request()==null?null:next.request().packs().getFirst().uri();
            plugin.getLogger().info("Pack deployment="+next.id()+" sha1="+next.version()
                +" origin="+(url==null?"external":url.getScheme()+"://"+url.getHost()));
        }
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (!RuntimeThreads.REGIONS) send(player, old);
            else RuntimeThreads.later(plugin, player, () -> {
                // Remove even the skipped generation's predecessor. Never send an obsolete pack.
                if (current == next) send(player, old);
                else if (old != null && old.request() != null) player.removeResourcePacks(old.id());
            });
        }
    }

    boolean unchanged(Delivery next) { return unchanged(current, next); }

    static boolean unchanged(Delivery old, Delivery next) {
        if (old == null || next == null || old.version() == null || !old.version().equals(next.version())) return false;
        var a=old.request();
        var b=next.request();
        if (a == null || b == null) return a == b;
        return a.required()==b.required() && Objects.equals(a.prompt(),b.prompt())
            && a.packs().getFirst().uri().equals(b.packs().getFirst().uri());
    }

    private void send(Player player, Delivery old) {
        var delivery=current;
        try {
            if(revoke!=null) revoke.accept(player);
            if(virtual!=null && !ready(player)) virtual.forget(player,true);
            for (ItemDisplay display : displays.values()) refresh(player, display);
            if (old != null && old.request() != null) player.removeResourcePacks(old.id());
            if (delivery==null || current!=delivery) return;
            if(delivery.request()==null) {
                // External confirmation can arrive on the player scheduler before
                // a queued deployment notification reaches the same connection.
                states.compute(player.getUniqueId(),(id,oldReceipt)->
                    current!=delivery || oldReceipt!=null && oldReceipt.delivery==delivery && oldReceipt.player==player
                        && oldReceipt.state==PackState.LOADED ? oldReceipt : new Receipt(player,delivery,PackState.WAITING));
                return;
            }
            var receipt=new Receipt(player,delivery,PackState.SENT);
            if(states.compute(player.getUniqueId(),(id,previous)->current==delivery?receipt:previous)!=receipt
                    || current!=delivery) return;
            if(trace) trace(player,delivery.id(),"SENT");
            player.sendResourcePacks(delivery.request());
        } catch (RuntimeException e) {
            if(delivery!=null && current==delivery) states.compute(player.getUniqueId(),(id,receipt)->
                current!=delivery || receipt!=null && receipt.player!=player?receipt:new Receipt(player,delivery,PackState.FAILED));
            plugin.getLogger().warning("Pack delivery failed for " + player.getUniqueId() + ": " + e.getClass().getSimpleName());
        }
    }

    boolean confirm(Player player, String version) {
        RuntimeThreads.requireEntity(player);
        var delivery=current;
        if (delivery == null || delivery.request() != null || delivery.version() == null || !delivery.version().equals(version)
                || !RuntimeThreads.connected(plugin, player)) return false;
        var receipt=states.get(player.getUniqueId());
        if(receipt!=null && receipt.player!=player) return false;
        return update(player,delivery,receipt,PackState.LOADED);
    }

    private boolean update(Player player,Delivery delivery,Receipt previous,PackState state) {
        boolean before=ready(player);
        var receipt=new Receipt(player,delivery,state);
        if(current!=delivery || states.compute(player.getUniqueId(),(id,old)->
                old==previous && current==delivery?receipt:old)!=receipt || current!=delivery) return false;
        if(before==ready(player)) return true;
        if(before && revoke!=null) revoke.accept(player);
        if(virtual!=null && before) virtual.forget(player,true);
        for (ItemDisplay display : displays.values()) refresh(player, display);
        return true;
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        Player player=event.getPlayer();
        RuntimeThreads.requireEntity(player);
        if(RuntimeThreads.REGIONS && !RuntimeThreads.connected(plugin,player)) return;
        states.remove(player.getUniqueId());
        if (virtual != null) virtual.joined(player);
        send(player,null);
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        Player player=event.getPlayer();
        RuntimeThreads.requireEntity(player);
        preferences.forget(player);
        states.computeIfPresent(player.getUniqueId(),(ignored,old)->old.player==player?null:old);
        if(revoke!=null) revoke.accept(player);
        if(virtual!=null) virtual.quit(player);
    }
    @EventHandler public void respawn(PlayerRespawnEvent event) {
        RuntimeThreads.requireEntity(event.getPlayer());
        if(revoke!=null) revoke.accept(event.getPlayer());
        if(virtual!=null) virtual.forget(event.getPlayer(),true);
    }
    @EventHandler public void changedWorld(PlayerChangedWorldEvent event) {
        RuntimeThreads.requireEntity(event.getPlayer());
        if(revoke!=null) revoke.accept(event.getPlayer());
        if(virtual!=null) virtual.forget(event.getPlayer(),true);
    }

    @EventHandler public void status(PlayerResourcePackStatusEvent event) {
        Player player = event.getPlayer();
        RuntimeThreads.requireEntity(player);
        if (RuntimeThreads.REGIONS && !RuntimeThreads.connected(plugin, player)) return;
        var previous=states.get(player.getUniqueId());
        if(previous==null || previous.player!=player || previous.delivery!=current) {
            if(trace) trace(player,event.getID(),"IGNORED_RETIRED");
            return;
        }
        PackState state=transition(previous.delivery,previous.state,event.getID(),event.getStatus());
        boolean changed=previous.state!=state && update(player,previous.delivery,previous,state);
        if(trace) trace(player,event.getID(),event.getStatus()+" "+previous.state+" -> "+(changed?state:"unchanged"));
    }

    private void trace(Player player,UUID id,String detail) {
        plugin.getLogger().info("Pack request="+id+" connection="+Integer.toHexString(System.identityHashCode(player))
            +" status="+detail);
    }

    static PackState transition(Delivery current, PackState previous, UUID id, Status status) {
        if (current == null || current.request() == null || !current.id().equals(id) || previous == null
                || previous == PackState.DECLINED || previous == PackState.FAILED) return previous;
        PackState state = switch (status) {
            case ACCEPTED -> PackState.DOWNLOADING;
            case DOWNLOADED -> PackState.DOWNLOADED;
            case SUCCESSFULLY_LOADED -> PackState.LOADED;
            case DECLINED -> PackState.DECLINED;
            default -> PackState.FAILED;
        };
        if (previous == PackState.LOADED && state != PackState.FAILED && state != PackState.DECLINED) return previous;
        if (previous == PackState.DOWNLOADED && state == PackState.DOWNLOADING) return previous;
        return state;
    }

    void close() {
        preferences.clear();
        if(virtual!=null) virtual.close();
        displays.clear();
        managedParts.clear();
        hidden.clear();
        if(RuntimeThreads.REGIONS) {
            // The plugin is disabling. No player scheduler can be relied on here.
            current=null;
            states.clear();
            return;
        }
        deploy(null);
    }
}

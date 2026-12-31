package lab.modelcore;

import java.util.List;
import java.util.UUID;
import lab.modelcore.api.DisplayAnimation;
import lab.modelcore.api.EntityAttachment;
import lab.modelcore.api.Locomotion;
import lab.modelcore.api.ModelCoreService;
import lab.modelcore.api.ModelDisplay;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/** World previews share the same transport and pack gating as public API displays. */
final class WorldPreview implements Listener {
    static final int LIMIT = 16;
    static final float MIN_SCALE = .1f, MAX_SCALE = 16;
    private final NamespacedKey key;

    /** Fallback for catalogs without a full bounds report. */
    static float range(double blocks, float scale) {
        return Math.clamp(blocks == 0 ? scale : (float) Math.max(1, blocks) * scale / 4, 1, 4);
    }

    static float scale(float value) {
        if (!Float.isFinite(value) || value < MIN_SCALE || value > MAX_SCALE) {
            throw new IllegalArgumentException("scale must be between " + MIN_SCALE + " and " + MAX_SCALE);
        }
        return value;
    }

    private final PackPublisher packs;
    private final Plugin plugin;
    private final NativeDisplays nativeDisplays;
    private static String previewKey(UUID player) { return "preview:"+player; }
    private record Preview(UUID owner, DisplayPart display, Catalog.Model model,
                           lab.modelcore.api.DisplayAnimation choice, long start, long next) {}
    private final java.util.Map<UUID, Preview> active = new java.util.HashMap<>();
    private final java.util.Map<UUID, List<ModelDisplay>> followers = new java.util.HashMap<>();
    private int sweep;

    WorldPreview(Plugin plugin, PackPublisher packs,NativeDisplays nativeDisplays) {
        this.plugin=plugin;
        this.nativeDisplays=nativeDisplays;
        key = new NamespacedKey(plugin, "world_preview");
        this.packs = packs;
    }

    static ItemStack item(Catalog.Model model, WorldTag tag) {
        ItemStack stack = ItemStack.of(Material.PAPER);
        stack.editMeta(meta -> {
            meta.setItemModel(NamespacedKey.fromString(model.itemModel().asString()));
            var data = meta.getCustomModelDataComponent();
            data.setColors(List.of(Color.fromRGB(tag.encode())));
            meta.setCustomModelDataComponent(data);
        });
        return stack;
    }

    private boolean atLimit(UUID player) {
        var attached=followers.get(player);
        if(attached!=null) attached.removeIf(display->!display.isAlive());
        return displays(player).size()+nativeDisplays.previews(previewKey(player))+
            (attached==null?0:attached.size())>=LIMIT;
    }

    boolean follow(ModelCoreService api,Player player,Catalog.Model model,int clip,int walk,float scale) {
        UUID id=player.getUniqueId();
        if(atLimit(id)) return false;
        var offset=new EntityAttachment(1.5,0,0,false,1);
        var display=walk<0
            ? api.attach(plugin,player,model.id(),ModelDisplay.Renderer.CATALOG,DisplayAnimation.looping(clip),scale,offset)
            : api.attach(plugin,player,model.id(),ModelDisplay.Renderer.CATALOG,
                new Locomotion(model.clips().get(clip),model.clips().get(walk)),scale,offset);
        followers.computeIfAbsent(id,ignored->new java.util.ArrayList<>()).add(display);
        return true;
    }

    /** In front of the player at foot height. Source +Z faces them, the side a GUI shows at yaw 0. False at the limit. */
    boolean place(Player player, Catalog.Model model, int clip, int speed, float scale,
                  lab.modelcore.compiler.NativeRig rig) {
        var owner=previewKey(player.getUniqueId());
        if (atLimit(player.getUniqueId())) return false;
        double turn = Math.toRadians(player.getYaw());
        double distance = 2 + Math.min(12, Math.max(1, model.blocks()) * scale);
        Location at = player.getLocation().add(-Math.sin(turn) * distance, 0, Math.cos(turn) * distance);
        at.setRotation(Location.normalizeYaw(player.getYaw() + 180), 0);
        // Report an unavailable destination before creating a carrier or reserving a rig.
        if (packs.virtual != null && !PacketDisplays.loaded(at))
            throw new IllegalStateException("目标区块尚未加载，请靠近展示位置后重试。");
        long start = at.getWorld().getGameTime();
        WorldTag tag = WorldTag.at(at.getWorld().getGameTime(), clip, speed, WorldTag.LOOP);
        var choice = new lab.modelcore.api.DisplayAnimation(clip,
            java.util.Arrays.stream(lab.modelcore.api.DisplayAnimation.Speed.values())
                .filter(v -> v.factor() == tag.factor()).findFirst().orElseThrow(),
            speed == WorldTag.PAUSED ? lab.modelcore.api.DisplayAnimation.Playback.DEFAULT
                : lab.modelcore.api.DisplayAnimation.Playback.LOOP, 0);
        if(rig!=null) {
            nativeDisplays.place(owner,plugin,at,model,rig,choice,scale);
            return true;
        }
        long next=PlaybackMath.carrier(ApiBridge.animationInfo(model,clip),choice,start,start).next();
        var entity=packs.single(at,item(model,tag),scale,active::remove,display->
            display.getPersistentDataContainer().set(key,PersistentDataType.STRING,player.getUniqueId().toString()));
        try {
            active.put(entity.getUniqueId(), new Preview(player.getUniqueId(), entity, model, choice, start, next));
            packs.bounds(entity, model, scale);
            if(entity.group!=null) {
                entity.group.model(model.id());
                entity.group.items(packs.selector(model.id(),()->-1));
            }
            packs.track(entity);
            return true;
        } catch(RuntimeException | Error error) {
            active.remove(entity.getUniqueId());
            packs.forget(entity.getUniqueId());
            entity.remove();
            throw error;
        }
    }

    void tick() {
        // An invalid destination or a world change may retire the attachment without a player quit.
        if(!followers.isEmpty() && ++sweep>=20) {
            sweep=0;
            followers.values().removeIf(list->{
                list.removeIf(display->!display.isAlive());
                return list.isEmpty();
            });
        }
        for (var entry : active.entrySet()) {
            Preview p = entry.getValue();
            if (p.next == Long.MAX_VALUE) continue;
            long now = p.display.getWorld().getGameTime();
            if (now < p.next) continue;
            var wire = PlaybackMath.carrier(ApiBridge.animationInfo(p.model, p.choice.animation()), p.choice, p.start, now);
            p.display.setItemStack(item(p.model, wire.tag()));
            entry.setValue(new Preview(p.owner, p.display, p.model, p.choice, p.start, wire.next()));
        }
    }

    @EventHandler public void removed(org.bukkit.event.entity.EntityRemoveEvent event) {
        if (packs.virtual != null) return;
        var id = event.getEntity().getUniqueId();
        if (active.remove(id) != null) packs.forget(id);
    }

    void diagnosisIds(java.util.Set<String> models, List<String> ids, int limit) {
        for (var entry : active.entrySet()) {
            if (ids.size() >= limit) return;
            var preview = entry.getValue();
            if (models.contains(preview.model.id()) && preview.display.isValid())
                ids.add(RuntimeDiagnosis.selector(entry.getKey()));
        }
    }

    RuntimeDiagnosis.Instance diagnose(Player viewer, java.util.Set<String> models, String instance) {
        for (var entry : active.entrySet()) {
            var preview = entry.getValue();
            if (models.contains(preview.model.id()) && RuntimeDiagnosis.selects(entry.getKey(), instance) && preview.display.isValid())
                return packs.inspectSingle(viewer, preview.model, preview.display,
                    ApiBridge.animationInfo(preview.model, preview.choice.animation()).name(), RuntimeDiagnosis.Scope.WORLD);
        }
        return null;
    }

    private List<DisplayPart> displays(UUID owner) {
        return active.values().stream().filter(p -> owner == null || owner.equals(p.owner)).map(Preview::display).toList();
    }

    void withdraw(java.util.Set<String> ids) {
        for(var preview:List.copyOf(active.values())) if(ids.contains(preview.model.id())) {
            var part=preview.display;
            active.remove(part.getUniqueId());
            packs.forget(part.getUniqueId());
            part.remove();
        }
        followers.values().removeIf(list->{ list.removeIf(d->!d.isAlive()); return list.isEmpty(); });
    }

    int clear(UUID owner) {
        var found=displays(owner);
        for(var part:found) {
            active.remove(part.getUniqueId());
            packs.forget(part.getUniqueId());
            part.remove();
        }
        int removed=found.size()+nativeDisplays.clearPreviews(owner==null?null:previewKey(owner));
        for(var player:owner==null?List.copyOf(followers.keySet()):List.of(owner)) {
            var attached=followers.remove(player);
            if(attached!=null) for(var display:attached) if(display.isAlive()) {
                display.remove();
                removed++;
            }
        }
        return removed;
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        clear(event.getPlayer().getUniqueId());
    }
}

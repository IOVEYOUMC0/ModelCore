package lab.modelcore;

import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.api.MenuPreview.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.Plugin;

/** Main-thread only. A handle and a chest have a 1:1 lifetime. No player scanning or ticking. */
final class MenuPreviews implements Listener {
    private final Plugin plugin;
    private final Map<UUID,Session> active=new HashMap<>();
    private final Map<Inventory,Session> inventoryOwners=new IdentityHashMap<>();
    private final Set<UUID> opening=new HashSet<>();
    private boolean registered,retired,withdrawing;
    private long generation;

    MenuPreviews(Plugin plugin) { this.plugin=plugin; }

    Optional<MenuPreview> open(ModelCoreServiceImpl.Snapshot snapshot,Plugin owner,Player viewer,
                               Page page,ModelAccessProvider access,Factory factory) {
        UUID id=viewer.getUniqueId();
        if(!ready(snapshot,owner,viewer) || !opening.add(id)) return Optional.empty();
        try {
            long token=generation;
            var previous=active.get(id);
            var before=viewer.getOpenInventory().getTopInventory();
            var modules=snapshot.displays()==null?RuntimeModules.DEFAULTS:snapshot.displays().modules();
            if(!modules.on(RuntimeModules.Key.LOOKS) && (!page.appearance().equals(ViewerAppearance.action(""))
                        || page.panels().stream().anyMatch(p->!p.appearance().equals(ViewerAppearance.action(""))))
                    || !modules.on(RuntimeModules.Key.MOUNTS) && !page.items().isEmpty()) return Optional.empty();
            var mode=snapshot.packs().preferences.mode(viewer);
            // A bitmap cannot represent a set of cropped moving panels. Never stack them at one position.
            if(mode==RenderPlan.Mode.COMPATIBILITY && !page.panels().isEmpty()) return Optional.empty();
            var renderer=new MenuRenderer(snapshot,page,mode);
            var render=renderer.render();
            if(render.portrait()==Mode.UNAVAILABLE && render.cards().stream().noneMatch(m->m!=Mode.UNAVAILABLE))
                return Optional.empty();
            for(String key:renderer.required()) if(!access.allowed(viewer,key)) return Optional.empty();
            if(token!=generation || !ready(snapshot,owner,viewer) || previous!=active.get(id)
                    || before!=viewer.getOpenInventory().getTopInventory()) return Optional.empty();
            var chest=Objects.requireNonNull(factory.create(render));
            // Six-row custom containers only. Never put visual equipment in a physical double chest.
            if(chest.getSize()!=54 || chest.getLocation()!=null || !chest.getViewers().isEmpty()
                    || inventoryOwners.containsKey(chest) || chest==before)
                throw new IllegalArgumentException("Create a private, unopened 54-slot chest for each page");
            if(token!=generation || !ready(snapshot,owner,viewer) || previous!=active.get(id)
                    || before!=viewer.getOpenInventory().getTopInventory()) return Optional.empty();
            for(int slot:render.icons().values()) if(chest.getItem(slot)!=null)
                throw new IllegalArgumentException("Preview slot already occupied: "+slot);
            if(!registered) {
                try {
                    plugin.getServer().getPluginManager().registerEvents(this,plugin);
                    registered=true;
                } catch(RuntimeException | Error e) {
                    HandlerList.unregisterAll(this);
                    throw e;
                }
            }
            var next=new Session(snapshot,owner,viewer,page,access,factory,render,chest,renderer.required(),mode);
            inventoryOwners.put(chest,next);
            try {
                if(viewer.openInventory(chest)==null || token!=generation || !ready(snapshot,owner,viewer)
                        || !next.visible() || inventoryOwners.get(chest)!=next) return Optional.empty();
                // Wait for open-event cancellation and reentrant close handlers before installing icons.
                var items=page.items();
                for(var entry:render.icons().entrySet()) {
                    if(chest.getItem(entry.getValue())!=null)
                        throw new IllegalStateException("Preview slot occupied during inventory open");
                    chest.setItem(entry.getValue(),items.get(entry.getKey()));
                    next.installed.add(entry.getValue());
                }
                if(previous!=null) previous.detach();
                active.put(id,next);
                if(snapshot.packs().costs.active()) {
                    var costs=snapshot.packs().costs;
                    costs.row(next.costKey()).add(SceneCosts.Metric.UPDATES,1);
                }
                return Optional.of(next);
            } finally {
                if(active.get(id)!=next) next.dismiss();
            }
        } finally { opening.remove(id); unregisterIfIdle(); }
    }

    private void unregisterIfIdle() {
        if(registered && opening.isEmpty() && inventoryOwners.isEmpty()) {
            HandlerList.unregisterAll(this);
            registered=false;
        }
    }
    void sampleCosts(SceneCosts costs) {
        for(var session:active.values()) costs.sample(session.costKey(),1,0);
    }
    boolean listening() {
        return registered;
    }

    private boolean ready(ModelCoreServiceImpl.Snapshot s,Plugin owner,Player viewer) {
        return !retired && !withdrawing && owner.isEnabled() && s.packs()!=null
            && StandalonePreviews.ready(viewer,s.packs());
    }

    void withdraw(Set<String> ids) {
        generation++;
        for(var session:List.copyOf(inventoryOwners.values()))
            if(!Collections.disjoint(session.models,ids)) session.dismiss();
    }
    void withdraw() {
        generation++;
        withdrawing=true;
        try {
            if(registered) {
                HandlerList.unregisterAll(this);
                registered=false;
            }
            for(var session:List.copyOf(inventoryOwners.values())) session.dismiss();
        } finally { withdrawing=false; }
    }
    void retire() { retired=true; withdraw(); }

    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void opened(InventoryOpenEvent event) {
        var session=inventoryOwners.get(event.getInventory());
        if(session!=null && session.viewer!=event.getPlayer()) event.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST)
    public void click(InventoryClickEvent event) {
        var session=inventoryOwners.get(event.getView().getTopInventory());
        if(session!=null && session.guard!=null) {
            var guard=session.guard;
            int slot=event.getRawSlot();
            boolean top=slot>=0 && slot<54;
            if(top || guard.layout.backpack()==ReadOnlyMenu.Backpack.LOCKED
                    || event.getAction()==InventoryAction.MOVE_TO_OTHER_INVENTORY
                    || event.getAction()==InventoryAction.COLLECT_TO_CURSOR) {
                boolean primary=!event.isCancelled() && event.getClick()==ClickType.LEFT;
                event.setCancelled(true);
                if(primary && session.viewer==event.getWhoClicked() && guard.layout.buttons().contains(slot))
                    guard.offer(slot);
            }
            return;
        }
        // A shift-click from the player's inventory could merge a real stack into an icon.
        if(session!=null && !session.installed.isEmpty() && (session.installed.contains(event.getRawSlot())
                || event.getRawSlot()>=54 && event.getAction()==InventoryAction.MOVE_TO_OTHER_INVENTORY
                || event.getAction()==InventoryAction.COLLECT_TO_CURSOR)) event.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST)
    public void drag(InventoryDragEvent event) {
        var session=inventoryOwners.get(event.getView().getTopInventory());
        if(session!=null && session.guard!=null && (session.guard.layout.backpack()==ReadOnlyMenu.Backpack.LOCKED
                || event.getRawSlots().stream().anyMatch(slot->slot<54))) event.setCancelled(true);
        if(session!=null && !Collections.disjoint(session.installed,event.getRawSlots())) event.setCancelled(true);
    }
    @EventHandler public void closed(InventoryCloseEvent event) {
        var session=inventoryOwners.get(event.getInventory());
        if(session!=null && session.viewer==event.getPlayer()) session.detach();
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        var session=active.get(event.getPlayer().getUniqueId());
        if(session!=null && session.viewer==event.getPlayer()) session.detach();
    }
    // Let PackPublisher resolve the receipt first. An unrelated pack or an old
    // connection must not close a still-ready page on the current connection.
    @EventHandler(priority=EventPriority.MONITOR)
    public void packStatus(PlayerResourcePackStatusEvent event) {
        var viewer=event.getPlayer();
        var session=active.get(viewer.getUniqueId());
        if(session!=null && session.viewer==viewer && !session.snapshot.packs().ready(viewer))
            session.dismiss();
    }
    @EventHandler public void disabled(PluginDisableEvent event) {
        for(var session:List.copyOf(inventoryOwners.values())) if(session.owner==event.getPlugin()) session.dismiss();
    }

    static ReadOnlyMenu guard(MenuPreview handle,ReadOnlyMenu.Layout layout,ReadOnlyMenu.Button buttons,Runnable closed) {
        var session=(Session)handle;
        if(!Collections.disjoint(layout.buttons(),session.installed)) {
            session.close();
            throw new IllegalArgumentException("Buttons overlap the model's item icons");
        }
        return session.guard=new Guard(session,layout,buttons,closed);
    }

    private static final class Guard implements ReadOnlyMenu {
        private Session active;
        private final Layout layout;
        private final Button buttons;
        private final Runnable closed;
        private final int[] queue=new int[32];
        private org.bukkit.scheduler.BukkitTask task;
        private int count;
        private boolean closing,replacing,released;
        private long dropped;
        Guard(Session active,Layout layout,Button buttons,Runnable closed) {
            this.active=active;
            this.layout=layout;
            this.buttons=buttons;
            this.closed=closed;
        }
        @Override public boolean isOpen() { return !released && active.isOpen(); }
        @Override public Inventory inventory() { return active.inventory; }
        @Override public Page page() { return active.page; }
        @Override public Render render() { return active.render; }
        @Override public long dropped() { return dropped; }
        void offer(int slot) {
            if(released || closing || replacing) return;
            if(slot==layout.close()) { closing=true; count=0; }
            else if(count==queue.length) { dropped++; return; }
            else queue[count++]=slot;
            if(task==null) {
                var owner=active.owner;
                task=owner.getServer().getScheduler().runTask(owner,this::drain);
            }
        }
        private void drain() {
            task=null;
            if(released) return;
            if(closing || !isOpen()) { close(); return; }
            var expected=active;
            var page=page();
            int pending=count;
            count=0;
            try {
                for(int i=0;i<pending && active==expected && !released;i++)
                    page=Objects.requireNonNull(buttons.press(page,queue[i]),"Button returned a null page");
                if(!released && active==expected && !expected.matches(page)) update(page);
            } catch(RuntimeException | Error error) { close(); throw error; }
        }
        @Override public boolean update(Page page) {
            if(replacing || closing || !isOpen()) return false;
            replacing=true;
            try {
                var next=active.update(page);
                if(next.isEmpty() || released) {
                    next.ifPresent(MenuPreview::close);
                    close();
                    return false;
                }
                active=(Session)next.get();
                if(!Collections.disjoint(layout.buttons(),active.installed))
                    throw new IllegalArgumentException("Buttons overlap the model's item icons");
                active.guard=this;
                return true;
            } catch(RuntimeException | Error bad) { close(); throw bad; }
            finally { replacing=false; }
        }
        private void detach(Session session) {
            if(!replacing && active==session) release();
        }
        private void release() {
            if(released) return;
            released=true;
            count=0;
            if(task!=null) { task.cancel(); task=null; }
            try { closed.run(); }
            catch(RuntimeException | LinkageError bad) {
                active.owner.getLogger().warning("Menu close callback failed: "+bad);
            }
        }
        @Override public void close() {
            ExternalDisplays.requireMain();
            if(released) return;
            try { active.close(); } finally { release(); }
        }
    }

    private final class Session implements MenuPreview {
        final ModelCoreServiceImpl.Snapshot snapshot;
        final Plugin owner;
        final Player viewer;
        final Page page;
        final ModelAccessProvider access;
        final Factory factory;
        final Render render;
        final Inventory inventory;
        final Set<String> models;
        final RenderPlan.Mode mode;
        Guard guard;
        final List<Integer> installed=new ArrayList<>();

        Session(ModelCoreServiceImpl.Snapshot snapshot,Plugin owner,Player viewer,Page page,ModelAccessProvider access,
                Factory factory,Render render,Inventory inventory,Set<String> models,RenderPlan.Mode mode) {
            this.snapshot=snapshot;
            this.owner=owner;
            this.viewer=viewer;
            this.page=page;
            this.access=access;
            this.factory=factory;
            this.render=render;
            this.inventory=inventory;
            this.models=models;
            this.mode=mode;
        }
        private SceneCosts.Key cost;
        SceneCosts.Key costKey() {
            if(cost==null) cost=new SceneCosts.Key(owner.getName(),page.appearance().model().isEmpty()
                ?page.modelId():page.appearance().model(),render.portrait().name().toLowerCase(Locale.ROOT),"menu");
            return cost;
        }
        boolean visible() {
            if(!viewer.isOnline() || viewer.getOpenInventory().getTopInventory()!=inventory) return false;
            var users=inventory.getViewers();
            return users.size()==1 && users.getFirst()==viewer;
        }
        @Override public Page page() { return page; }
        @Override public Render render() { return render; }
        @Override public Inventory inventory() { return inventory; }
        @Override public boolean isOpen() {
            ExternalDisplays.requireMain();
            return active.get(viewer.getUniqueId())==this && ready(snapshot,owner,viewer) && visible();
        }
        boolean matches(Page next) {
            return next.equals(page) && mode==snapshot.packs().preferences.mode(viewer);
        }
        @Override public Optional<MenuPreview> update(Page next) {
            if(!isOpen()) return Optional.empty();
            if(matches(next)) {
                for(var id:models) if(!access.allowed(viewer,id)) { close(); return Optional.empty(); }
                return isOpen()?Optional.of(this):Optional.empty();
            }
            return open(snapshot,owner,viewer,next,access,factory);
        }
        void detach() {
            active.remove(viewer.getUniqueId(),this);
            if(!inventoryOwners.remove(inventory,this)) return;
            for(int slot:installed) inventory.clear(slot);
            installed.clear();
            unregisterIfIdle();
            if(guard!=null) guard.detach(this);
        }
        void dismiss() {
            if(inventoryOwners.get(inventory)!=this) return;
            detach();
            if(viewer.isOnline() && viewer.getOpenInventory().getTopInventory()==inventory) viewer.closeInventory();
        }
        @Override public void close() {
            ExternalDisplays.requireMain();
            if(active.get(viewer.getUniqueId())==this) dismiss();
        }
    }
}

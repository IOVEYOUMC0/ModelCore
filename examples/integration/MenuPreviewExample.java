package example;

import java.util.*;
import lab.modelcore.api.*;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.Plugin;

/** Register one listener with the caller's plugin. The caller owns buttons and authorization. */
public final class MenuPreviewExample implements Listener {
    private final Map<UUID,MenuPreview> pages=new HashMap<>();
    private final Plugin owner;
    private final ModelAccessProvider access;

    public MenuPreviewExample(Plugin owner,ModelAccessProvider access) {
        this.owner=owner;
        this.access=access;
        owner.getServer().getPluginManager().registerEvents(this,owner);
    }

    public boolean select(Player viewer,ViewerAppearance appearance,Map<String,ItemStack> equipment) {
        return open(viewer,new MenuPreview.Page("post_fox")
            .gallery(MenuPreview.Layout.LEFT,MenuPreview.Strategy.SELECTED_DYNAMIC,
                List.of("post_fox","brass_skiff","tide_coffer","trail_rover"))
            .tryOn(appearance,equipment));
    }

    public boolean recipe(Player viewer,ModelParameters parameters) {
        var frame=parameters.frame();
        return open(viewer,new MenuPreview.Page(frame.modelId()).frame(frame)
            .camera(MenuPreview.Camera.PRODUCT));
    }

    private boolean open(Player viewer,MenuPreview.Page page) {
        var service=owner.getServer().getServicesManager().load(ModelCoreService.class);
        if(service==null || !service.features().contains(ModelCoreService.Feature.MENU_PREVIEW)) return false;
        var next=service.openMenuPreview(owner,viewer,page,access,this::chest);
        next.ifPresent(handle->pages.put(viewer.getUniqueId(),handle));
        return next.isPresent();
    }

    private Inventory chest(MenuPreview.Render render) {
        Inventory inventory=owner.getServer().createInventory(null,54,render.title());
        if(!render.icons().containsValue(50)) inventory.setItem(50,new ItemStack(Material.ARROW));
        if(!render.icons().containsValue(51)) inventory.setItem(51,new ItemStack(Material.SPYGLASS));
        if(!render.icons().containsValue(52)) inventory.setItem(52,new ItemStack(Material.CLOCK));
        if(!render.icons().containsValue(53)) inventory.setItem(53,new ItemStack(Material.BARRIER));
        return inventory;
    }

    private MenuPreview current(InventoryEvent event,UUID id) {
        var current=pages.get(id);
        return current!=null && event.getInventory()==current.inventory()?current:null;
    }
    @EventHandler public void drag(InventoryDragEvent event) {
        if(current(event,event.getWhoClicked().getUniqueId())!=null) event.setCancelled(true);
    }
    @EventHandler public void close(InventoryCloseEvent event) {
        var id=event.getPlayer().getUniqueId();
        var handle=current(event,id);
        if(handle!=null) pages.remove(id,handle);
    }
    @EventHandler(ignoreCancelled=true) public void click(InventoryClickEvent event) {
        var id=event.getWhoClicked().getUniqueId();
        var handle=current(event,id);
        if(handle==null) return;
        event.setCancelled(true);
        int slot=event.getRawSlot();
        if(slot<0 || slot>=54 || handle.render().icons().containsValue(slot)) return;
        owner.getServer().getScheduler().runTask(owner,()->{
            if(!handle.isOpen()) return;
            if(slot==53) { handle.close(); return; }
            var page=handle.page();
            MenuPreview.Page next=switch(slot) {
                case 50 -> page.turn(22.5);
                case 51 -> page.zoom(1.2);
                case 52 -> page.choices().isEmpty()?null:page.play("idle");
                default -> {
                    int column=slot%9-5,card=(slot/18)*2+column/2;
                    if(column<0 || slot>=36 || card>=page.choices().size()) yield null;
                    yield new MenuPreview.Page(page.choices().get(card))
                        .gallery(page.layout(),page.strategy(),page.choices());
                }
            };
            if(next!=null) handle.update(next).ifPresent(replacement->pages.put(id,replacement));
        });
    }
}

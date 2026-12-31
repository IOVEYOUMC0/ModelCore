package example;

import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.api.Components.*;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;

/** Optional, read-only inspector for the default trail_rover blueprint. */
public final class SceneInspector extends JavaPlugin implements Listener {
    static final String MODEL="trail_rover";
    private final Map<UUID,View> views=new HashMap<>();
    private ModelCoreService api;

    public static final class Panel {
        static final List<String> GROUPS=List.of("door","interior","wheels","all");
        static final Map<String,List<String>> TAGS=Map.of(
            "door",List.of("door_l"),"interior",List.of("interior"),
            "wheels",List.of("wheel_fl","wheel_fr","wheel_rl","wheel_rr"),"all",List.of("rover_root"));
        final Index index;
        int page;
        boolean labels,spin,combined,focused,inset;
        String model=MODEL,profileOverride="";
        int step;
        List<String> profiles=List.of("fit","marker","accent","accent_marker","inset");
        String filter="all";
        String label;
        Query selection;
        Style style=Style.TINT;
        double phase=0,yaw=292.5,zoom=1;
        public Panel(Index index,String tag) {
            this.index=index;
            selectTag(tag);
        }
        public void selectTag(String tag) {
            selection=Query.tag(tag,TAGS);
            index.resolve(selection);
            label=tag;
            page=0;
        }
        public void selectNode(String key) {
            selection=Query.exact(key);
            int i=index.resolve(selection).nextSetBit(0);
            label=index.paths().get(i);
        }
        public List<Integer> rows() {
            var ids=index.resolve(Query.tag(filter,TAGS)).stream().boxed().toList();
            int first=Math.min(page*8,ids.size());
            return ids.subList(first,Math.min(first+8,ids.size()));
        }
        public void click(int slot) {
            int row=slot/9,column=slot%9;
            if(column>=5 && row<2) {
                var ids=rows();
                int i=row*4+column-5;
                if(i<ids.size()) selectNode(index.nodes().get(ids.get(i)).key());
                return;
            }
            if(row==2 && column>=5) { selectTag(GROUPS.get(column-5)); style=Style.TINT; return; }
            switch(slot) {
                case 32 -> page=Math.max(0,page-1);
                case 33 -> { if(rows().size()==8) { page++; if(rows().isEmpty()) page--; } }
                case 34 -> { page=0; filter=GROUPS.get((GROUPS.indexOf(filter)+1)%4); }
                case 35 -> { labels=spin=combined=focused=inset=false; profileOverride=""; step=0; yaw=292.5; zoom=1; style=Style.NONE; phase=0; }
                case 41 -> style=Style.TINT;
                case 42 -> style=Style.DIM;
                case 43 -> style=Style.ISOLATE;
                case 44 -> { combined=style==Style.OUTLINE && !combined; style=Style.OUTLINE; }
                case 45 -> yaw-=22.5;
                case 46 -> yaw+=22.5;
                case 47 -> zoom=zoom<1.4?Math.sqrt(2):1;
                case 48 -> phase=phase<0?0:phase==1?-1:phase+.5;
                case 52 -> labels=!labels;
                case 49 -> style=Style.EXPLODE;
                case 50 -> focused=!focused;
                case 51 -> spin=!spin;
                default -> {}
            }
        }
        public boolean advance() {
            int end=focused?7:0;
            if(end==step) return false;
            step+=Integer.signum(end-step);
            return true;
        }
        public MenuPreview.Page preview() {
            var base=new MenuPreview.Page(model).camera(new MenuPreview.Camera(yaw,20,zoom,spin));
            base=phase<0?base.play("door_left"):base.frame(new ModelParameters.Frame(model,"door_left",phase,Map.of(),List.of()));
            if(style!=Style.NONE) base=base.highlight(selection,style);
            boolean accent=combined && style==Style.OUTLINE;
            String profile=labels?(accent?"accent_marker":"marker"):accent?"accent":inset?"inset":"fit";
            if(!profileOverride.isEmpty() && !labels) profile=profileOverride;
            if(!profiles.contains(profile)) return base;
            base=base.viewport(profile);
            if((labels || step!=0) && index.mask(selection)!=0) base=base.focus(selection,step/7.);
            return base;
        }
    }

    @Override public void onEnable() {
        api=Objects.requireNonNull(getServer().getServicesManager().load(ModelCoreService.class));
        getServer().getPluginManager().registerEvents(this,this);
    }
    @Override public void onDisable() {
        for(var v:List.copyOf(views.values())) v.close();
    }
    @Override public boolean onCommand(CommandSender sender,Command command,String alias,String[] args) {
        if(!(sender instanceof Player p)) return false;
        String tag=args.length==0?"door":args[0];
        boolean visual=tag.startsWith("@");
        if(!visual && !Panel.GROUPS.contains(tag)) return false;
        if(args.length>3 || args.length==3 && !args[2].equals("two")) return false;
        inspect(p,visual?"door":tag,visual?tag:null,"",args.length>1?args[1]:"",args.length==3);
        return true;
    }

    /** Optional entry for a host plugin. It owns the returned binding until the host is retired. */
    public PartInteractions.Binding bind(Entity host,NativeDisplay model,List<PartRegion> regions) {
        if(!model.modelId().equals(MODEL+".native") && !model.modelId().equals(MODEL))
            throw new IllegalArgumentException("Expected "+MODEL);
        var ids=new HashMap<String,String>();
        for(var r:regions) {
            if(r.node().isBlank()) throw new IllegalArgumentException("Expected named region");
            ids.put(r.id(),r.node());
        }
        return api.partInteractions().orElseThrow().bind(this,host,model,regions,5,
            (p,part)->allowed(p,MODEL),hit->inspect(hit.player(),"all",ids.get(hit.partId()),
                "world LOD "+model.geometry(hit.player()).level(),"",false));
    }
    private boolean allowed(Player p,String id) {
        return (MODEL.equals(id) || id.equals("trail_lab")) && p.hasPermission("sceneinspector.use") && p.hasPermission("modelcore.preview");
    }
    private void inspect(Player p,String tag,String key,String lod,String profile,boolean twoWay) {
        if(!allowed(p,MODEL)) { p.sendMessage("Requires sceneinspector.use and modelcore.preview"); return; }
        var previous=views.get(p.getUniqueId());
        if(previous!=null) previous.close();
        try {
            var model=profile.isEmpty() || profile.equals("inset")?MODEL:"trail_lab";
            var details=api.details(model).orElseThrow(()->new IllegalArgumentException("Missing "+model));
            var panel=new Panel(details.components(),tag);
            if(twoWay) panel.style=Style.OUTLINE_TWO;
            panel.model=model;
            panel.profiles=details.menuViewports();
            if(!profile.isEmpty() && !panel.profiles.contains(profile))
                throw new IllegalArgumentException("No profile "+profile+" in "+model);
            panel.inset=profile.equals("inset");
            if(!panel.inset) panel.profileOverride=profile;
            if(key!=null) panel.selectNode(key);
            var view=new View(p,panel,lod);
            views.put(p.getUniqueId(),view);
            view.show();
        } catch(IllegalArgumentException | NoSuchElementException e) {
            p.sendMessage("Install the matching trail_rover component catalog and pack. "+e.getMessage());
        }
    }

    private final class View {
        final Player player;
        final Panel panel;
        final String lod;
        MenuPreview menu;
        boolean replacing;
        org.bukkit.scheduler.BukkitTask transition;
        View(Player player,Panel panel,String lod) { this.player=player; this.panel=panel; this.lod=lod; }
        void button(Inventory inv,int slot,Material icon,String label,String... lore) {
            var item=new ItemStack(icon);
            var meta=item.getItemMeta();
            meta.displayName(Component.text(label));
            meta.lore(Arrays.stream(lore).map(Component::text).toList());
            item.setItemMeta(meta);
            inv.setItem(slot,item);
        }
        Inventory create(MenuPreview.Render render) {
            var inv=getServer().createInventory(null,54,render.title());
            int n=0;
            for(int i:panel.rows()) {
                var node=panel.index.nodes().get(i);
                String path=panel.index.paths().get(i);
                int depth=path.split("/").length-1;
                button(inv,5+(n/4)*9+n%4,Material.PAPER,"·".repeat(depth)+" "+node.name(),path,node.key());
                n++;
            }
            for(int i=0;i<4;i++) button(inv,23+i,Material.BOOK,Panel.GROUPS.get(i));
            button(inv,32,Material.ARROW,"Previous");
            button(inv,33,Material.SPECTRAL_ARROW,"Next");
            button(inv,34,Material.HOPPER,"Filter "+panel.filter+" / "+(panel.page+1));
            button(inv,35,Material.MILK_BUCKET,"Restore");
            String[] effects={"Tint","Dim others","Isolate","Outline / combined"};
            Material[] colors={Material.ORANGE_DYE,Material.GRAY_DYE,Material.GLASS,Material.GLOWSTONE_DUST};
            for(int i=0;i<4;i++) button(inv,41+i,colors[i],effects[i],render.actualStyle().name());
            String[] controls={"Left","Right","Zoom","Door 0 / 50 / 100 / play","Explode",panel.focused?"Return to model":"Focus selection"};
            Material[] icons={Material.ARROW,Material.SPECTRAL_ARROW,Material.SPYGLASS,Material.IRON_DOOR,
                Material.PISTON,Material.COMPASS};
            for(int i=0;i<6;i++) button(inv,45+i,icons[i],controls[i],
                i==3?(panel.phase<0?"Playing":Math.round(panel.phase*100)+"%"):panel.label);
            String status="Ray GUI LOD fixed / "+render.actualStyle();
            if(render.portrait()!=MenuPreview.Mode.RAY) status=render.portrait()+" / NONE";
            button(inv,51,Material.NAME_TAG,panel.spin?"Stop rotation":"Rotate",status,lod,panel.label,String.join(", ",render.limitations()));
            button(inv,52,Material.SPECTRAL_ARROW,"Locator Arrow","Toggle animated pivot",panel.label);
            button(inv,53,Material.BARRIER,"Close");
            return inv;
        }
        void stopTransition() {
            if(transition!=null) { transition.cancel(); transition=null; }
        }
        void click(int slot) {
            if(!panel.profiles.contains("fit") && (slot==50 || slot==51 || slot==52)) {
                player.sendMessage("Rebuild the pack with menu_viewports to enable this control.");
                return;
            }
            if(slot==50 && panel.index.mask(panel.selection)==0) {
                player.sendMessage("This node has no geometry to frame.");
                return;
            }
            panel.click(slot);
            if(slot==35 || slot==50) stopTransition();
            if(slot!=50) { show(); return; }
            // Only animate during a requested change. Read the latest camera every step.
            transition=getServer().getScheduler().runTaskTimer(SceneInspector.this,()->{
                if(menu==null || !menu.isOpen() || views.get(player.getUniqueId())!=this) {
                    stopTransition();
                    return;
                }
                if(panel.advance()) show();
                if(panel.step==(panel.focused?7:0)) stopTransition();
            },1L,2L);
        }
        void show() {
            replacing=true;
            try {
                var p=panel.preview();
                var next=menu==null || menu.page().equals(p)?api.openMenuPreview(SceneInspector.this,player,p,SceneInspector.this::allowed,this::create):menu.update(p);
                if(next.isEmpty()) { player.sendMessage("Preview unavailable"); close(); return; }
                menu=next.get();
            } catch(RuntimeException error) {
                close(); player.sendMessage("Inspector unavailable. Check the active resource version.");
                getLogger().warning(error.toString());
            } finally { replacing=false; }
        }
        void close() {
            stopTransition();
            views.remove(player.getUniqueId(),this);
            if(menu!=null) menu.close();
        }
    }
    @EventHandler public void closed(InventoryCloseEvent e) {
        var v=views.get(e.getPlayer().getUniqueId());
        if(v!=null && !v.replacing && v.menu!=null && e.getInventory()==v.menu.inventory()) {
            v.stopTransition();
            views.remove(e.getPlayer().getUniqueId(),v);
        }
    }
    @EventHandler public void quit(org.bukkit.event.player.PlayerQuitEvent e) {
        var v=views.get(e.getPlayer().getUniqueId());
        if(v!=null && v.player==e.getPlayer()) v.close();
    }
    @EventHandler public void drag(InventoryDragEvent e) {
        var v=views.get(e.getWhoClicked().getUniqueId());
        if(v!=null && v.menu!=null && e.getInventory()==v.menu.inventory()) e.setCancelled(true);
    }
    @EventHandler public void clicked(InventoryClickEvent e) {
        var v=views.get(e.getWhoClicked().getUniqueId());
        if(v==null || v.menu==null || v.menu.inventory()!=e.getInventory()) return;
        e.setCancelled(true);
        int slot=e.getRawSlot();
        if(slot<0 || slot>=54 || slot/9<5 && slot%9<5) return;
        var menu=v.menu;
        getServer().getScheduler().runTask(this,()->{
            if(views.get(v.player.getUniqueId())!=v || !v.menu.isOpen() || v.menu!=menu && v.transition==null) return;
            if(slot==53) { v.close(); return; }
            v.click(slot);
        });
    }
}

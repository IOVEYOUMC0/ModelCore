package example;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.util.*;
import java.lang.management.ManagementFactory;
import lab.modelcore.api.*;
import org.bukkit.Location;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

/** Opt-in loopback QA only. A single owner controls the field. All displays use the public API. */
public final class FieldProbe extends JavaPlugin implements Listener {
    private final List<ModelDisplay> models=new ArrayList<>();
    private final List<Location> origins=new ArrayList<>();
    private ModelCoreService api;
    private Player owner;
    private String label;
    private int age,left;
    private boolean move,hinge;
    private long gc;
    private double[] mspt;
    private StringBuilder raw;
    private final Set<org.bukkit.inventory.Inventory> tooltipViews=Collections.newSetFromMap(new IdentityHashMap<>());
    @EventHandler public void click(org.bukkit.event.inventory.InventoryClickEvent e) {
        if(tooltipViews.contains(e.getView().getTopInventory())) e.setCancelled(true);
    }
    @EventHandler public void drag(org.bukkit.event.inventory.InventoryDragEvent e) {
        if(tooltipViews.contains(e.getView().getTopInventory())) e.setCancelled(true);
    }
    @EventHandler public void closed(org.bukkit.event.inventory.InventoryCloseEvent e) {
        tooltipViews.remove(e.getView().getTopInventory());
    }
    @Override public void onEnable() {
        api=Objects.requireNonNull(getServer().getServicesManager().load(ModelCoreService.class));
        getServer().getPluginManager().registerEvents(this,this);
    }
    @Override public void onDisable() {
        clear();
        for(var inv:List.copyOf(tooltipViews)) for(var viewer:List.copyOf(inv.getViewers())) viewer.closeInventory();
        tooltipViews.clear();
    }
    @EventHandler public void quit(PlayerQuitEvent e) { if(e.getPlayer()==owner) clear(); }
    @EventHandler public void world(PlayerChangedWorldEvent e) { if(e.getPlayer()==owner) clear(); }
    private void clear() {
        left=0;
        owner=null;
        for(var view:models) if(view.isAlive()) view.close();
        models.clear();
        origins.clear();
    }
    private static long gcMillis() {
        long t=0;
        for(var m:ManagementFactory.getGarbageCollectorMXBeans()) t+=Math.max(0,m.getCollectionTime());
        return t;
    }
    private void sample(int size) {
        if(size<1 || size>1200) throw new IllegalArgumentException("Expected 1..1200 ticks");
        mspt=new double[size];
        raw=new StringBuilder(12*size);
        left=size;
        gc=gcMillis();
        getServer().dispatchCommand(getServer().getConsoleSender(),"mcore admin diagnose cost start "+size);
    }
    private void report() {
        int n=mspt.length;
        Arrays.sort(mspt);
        getLogger().info("FIELD_TIME "+label+" tick="+age+" n="+n+" gc_ms="+(gcMillis()-gc)+
            " mspt="+mspt[(n-1)/2]+"/"+mspt[(n*95-1)/100]+"/"+mspt[(n*99-1)/100]+"/"+mspt[n-1]);
        getLogger().info("FIELD_RAW_US "+label+" "+raw);
        getServer().dispatchCommand(getServer().getConsoleSender(),"mcore admin diagnose cost top packets");
        raw=null;
    }
    @EventHandler public void tick(ServerTickEndEvent event) {
        if(owner==null) return;
        try {
            if(left>0) {
                double t=event.getTickDuration();
                mspt[mspt.length-left]=t;
                raw.append(Math.round(t*1000)).append(' ');
                if(--left==0) report();
            }
            if(++age>4800 || owner.isDead() || owner.getWorld()!=origins.getFirst().getWorld()) { clear(); return; }
            if(hinge) {
                double wave=Math.sin(Math.PI*2*(age%100)/100.);
                for(int i=0;i<2;i++) {
                    float yaw=(float)(wave*(i==0?.24:1.05));
                    ((WorldDisplay)models.get(i)).transform(new org.bukkit.util.Transformation(
                        new org.joml.Vector3f(),new org.joml.Quaternionf().rotateY(yaw),
                        new org.joml.Vector3f(1),new org.joml.Quaternionf()),1);
                }
                return;
            }
            if(!move) return;
            double shift=.42*Math.sin(Math.PI*2*(age%200)/200.);
            for(int i=0;i<models.size();i++) {
                var location=origins.get(i);
                double x=location.getX();
                location.setX(x+shift);
                boolean live=models.get(i).move(location,1);
                location.setX(x);
                if(!live) throw new IllegalStateException("Target unloaded at "+i);
            }
        } catch(RuntimeException error) {
            getLogger().warning("FIELD_FAILURE "+error);
            clear();
        }
    }
    private void start(Player p,String[] args) {
        if(args.length!=6) throw new IllegalArgumentException("start model native|ray|mesh count still|walk|move|both|hinge grid|near|far|mixed|overlap|origin");
        String id=args[1],motion=args[4],layout=args[5];
        var renderer=ModelDisplay.Renderer.valueOf(args[2].toUpperCase(Locale.ROOT));
        int count=Integer.parseInt(args[3]);
        if(count<0 || count>500 || !Set.of("still","move","walk","both","hinge").contains(motion) ||
                !Set.of("grid","near","far","mixed","overlap","origin").contains(layout))
            throw new IllegalArgumentException("Invalid field size, motion or layout");
        var info=api.worldModel(id,renderer).orElseThrow(()->new IllegalArgumentException("No "+renderer+" representation of "+id));
        int clip=info.animationIndex(id.startsWith("trail_")?"drive":"walk");
        if(clip<0) clip=0;
        boolean animate=motion.equals("walk") || motion.equals("both");
        var anim=animate?DisplayAnimation.looping(clip):DisplayAnimation.paused(clip,0);
        int width=Math.max(1,(int)Math.ceil(Math.sqrt(count)));
        double gap=id.startsWith("trail_")?3.6:1.5;
        clear();
        label=String.join("/",Arrays.copyOfRange(args,1,args.length));
        owner=p;
        age=0;
        move=motion.equals("move") || motion.equals("both");
        hinge=motion.equals("hinge");
        if(hinge && (count!=1 || !layout.equals("origin") || !id.matches("probe_(ray|mesh|native)_both")))
            throw new IllegalArgumentException("hinge needs one generated crossing fixture at origin");
        int parts=0;
        for(int i=0;i<count;i++) {
            double x=(i%width-(width-1)*.5)*gap;
            double z=-6-(i/width)*gap;
            if(layout.equals("far")) z-=22;
            if(layout.equals("near")) z+=3;
            if(layout.equals("mixed")) z-=i%2==0?0:12;
            if(layout.equals("overlap")) { x=0; z=-5-i*.1; }
            if(layout.equals("origin")) { x=0; z=0; }
            var at=new Location(p.getWorld(),x,-60,z,0,0);
            if(hinge) {
                for(String part:List.of("base","arm")) {
                    var handle=api.display(this,at,id.replace("_both","_"+part),renderer,anim,1);
                    models.add(handle);
                    origins.add(at);
                    parts+=handle.entityIds().size();
                }
                continue;
            }
            var handle=api.display(this,at,id,renderer,anim,1);
            models.add(handle);
            origins.add(at);
            parts+=handle.entityIds().size();
        }
        if(count==0) origins.add(new Location(p.getWorld(),0,-60,0));
        getLogger().info("FIELD_START "+label+" parts="+parts+" start="+p.getWorld().getGameTime());
    }
    private void status(Player p) {
        if(models.isEmpty()) { getLogger().info("FIELD_EMPTY"); return; }
        var first=models.getFirst();
        var info=first.virtual()?first.delivery().toString():"Bukkit";
        getLogger().info("FIELD_STATUS "+label+" age="+age+" "+info+" geometry="+first.geometry(p)+
            " phase="+first.progress()+" budget="+api.viewerBudget(p));
    }
    @Override public boolean onCommand(CommandSender sender,Command command,String alias,String[] args) {
        if(!(sender instanceof Player p) || !p.isOp() || p.getAddress()==null ||
                !p.getAddress().getAddress().isLoopbackAddress() || args.length==0) return false;
        try {
            if(args[0].equals("status")) { status(p); return true; }
            if(args[0].equals("tooltip") && args.length==2) {
                var tooltip=api.tooltip(p,ModelPreviewOptions.builder(args[1]).yaw(157.5).pitch(20)
                    .autoRotate(false).paused(true).build(),net.kyori.adventure.text.Component.text("Fallback"));
                var chest=getServer().createInventory(null,54,net.kyori.adventure.text.Component.text("ModelCore"));
                var icon=new org.bukkit.inventory.ItemStack(org.bukkit.Material.PAPER);
                icon.editMeta(meta->meta.lore(tooltip.lore()));
                chest.setItem(10,icon);
                if(p.openInventory(chest)!=null) tooltipViews.add(chest);
                getLogger().info("FIELD_TOOLTIP "+p.getName()+" "+args[1]+" "+tooltip.status());
                return true;
            }
            if(args[0].equals("chest")) {
                p.openInventory(getServer().createInventory(null,54,net.kyori.adventure.text.Component.empty()));
                return true;
            }
            if(owner!=null && owner!=p) throw new IllegalStateException("The field has another owner");
            switch(args[0]) {
                case "start" -> start(p,args);
                case "clear" -> { clear(); getLogger().info("FIELD_CLEAR"); }
                case "sample" -> {
                    if(owner==null) throw new IllegalStateException("Start a field first");
                    sample(Integer.parseInt(args[1]));
                }
                case "budget" -> api.viewerBudget(p,new ViewerBudget(ViewerBudget.Mode.valueOf(args[1].toUpperCase(Locale.ROOT)),
                    20,50,10,6,Map.of(),Set.of()));
                case "profile" -> {
                    for(var m:models) m.renderProfile(args[1].equals("-")?"":args[1]);
                    status(p);
                }
                case "lod" -> {
                    for(var m:models) m.geometryLevel(Integer.parseInt(args[1]));
                    status(p);
                }
                case "surface" -> {
                    if(!hinge || models.size()!=2 || args.length!=2 || !Set.of("arm","dark").contains(args[1]))
                        throw new IllegalArgumentException("Use surface arm|dark on a running hinge fixture");
                    var arm=(WorldDisplay)models.get(1);
                    arm.switchModel(arm.modelId().replaceFirst("_(arm|dark)$","_"+args[1]),DisplayAnimation.paused(0,0));
                    status(p);
                }
                case "shift" -> {
                    if(models.size()!=1) throw new IllegalArgumentException("Expected one display");
                    var at=origins.getFirst();
                    at.setX(Double.parseDouble(args[1]));
                    at.setY(-60+Double.parseDouble(args[2]));
                    if(!models.getFirst().move(at,2)) throw new IllegalArgumentException("Move failed");
                }
                default -> { return false; }
            }
        } catch(RuntimeException error) {
            if(args[0].equals("start") && owner==p) clear();
            getLogger().warning("FIELD_FAILURE "+error);
            p.sendMessage(error.toString());
        }
        return true;
    }
}

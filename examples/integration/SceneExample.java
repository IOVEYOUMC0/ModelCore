package example;

import java.util.*;
import java.io.IOException;
import java.nio.file.*;
import lab.modelcore.composer.SceneDocument;
import lab.modelcore.api.*;
import lab.modelcore.api.BlockStructure.*;
import lab.modelcore.api.StructureProjection.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.block.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Optional Paper-only teaching plugin, built from the public API and platform dependencies. */
public final class SceneExample extends JavaPlugin implements Listener {
    private final Map<String,SceneProgram> files=new HashMap<>();
    private boolean trace;
    private final Map<UUID,Lesson> viewers=new HashMap<>();
    private ModelCoreService api;
    private BukkitTask timer;
    private long now;

    @Override public void onEnable() {
        trace=getConfig().getBoolean("trace",false);
        api=Objects.requireNonNull(getServer().getServicesManager().load(ModelCoreService.class));
        getServer().getPluginManager().registerEvents(this,this);
    }
    @Override public void onDisable() {
        for(var lesson:List.copyOf(viewers.values())) lesson.close();
        if(timer!=null) { timer.cancel(); timer=null; }
    }

    @Override public boolean onCommand(CommandSender sender,Command cmd,String alias,String[] args) {
        if(!(sender instanceof Player player)) return false;
        var id=player.getUniqueId();
        var old=viewers.get(id);
        boolean kitchen=args.length>0 && args[0].equalsIgnoreCase("kitchen");
        int offset=kitchen?1:0;
        var action=args.length<=offset?"menu":args[offset].toLowerCase(Locale.ROOT);
        if(action.equals("stop")) { if(old!=null) old.close(); return true; }
        if(!player.hasPermission("modelcore.preview")) {
            player.sendMessage("Requires modelcore.preview");
            return true;
        }
        if(old!=null && old.display!=null && old.display.isAlive()) {
            switch(action) {
                case "resume" -> { old.session.resume(now); return true; }
                case "pause" -> { old.session.pause(now); return true; }
                case "reset","1","2","8","16" -> {
                    old.display.scale(4*scale(action).factor());
                    if(old.label!=null) old.label.update();
                    return true;
                }
            }
        }
        if(!Set.of("world","menu","text","check","file","sample").contains(action)) return false;
        Lesson lesson=null;
        try {
            var label=action.equals("world")?SceneLesson.WorldNote.parse(args,offset+1):null;
            boolean custom=action.equals("file");
            boolean sample=action.equals("sample");
            SceneProgram program;
            MenuPreview.Page fixed=null;
            if(custom) {
                if(args.length!=2 || !player.hasPermission("presslesson.file")) return false;
                program=readFile(args[1]);
            } else {
                var template=kitchen || sample?SceneLesson.KITCHEN:SceneLesson.PRESS;
                var model=template.document().nodes().values().iterator().next().model();
                if(!action.equals("check") && api.model(model).isEmpty()) {
                    player.sendMessage("Missing "+model+". Deploy examples/tutorial/blueprints and the matching catalog.");
                    return true;
                }
                program=action.equals("check")?template:SceneProgram.resolve(api,template.document());
                if(sample) {
                    if(args.length!=3) return false;
                    fixed=SceneLesson.sample(args[1],args[2]);
                }
            }
            if(old!=null) old.close();
            lesson=new Lesson(player,program,custom,fixed);
            viewers.put(id,lesson);
            switch(action) {
                case "menu","file","sample" -> lesson.draw();
                case "check" -> lesson.startCheck();
                case "world" -> lesson.startWorld(label);
                case "text" -> {
                    var options=new PreviewOptions(lesson.model,clip(lesson.model))
                        .camera(lesson.yaw,program.document().camera().pitch(),lesson.zoom,false);
                    player.sendMessage(api.guiComponent(player,options,this::allowed,Component.text("Ray text unavailable")));
                    lesson.close();
                    return true;
                }
            }
            if(timer==null && !viewers.isEmpty())
                timer=getServer().getScheduler().runTaskTimer(this,this::tick,1,1);
        } catch(IOException | RuntimeException bad) {
            if(lesson!=null) lesson.close();
            player.sendMessage("Scene unavailable. "+bad.getMessage());
            getLogger().warning(bad.toString());
        }
        return true;
    }
    private SceneProgram readFile(String id) throws IOException {
        if(!id.matches("[a-z0-9_-]{1,48}")) throw new IllegalArgumentException("Expected a local scene id");
        var base=getDataFolder().toPath().toAbsolutePath().normalize();
        var folder=base.resolve("scenes");
        var file=folder.resolve(id+".json");
        try {
            if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || !file.toRealPath().startsWith(base.toRealPath())
                    || Files.isSymbolicLink(folder) || !folder.toRealPath().equals(base.toRealPath().resolve("scenes")))
                throw new IOException("Expected scenes/"+id+".json under the plugin folder");
            try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) {
                var program=SceneProgram.resolveMenu(api,SceneDocument.read(id+".json",in));
                if(files.size()>=32 && !files.containsKey(id)) throw new IllegalStateException("At most 32 cached scenes");
                files.put(id,program);
                return program;
            }
        } catch(IOException | IllegalArgumentException error) {
            var previous=files.get(id);
            if(previous!=null && previous.current(api)) {
                getLogger().warning(error.getMessage()+". Keeping last valid scene "+id);
                return previous;
            }
            throw error;
        }
    }
    private static Scale scale(String action) {
        return switch(action) {
            case "2" -> Scale.HALF;
            case "8" -> Scale.EIGHTH;
            case "16" -> Scale.SIXTEENTH;
            default -> Scale.FULL;
        };
    }
    private int clip(String model) {
        int clip=api.model(model).orElseThrow(()->new IllegalStateException("Missing lesson model "+model)).animationIndex("lesson");
        if(clip<0) throw new IllegalStateException("Missing lesson clip for "+model);
        return clip;
    }
    private boolean allowed(Player viewer,String id) {
        var lesson=viewers.get(viewer.getUniqueId());
        return lesson!=null && lesson.player==viewer && viewer.hasPermission("presslesson.use")
            && viewer.hasPermission("modelcore.preview") && (!lesson.custom || viewer.hasPermission("presslesson.file"))
            && lesson.models.contains(id);
    }
    private void tick() {
        now++;
        for(var lesson:List.copyOf(viewers.values())) try { lesson.tick(); }
        catch(RuntimeException ex) { lesson.close(); getLogger().warning(ex.toString()); }
        stopIfIdle();
    }
    private void stopIfIdle() {
        if(viewers.isEmpty() && timer!=null) { timer.cancel(); timer=null; }
    }

    private final class Lesson implements AutoCloseable {
        final Player player;
        final World world;
        final SceneTimeline.Session session;
        final SceneProgram program;
        final Set<String> models=new HashSet<>();
        final String model;
        final boolean continuous,kitchen,custom;
        final MenuPreview.Page fixed;
        final double initialYaw,initialZoom;
        int received,queued,consumed,discarded;
        String lastCaption="";
        SceneLesson.Callout note;
        final Location origin;
        MenuPreview page;
        ModelDisplay display;
        PartLabel label;
        StructureProjection projection;
        double yaw,zoom,rate=1,lastPhase=-1;
        int index;
        final SceneLesson.Input input=new SceneLesson.Input();
        boolean overflowReported;
        long lastDraw;
        boolean closed,reopening;
        Lesson(Player player,SceneProgram program,boolean custom,MenuPreview.Page fixed) {
            this.program=program;
            this.player=player;
            this.custom=custom;
            this.fixed=fixed;
            kitchen=program.document().id().equals("lesson:kitchen");
            model=program.document().nodes().values().iterator().next().model();
            for(var n:program.document().nodes().values()) {
                models.add(n.model());
                models.add(n.model()+".native");
                api.model(n.model()).ifPresent(info->models.add(info.id()));
            }
            session=program.timeline().play(now,false);
            if(fixed!=null) session.pause(now);
            continuous=!custom && fixed==null && api.details(model)
                .map(d->d.capabilities().contains("menu_orbit")).orElse(false);
            yaw=initialYaw=program.document().camera().yaw();
            zoom=initialZoom=program.document().camera().zoom();
            world=player.getWorld();
            var p=player.getLocation();
            origin=new Location(world,p.getBlockX()+.5,p.getBlockY(),p.getBlockZ()+.5);
        }
        void startWorld(SceneLesson.WorldNote annotation) {
            var pack=api.packState(player);
            if(pack!=PackState.LOADED && pack!=PackState.UNMANAGED)
                throw new IllegalStateException("Pack unavailable");
            index=clip(api.worldModel(model,ModelDisplay.Renderer.NATIVE).orElseThrow().id());
            display=api.display(SceneExample.this,origin,model,ModelDisplay.Renderer.NATIVE,
                DisplayAnimation.paused(index,0),4);
            if(annotation!=null) {
                if(!(display instanceof NativeDisplay rig))
                    throw new IllegalArgumentException("Export a Native motion rig with runtime bones or locators");
                label=new PartLabel(SceneExample.this,player,rig.point(annotation.name()),
                    Component.text(annotation.text()),annotation.offset());
                label.update();
            }
            player.sendMessage("/presslesson 1 | 2 | 8 | 16 | pause | resume | stop");
        }
        void startCheck() {
            var template=new Builder(new Cell(7,2,7)).origin(new Cell(3,0,3));
            for(int x=0;x<7;x++) for(int z=0;z<7;z++) {
                template.put(new Cell(x,0,z),new State("minecraft:stone_bricks"),BlockStructure.STATIC);
                template.put(new Cell(x,1,z),State.AIR,BlockStructure.STATIC);
            }
            projection=new StructureProjection(template.build(),new Placement(
                new Cell(origin.getBlockX(),origin.getBlockY()-1,origin.getBlockZ()),0,false,Scale.FULL),Set.of());
            player.sendMessage("Check stone bricks underfoot and clear space above. /presslesson stop");
        }
        void tick() {
            if(!player.isOnline() || player.isDead() || player.getWorld()!=world || !allowed(player,model)
                || projection==null && !program.current(api)) {
                close(); return;
            }
            if(projection!=null) { check(); return; }
            if(page!=null && !page.isOpen() || display!=null && !display.isAlive()) { close(); return; }
            if(input.closing()) { close(); return; }
            // Account for elapsed time even when the user moves the camera every tick.
            var state=session.advance(now);
            if(trace && state.waiting() && lastPhase!=state.phase()) log("wait",state);
            if(input.pending()) {
                input.drain(this::press);
                draw();
                return;
            }
            if(state.phase()==lastPhase) return;
            if(display!=null) {
                display.play(DisplayAnimation.paused(index,state.phase()));
                if(label!=null) label.update();
                lastPhase=state.phase();
                if(state.waiting()) player.sendMessage("/presslesson resume");
            } else if(continuous) {
                // A single pass carries the final camera orbit. The server still owns wait points.
                if(!lastCaption.equals(program.caption(state,player.locale())) || state.waiting() || state.phase()==1
                        || state.phase()==0) draw();
            } else if(now-lastDraw>=4 || state.waiting() || state.phase()==1) draw();
        }
        void draw() {
            var state=session.state();
            var camera=program.camera(state);
            double direction=camera.yaw()+yaw-initialYaw;
            double size=Math.clamp(camera.zoom()*zoom/initialZoom,.25,Math.pow(2,1.75));
            var next=fixed!=null?fixed.camera(new MenuPreview.Camera(direction,camera.pitch(),size,false)):
                continuous?SceneLesson.moving(program,state,direction,size,rate,world.getGameTime()):
                SceneLesson.page(program,state,direction,size);
            var prior=note;
            if(custom) note=SceneLesson.callout(program,state,player.locale());
            // Updating an equal page reuses the old chest, including its original title.
            boolean changedTitle=page!=null && custom && page.page().equals(next) && !note.equals(prior);
            reopening=true;
            try {
                var result=page==null || changedTitle?api.openMenuPreview(SceneExample.this,player,next,SceneExample.this::allowed,render->{
                    // The chest covers the action bar. The factory is reused on page updates,
                    // so read the current session here rather than capturing the first frame.
                    boolean zh="zh".equals(player.locale().getLanguage());
                    String text=fixed!=null?fixed.animation():custom?note.title():program.caption(session.state(),player.locale());
                    var caption=Component.text(text);
                    var chest=getServer().createInventory(null,54,render.title().append(caption));
                    Material[] icons={Material.CLOCK,Material.ARROW,Material.LIME_DYE,Material.SUGAR,
                        Material.COMPASS,Material.SPYGLASS,Material.COPPER_INGOT,Material.PISTON,Material.BARRIER};
                    String[] labels=zh?new String[]{"重播","反向播放","暂停 / 继续","速度 0.5x / 1x / 2x","旋转","缩放",
                        "跳到齿轮传动","跳到冲压","关闭"}:new String[]{"Replay","Reverse","Pause / Continue","Speed 0.5x / 1x / 2x","Rotate","Zoom",
                        "Jump to gears","Jump to ram","Close"};
                    if(kitchen || custom) {
                        labels[6]=custom?(zh?"前一节":"Previous chapter"):(zh?"投入食材":"Add ingredients");
                        labels[7]=custom?(zh?"后一节":"Next chapter"):(zh?"开始加热":"Heat");
                        icons[6]=Material.CARROT;
                        icons[7]=Material.CAMPFIRE;
                    }
                    for(int i=0;i<icons.length;i++) {
                        if(fixed!=null && i!=4 && i!=5 && i!=8) continue;
                        var button=new ItemStack(icons[i]);
                        var meta=button.getItemMeta();
                        meta.displayName(Component.text(labels[i]));
                        if(custom && i==2 && !note.lines().isEmpty()) {
                            var lines=new ArrayList<Component>();
                            for(var line:note.lines()) lines.add(Component.text(line,
                                lines.isEmpty()?NamedTextColor.AQUA:NamedTextColor.WHITE).decoration(TextDecoration.ITALIC,false));
                            meta.lore(lines);
                        }
                        button.setItemMeta(meta);
                        chest.setItem(45+i,button);
                    }
                    return chest;
                }):page.update(next);
                if(result.isEmpty()) { player.sendMessage("No authorized preview"); close(); return; }
                page=result.get();
                lastPhase=state.phase(); lastDraw=now; lastCaption=program.caption(state,player.locale());
                if(trace) log("draw",state);
                if(page.render().portrait()!=MenuPreview.Mode.RAY) {
                    player.sendMessage("Static fallback only. Install a mixed pack with menu_phase.");
                    session.pause(now);
                }
            } finally { reopening=false; }
        }
        void log(String event,SceneTimeline.State state) {
            getLogger().info("LESSON "+player.getName()+" "+program.document().id()+" "+event+" at="+state.tick()
                +" wall="+now+" rate="+rate+" paused="+state.paused()+" waiting="+state.waiting()
                +" rx="+received+" queued="+queued+" consumed="+consumed+" discarded="+discarded);
        }
        void press(int slot) {
            consumed++;
            switch(slot) {
                case 45 -> { rate=1; yaw=initialYaw; zoom=initialZoom; session.seek(now,0); session.rate(now,rate); session.resume(now); }
                case 46 -> { rate=-rate; session.rate(now,rate); session.resume(now); }
                case 47 -> { if(session.state().paused()) session.resume(now); else session.pause(now); }
                case 48 -> {
                    rate=Math.copySign(Math.abs(rate)==2?.5:Math.abs(rate)*2,rate);
                    session.rate(now,rate);
                }
                case 49 -> yaw+=22.5;
                case 50 -> zoom=zoom>1.3?.84:zoom*1.25;
                case 51,52 -> {
                    if(custom) {
                        var marks=new TreeSet<>(program.timeline().steps().values());
                        double t=session.state().tick();
                        var step=slot==51?marks.lower(t):marks.higher(t);
                        session.seek(now,step!=null?step:slot==51?0:program.timeline().duration());
                    } else session.seek(now,slot==51?60:100);
                }
                default -> throw new IllegalArgumentException("Not a lesson control: "+slot);
            }
            if(trace) log("slot="+slot,session.state());
        }

        void check() {
            if(now%100==0) projection.refresh();
            projection.check(12,c->{
                if(!world.isChunkLoaded(c.x()>>4,c.z()>>4) || c.y()<world.getMinHeight() || c.y()>=world.getMaxHeight())
                    return Optional.empty();
                var b=world.getBlockAt(c.x(),c.y(),c.z());
                return Optional.of(b.isEmpty()?State.AIR:new State(b.getType().getKey().asString()));
            });
            if(now%10!=0) return;
            var results=projection.snapshot();
            int issues=0,unknown=0,drawn=0;
            for(var d:results.values()) {
                if(d.result()==Result.CORRECT) continue;
                if(d.result()==Result.UNKNOWN) { unknown++; continue; }
                issues++;
                if(drawn++>=8) continue;
                var color=d.result()==Result.MISSING?Color.LIME:Color.RED;
                var dust=new Particle.DustOptions(color,.5f);
                var c=d.cell();
                if(!world.isChunkLoaded(c.x()>>4,c.z()>>4)) continue;
                for(int x=0;x<=2;x++) for(int y=0;y<=2;y++) for(int z=0;z<=2;z++)
                    if((x%2+y%2+z%2)<=1)
                        player.spawnParticle(Particle.DUST,c.x()+x*.5,c.y()+y*.5,c.z()+z*.5,1,0,0,0,0,dust);
            }
            player.sendActionBar(Component.text("Differences "+issues+" / unknown "+unknown+" / pending "+projection.pending()));
        }
        @Override public void close() {
            if(closed) return;
            closed=true;
            viewers.remove(player.getUniqueId(),this);
            stopIfIdle();
            if(trace) log("close pending="+(queued-consumed),session.state());
            session.close();
            if(label!=null) label.close();
            if(projection!=null) projection.close();
            if(display!=null && display.isAlive()) display.close();
            if(page!=null) page.close();
        }
    }
    private void stop(Player player) {
        var current=viewers.get(player.getUniqueId());
        if(current!=null && current.player==player) current.close();
    }
    @EventHandler public void changed(PlayerChangedWorldEvent e) { stop(e.getPlayer()); }
    @EventHandler public void quit(PlayerQuitEvent e) { stop(e.getPlayer()); }
    @EventHandler public void close(InventoryCloseEvent e) {
        var l=viewers.get(e.getPlayer().getUniqueId());
        if(l!=null && l.player==e.getPlayer() && !l.reopening && l.page!=null && l.page.inventory()==e.getInventory()) {
            l.page=null;
            l.close();
        }
    }
    @EventHandler public void drag(InventoryDragEvent e) {
        var l=viewers.get(e.getWhoClicked().getUniqueId());
        if(l!=null && l.player==e.getWhoClicked() && l.page!=null && l.page.inventory()==e.getInventory()) e.setCancelled(true);
    }
    @EventHandler public void click(InventoryClickEvent e) {
        var l=viewers.get(e.getWhoClicked().getUniqueId());
        if(l==null || l.player!=e.getWhoClicked() || l.page==null || e.getInventory()!=l.page.inventory()) return;
        // Both inventories are read-only. Only ordinary primary clicks operate the controls.
        e.setCancelled(true);
        if(e.getClick()!=ClickType.LEFT || l.reopening || l.closed) return;
        int slot=e.getRawSlot();
        if(l.fixed!=null && slot!=49 && slot!=50 && slot!=53) return;
        var result=l.input.offer(slot);
        if(trace) {
            l.received++;
            if(result==SceneLesson.Input.Result.QUEUED) l.queued++;
            else if(result!=SceneLesson.Input.Result.CLOSE) l.discarded++;
            l.log("request="+slot+"/"+result,l.session.state());
        }
        if(result==SceneLesson.Input.Result.FULL && !l.overflowReported) {
            l.overflowReported=true;
            getLogger().warning("Lesson input limit reached for "+l.player.getUniqueId()+
                ". Dropping excess controls in this tick. Close always takes priority.");
        }
    }
    private void dirty(org.bukkit.block.Block block) {
        var cell=new Cell(block.getX(),block.getY(),block.getZ());
        for(var l:viewers.values()) if(l.world==block.getWorld() && l.projection!=null) l.projection.changed(cell);
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void placed(BlockPlaceEvent e) { dirty(e.getBlock()); }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true) public void broken(BlockBreakEvent e) { dirty(e.getBlock()); }
}

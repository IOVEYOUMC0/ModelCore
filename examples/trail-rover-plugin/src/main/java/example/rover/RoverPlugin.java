package example.rover;

import java.util.*;
import lab.modelcore.api.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Separate Paper 26.3 consumer. The default trail_rover asset is delivered by the ModelCore pack. */
public final class RoverPlugin extends JavaPlugin implements Listener {
    private static final String MODEL="trail_rover";
    private static final String[] WHEELS={"wheel_fl","wheel_fr","wheel_rl","wheel_rr"};
    private static final String PERMISSION="trailrover.drive";
    private static final int LAMP_TICKS=4;
    private static final Color LAMP_COLOR=Color.fromRGB(0xfff2cb);
    private final Map<UUID,Vehicle> vehicles=new HashMap<>();
    private final Map<UUID,MenuPreview> menus=new HashMap<>();
    private ModelCoreService api;
    private BukkitTask task;

    @Override public void onEnable() {
        api=getServer().getServicesManager().load(ModelCoreService.class);
        if(api==null || api.apiVersion()!=2 || api.apiRevision()<6)
            throw new IllegalStateException("Requires the ModelCore API 2 revision 6 service");
        getServer().getPluginManager().registerEvents(this,this);
    }

    @Override public void onDisable() {
        if(task!=null) task.cancel();
        for(var car:List.copyOf(vehicles.values())) car.close();
        for(var page:List.copyOf(menus.values())) page.close();
        menus.clear();
    }

    private void remove(Player p) {
        var id=p.getUniqueId();
        var page=menus.remove(id);
        if(page!=null) page.close();
        var car=vehicles.get(id);
        if(car!=null) car.close();
    }
    @EventHandler public void quit(PlayerQuitEvent e) { remove(e.getPlayer()); }
    @EventHandler public void changed(PlayerChangedWorldEvent e) { remove(e.getPlayer()); }
    @EventHandler public void unload(EntitiesUnloadEvent e) {
        for(var car:List.copyOf(vehicles.values())) if(e.getEntities().contains(car.seat)) car.close();
    }
    @EventHandler public void closed(InventoryCloseEvent event) {
        var id=event.getPlayer().getUniqueId();
        var page=menus.get(id);
        if(page!=null && event.getInventory()==page.inventory()) menus.remove(id,page);
    }
    private void protectPreview(InventoryInteractEvent event) {
        var page=menus.get(event.getWhoClicked().getUniqueId());
        if(page!=null && event.getInventory()==page.inventory()) event.setCancelled(true);
    }
    @EventHandler public void click(InventoryClickEvent event) { protectPreview(event); }
    @EventHandler public void drag(InventoryDragEvent event) { protectPreview(event); }
    private void preview(Player p,String requested) {
        String part=switch(requested) {
            case "door" -> "door_l";
            case "wheel" -> "wheel_fl";
            case "cabin" -> "interior";
            case "all" -> "rover_root";
            default -> throw new IllegalArgumentException("preview door|wheel|cabin|all");
        };
        var old=menus.remove(p.getUniqueId());
        if(old!=null) old.close();
        var page=new MenuPreview.Page(MODEL).play(part.equals("door_l")?"door_left":"idle")
            .camera(new MenuPreview.Camera(-35,18,.85,false))
            .highlight(Components.Query.tree(part),Components.Style.OUTLINE);
        var handle=api.openMenuPreview(this,p,page,(viewer,id)->viewer.hasPermission(PERMISSION),
            render->getServer().createInventory(null,54,render.title())).orElseThrow(()->
                new IllegalStateException("Menu unavailable. Check your pack and modelcore.preview"));
        menus.put(p.getUniqueId(),handle);
        if(!handle.render().limitations().isEmpty()) p.sendMessage(handle.render().limitations().toString());
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if(!(sender instanceof Player p) || args.length<1) return false;
        var id=p.getUniqueId();
        String action=args[0].toLowerCase(Locale.ROOT);
        try {
            var car=vehicles.get(id);
            if(action.equals("preview")) { preview(p,args.length==1?"door":args[1]); return true; }
            if(action.equals("spawn")) {
                if(car!=null) throw new IllegalStateException("Remove your current rover first");
                if(!Set.of(PackState.LOADED,PackState.UNMANAGED).contains(api.packState(p)))
                    throw new IllegalStateException("Wait for the ModelCore resource pack");
                var instance=new Vehicle(p);
                vehicles.put(id,instance);
                if(task==null) task=getServer().getScheduler().runTaskTimer(this,this::tick,1,1);
                p.sendMessage("Rover ready. /rover ride | WASD | Space brake | Shift exit");
                return true;
            }
            if(car==null) throw new IllegalStateException("Use /rover spawn first");
            switch(action) {
                case "ride" -> car.ride(p);
                case "stop" -> car.brake();
                case "exit" -> { car.brake(); car.seat.removePassenger(p); }
                case "door" -> car.door=!car.door;
                case "lights" -> car.material(p,!car.lights,car.blue);
                case "paint" -> car.material(p,car.lights,!car.blue);
                case "beam" -> { car.beams=!car.beams; p.sendMessage("Light particles "+car.beams); }
                case "wheels" -> car.large=!car.large;
                case "remove" -> car.close();
                default -> { return false; }
            }
        } catch(IllegalStateException | IllegalArgumentException | UnsupportedOperationException err) {
            p.sendMessage("Rover: "+err.getMessage());
        }
        return true;
    }

    private void tick() {
        for(var vehicle:List.copyOf(vehicles.values())) {
            try { vehicle.tick(); }
            catch(RuntimeException ex) {
                vehicle.close();
                getLogger().warning("Retired a test vehicle: "+ex.getMessage());
            }
        }
        if(vehicles.isEmpty()) { task.cancel(); task=null; }
    }

    private final class Vehicle implements AutoCloseable {
        final UUID owner;
        final World world;
        final int ground;
        final Drive drive;
        final NativeDisplay display;
        final BonePoint front;
        final double[] bumper=new double[12];
        final ArmorStand seat;
        final int left,right,open;
        final Retargeting.Cursor turn,hinge;
        final BoneConstraints.Suspension[] shocks=new BoneConstraints.Suspension[4];
        final double[] heights=new double[4];
        boolean door,lights,blue,large,parked,closed,beams=true;
        final boolean geometryLod;
        boolean detailed;
        final ParameterBindings.Values finish=ParameterBindings.model(MODEL)
            .flag("headlights",false).choice("body_color","forest","forest","blue")
            .variant(MODEL,Map.of("headlights",false,"body_color","forest"))
            .variant("trail_lit",Map.of("headlights",true,"body_color","forest"))
            .variant("trail_blue",Map.of("headlights",false,"body_color","blue"))
            .variant("trail_blue_lit",Map.of("headlights",true,"body_color","blue")).build().instance();
        final Map<Player,ViewerAppearance.Handle> finishes=new IdentityHashMap<>();
        ViewerAppearance activeFinish;
        double doorFraction;
        int age;
        Map<String,BoneOverride> previous=Map.of();

        Vehicle(Player p) {
            owner=p.getUniqueId(); world=p.getWorld();
            var spawn=p.getLocation();
            ground=spawn.getBlockY();
            drive=new Drive(new Drive.Pose(spawn.getX(),spawn.getZ(),spawn.getYaw()).local(0,4));
            if(!clear(drive.pose())) throw new IllegalArgumentException("Find a clear, flat loaded track");
            var info=api.worldModel(MODEL,ModelDisplay.Renderer.NATIVE).orElseThrow(()->
                new IllegalArgumentException("Compile and deploy the trail_rover project first"));
            left=info.animationIndex("wheel_left");
            right=info.animationIndex("wheel_right");
            open=info.animationIndex("door_left");
            int idle=info.animationIndex("idle");
            if(Math.min(Math.min(left,right),Math.min(open,idle))<0)
                throw new IllegalArgumentException("Required idle, steering or door clip missing");
            var rig=api.nativeSampler(MODEL).orElseThrow();
            var rest=new Retargeting.Reference(idle,0);
            var cache=new Retargeting.Cache();
            turn=cache.bind(rig,rest,rig,rest,Map.of(
                "left",Retargeting.Joint.rotation("steer_l","steer_l"),
                "right",Retargeting.Joint.rotation("steer_r","steer_r"),
                "wheel",Retargeting.Joint.rotation("steering_wheel","steering_wheel"))).cursor();
            hinge=cache.bind(rig,rest,rig,rest,Map.of("door",Retargeting.Joint.rotation("door_l","door_l"))).cursor();
            Arrays.setAll(shocks,i->new BoneConstraints.Suspension(2,3));
            display=api.placeNative(RoverPlugin.this,at(),MODEL,DisplayAnimation.looping(idle),1);
            try {
                geometryLod=display.virtual() && api.details(info.id())
                    .map(details->details.capabilities().contains("geometry_lod")).orElse(false);
                front=display.point("front_clip");
                display.constraints(BoneConstraints.of(new BoneConstraints.Limit("steer_l",
                    BoneSpring.Axes.all(-30),BoneSpring.Axes.all(30)),
                    new BoneConstraints.Limit("steer_r",BoneSpring.Axes.all(-30),BoneSpring.Axes.all(30))));
                pose();
                seat=world.spawn(seatPosition(),ArmorStand.class,s->{
                    s.setMarker(true); s.setVisible(false); s.setGravity(false); s.setInvulnerable(true);
                    s.setSilent(true); s.setPersistent(false); s.setCanPickupItems(false);
                });
            } catch(RuntimeException err) { display.remove(); throw err; }
            display.onRetire(reason->close());
        }

        void material(Player driver,boolean lit,boolean painted) {
            finish.set("headlights",lit).set("body_color",painted?"blue":"forest");
            var next=finish.appearance();
            boolean available=api.worldModel(next.model(),ModelDisplay.Renderer.NATIVE).isPresent()
                && display.runtimeSupport(ModelCoreService.Feature.VIEWER_APPEARANCE).supported();
            if(!available && painted) throw new IllegalStateException("Build the optional material variants and enable viewer appearances");
            activeFinish=available && (lit || painted)?next:null;
            lights=lit;
            blue=painted;
            updateFinishes(true);
            if(!available && lit) driver.sendMessage("Material variant unavailable. Particle fallback only.");
            else driver.sendMessage("Headlights "+lights+", body "+finish.get("body_color"));
        }
        // A material edit is applied once per visible connection. Reconcile tracking changes
        // at the same cadence as the lamps, without sending an appearance every tick.
        void updateFinishes(boolean changed) {
            if(activeFinish==null && finishes.isEmpty()) return;
            var visible=seat.getTrackedBy();
            finishes.entrySet().removeIf(e->{
                if(activeFinish!=null && e.getValue().active() && visible.contains(e.getKey())) return false;
                if(e.getValue().active()) e.getValue().close();
                return true;
            });
            if(activeFinish==null) return;
            for(var viewer:visible) {
                if(!viewer.isOnline()) continue;
                var handle=finishes.get(viewer);
                if(handle==null) finishes.put(viewer,display.appearance(RoverPlugin.this,viewer,5,activeFinish));
                else if(changed) handle.update(activeFinish,5);
            }
        }
        private Location at() {
            var p=drive.pose();
            // In this model the front bumper points toward local -Z.
            return new Location(world,p.x(),ground,p.z(),(float)(p.yaw()+180),0);
        }
        private Location seatPosition() {
            var point=display.bonePose("seat_driver");
            // Lower the marker by two author pixels to clear the visor at vanilla eye height.
            return new Location(world,point.x(),point.y()-2./16,point.z(),(float)drive.pose().yaw(),0);
        }
        void ride(Player p) {
            if(p.isInsideVehicle() || !seat.getPassengers().isEmpty() ||
                    seat.getLocation().distanceSquared(p.getLocation())>36 || !seat.addPassenger(p))
                throw new IllegalStateException("Stand within six blocks of the empty driver seat");
            parked=false;
        }
        void brake() { drive.stop(); parked=true; }

        // Conservative oriented footprint for this model only. Never request an unloaded chunk.
        private boolean clear(Drive.Pose p) {
            if(ground<=world.getMinHeight() || ground+3>=world.getMaxHeight()) return false;
            for(int u=-2;u<=2;u++) for(int v=-4;v<=4;v++) {
                var corner=p.local(u*.74,v*.71-.30);
                int x=(int)Math.floor(corner.x()), z=(int)Math.floor(corner.z());
                if(!world.isChunkLoaded(x>>4,z>>4)) return false;
                for(int y=0;y<=3;y++) {
                    var block=world.getBlockAt(x,ground+y,z);
                    if(!block.isPassable() || block.isLiquid()) return false;
                }
            }
            for(int i=0;i<4;i++) {
                var wheel=p.local(i%2==0?-1:1,i<2?Drive.WHEELBASE/2:-Drive.WHEELBASE/2);
                int x=(int)Math.floor(wheel.x()),z=(int)Math.floor(wheel.z());
                if(!world.isChunkLoaded(x>>4,z>>4)) return false;
                var floor=world.getBlockAt(x,ground-1,z);
                if(floor.isPassable() || floor.getBoundingBox().getMaxY()<ground-.125) return false;
            }
            return true;
        }

        private void pose() {
            double s=drive.steer();
            var edits=new LinkedHashMap<>(turn.sample(s<0?right:left,Math.abs(s)));
            edits.putAll(hinge.sample(open,doorFraction));
            double radius=large?1.08:1;
            double roll=drive.roll()/2;
            var q=new BoneOverride.Rotation(Math.sin(roll),0,0,Math.cos(roll));
            for(int i=0;i<4;i++) {
                double y=shocks[i].sample(heights[i]+(radius-1)*8.8,.05,false);
                edits.put(WHEELS[i],new BoneOverride(BoneOverride.Mode.REPLACE,
                    new BoneOverride.Translation(0,y,0),q,radius));
            }
            double bank=Math.toRadians(-4*s*drive.velocity()/.26)/2;
            edits.put("chassis",BoneOverride.rotate(0,0,Math.sin(bank),Math.cos(bank)));
            if(!edits.equals(previous)) {
                display.setBoneOverrides(edits);
                previous=edits;
            }
        }

        // Source pixels relative to front_clip. The world matrix includes yaw and body roll.
        private Location lamp(double x,double z) {
            var m=bumper;
            double y=3.625;
            return new Location(world,m[0]*x+m[1]*y+m[2]*z+m[3],
                m[4]*x+m[5]*y+m[6]*z+m[7],m[8]*x+m[9]*y+m[10]*z+m[11]);
        }
        private void beam() {
            var viewers=seat.getTrackedBy();
            if(viewers.isEmpty()) return;
            front.matrix(BonePoint.Space.WORLD,bumper,0);
            for(int side=-1;side<=1;side+=2) {
                var light=lamp(14.18*side,-4.8);
                // Replace the previous beam every four ticks instead of leaving long-lived sparks.
                var streak=new Particle.Trail(lamp(14.18*side,-12.8),LAMP_COLOR,LAMP_TICKS);
                for(var p:viewers) if(p.hasPermission(PERMISSION)) {
                    var pack=api.packState(p);
                    if(pack==PackState.LOADED || pack==PackState.UNMANAGED)
                        p.spawnParticle(Particle.TRAIL,light,1,0,0,0,0,streak);
                }
            }
        }

        void tick() {
            var p=getServer().getPlayer(owner);
            if(closed || p==null || p.getWorld()!=world || !p.hasPermission(PERMISSION) ||
                    !seat.isValid() || !display.isAlive()) { close(); return; }
            var controls=Drive.Input.PARK;
            if(seat.equals(p.getVehicle())) {
                var i=p.getCurrentInput();
                if(!i.isForward() && !i.isBackward()) parked=false;
                controls=new Drive.Input(i.isForward(),i.isBackward(),i.isLeft(),i.isRight(),parked || i.isJump());
            }
            var before=drive.pose();
            drive.step(controls,Drive.RADIUS*(large?1.08:1),this::clear);
            if(before!=drive.pose()) {
                // The client interpolates the seat separately. One tick lets the seat back
                // overtake the driver's camera during a turn at full speed.
                if(!display.move(at(),2)) { close(); return; }
                for(int i=0;i<4;i++) {
                    var wheel=drive.pose().local(i%2==0?-1:1,i<2?Drive.WHEELBASE/2:-Drive.WHEELBASE/2);
                    var block=world.getBlockAt((int)Math.floor(wheel.x()),ground-1,(int)Math.floor(wheel.z()));
                    heights[i]=(block.getBoundingBox().getMaxY()-ground)*16;
                }
            }
            doorFraction+=Math.clamp((door?1:0)-doorFraction,-1./15,1./15);
            boolean inspect=doorFraction>0 || seat.equals(p.getVehicle());
            if(geometryLod && detailed!=inspect) {
                display.geometryLevel(inspect?0:-1);
                detailed=inspect;
            }
            pose();
            var dest=seatPosition();
            var from=seat.getLocation();
            if((dest.distanceSquared(from)>1e-6 || from.getYaw()!=dest.getYaw()) &&
                    !seat.teleport(dest,io.papermc.paper.entity.TeleportFlag.EntityState.RETAIN_PASSENGERS)) {
                close(); return;
            }
            if((lights || activeFinish!=null) && ++age%LAMP_TICKS==0) {
                updateFinishes(false);
                if(lights && beams) beam();
            }
        }
        @Override public void close() {
            if(closed) return;
            closed=true;
            vehicles.remove(owner,this);
            for(var handle:finishes.values()) if(handle.active()) handle.close();
            finishes.clear();
            if(seat.isValid()) { seat.eject(); seat.remove(); }
            if(display.isAlive()) display.remove();
        }
    }
}

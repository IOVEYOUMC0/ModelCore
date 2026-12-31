package example;

import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import lab.modelcore.api.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Install only in a test server with the actor pack. /actorprobe accepts an existing mob UUID.
 * No command is dispatched from a clip. This example never changes health or applies damage.
 */
public final class ActorProbe extends JavaPlugin {
    private ModelBinding active;
    private AnimationController.Subscription subscription;
    private int count;

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if(args.length!=1) return false;
        if(args[0].equals("stop")) { cleanup(); return true; }
        var api=getServer().getServicesManager().load(ModelCoreService.class);
        if(!ModelCoreProbe.supports(api,2,"RUNTIME_ANIMATION","ENTITY_BINDING")) {
            sender.sendMessage("ModelCore API 2 revision 2 with entity binding is required.");
            return true;
        }
        try {
            var target=getServer().getEntity(UUID.fromString(args[0]));
            if(!(target instanceof LivingEntity mob) || target instanceof Player)
                throw new IllegalArgumentException("Choose a loaded non-player living mob.");
            runProbe(api,mob);
        } catch(RuntimeException error) {
            cleanup();
            getLogger().log(Level.WARNING,"ACTOR_FAIL",error);
        }
        return true;
    }

    private void runProbe(ModelCoreService api,LivingEntity mob) {
        cleanup();
        if(api.details("actor").isEmpty()) throw new IllegalStateException("Load the actor pack first.");
        UUID original=mob.getUniqueId();
        var binding=api.bindEntity(this,mob,"actor",BindingOptions.follow("actor_example"));
        active=binding;
        var display=binding.display();
        var controller=display.controller();
        controller.variables(Map.of("offset",5.0,"stride",1.0));
        count=0;
        subscription=controller.marker("attack_hit",event->{
            var tip=event.locator();
            count++;
            getLogger().info("ACTOR_HIT count="+count+" seconds="+event.seconds()+" world="+event.world()
                +" xyz="+tip.x()+","+tip.y()+","+tip.z()
                +" forward="+tip.world().get(2)+","+tip.world().get(6)+","+tip.world().get(10));
        });
        controller.trigger("attack");
        getLogger().info("ACTOR_START virtual="+display.virtual()+" parts="+display.entityIds().size());
        getServer().getScheduler().runTaskLater(this,()->{
            if(active!=binding) return;
            try {
                var snapshot=controller.snapshot();
                if(count!=1 || snapshot.faults()!=0 || !mob.isValid() || !mob.getUniqueId().equals(original))
                    throw new IllegalStateException("Unexpected lifecycle or event count "+snapshot);
                var manual=manualTrack(display);
                manual.stop(0);
                cleanup();
                if(binding.active() || api.binding(this,mob).isPresent() || display.isAlive())
                    throw new IllegalStateException("Binding still present after cleanup");
                getLogger().info("ACTOR_PASS hits="+count+" faults="+snapshot.faults()+" host="+mob.isValid());
            } catch(RuntimeException error) {
                getLogger().log(Level.WARNING,"ACTOR_FAIL",error);
            } finally { cleanup(); }
        },16);
    }

    /** For a model with runtime_animation enabled and no layers, use the same public controller. */
    public static AnimationController.Handle manualTrack(NativeDisplay display) {
        var c=display.controller();
        return c.play(new AnimationController.Track("manual","attack",AnimationController.Loop.ONCE,
            AnimationController.Blend.OVERRIDE,40,"arms",1,1,.05,true),AnimationController.Replay.RESTART);
    }
    private void cleanup() {
        if(subscription!=null) { subscription.close(); subscription=null; }
        if(active!=null) { active.close(); active=null; }
    }
    @Override public void onDisable() { cleanup(); }
}

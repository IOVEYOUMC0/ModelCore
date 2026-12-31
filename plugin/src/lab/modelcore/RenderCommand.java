package lab.modelcore;

import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.api.RenderPlan.Mode;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Player-owned previews. Does not change any shared or third-party display. */
final class RenderCommand {
    private RenderCommand() {}

    private static boolean menu(ModelCoreRuntime runtime,Player viewer) {
        return runtime.modules().supports(ModelCoreService.Feature.MENU_PREVIEW) && viewer.hasPermission(ModelCorePermissions.PREVIEW);
    }
    private static boolean world(ModelCoreRuntime runtime,Player viewer) {
        return runtime.modules().on(RuntimeModules.Key.WORLD) && viewer.hasPermission(ModelCorePermissions.WORLD);
    }
    static boolean available(ModelCoreRuntime runtime,CommandSender sender) {
        return runtime!=null && !RuntimeThreads.REGIONS && sender instanceof Player p && (menu(runtime,p)||world(runtime,p));
    }

    static List<String> choices(ModelCoreRuntime runtime,CommandSender sender,String[] args) {
        if(!available(runtime,sender)) return List.of();
        var viewer=(Player)sender;
        var options=new ArrayList<>(List.of("status","reset"));
        if(runtime.renderPreferences().settings().allowPlayer())
            options.addAll(List.of("quality","performance","compatibility"));
        if(menu(runtime,viewer)) options.add("menu");
        if(world(runtime,viewer) && runtime.packetDisplays()) options.addAll(List.of("show","stop"));
        if(args.length<=1) return options;
        String verb=args[0].toLowerCase(Locale.ROOT);
        if(!options.contains(verb)) return List.of();
        if(args.length==2 && Set.of("show","menu","status").contains(verb))
            return runtime.catalog().ids();
        return args.length==3 && verb.equals("show")?runtime.diagnosisClips(args[1]):List.of();
    }

    private static void report(ModelCoreRuntime runtime,Player player,RenderPlan plan) {
        player.sendMessage(runtime.message("render.report",Map.of("mode",plan.requested(),"target",plan.target(),
            "renderer",plan.actual(),"model",plan.model(),"shader",plan.shaderStatus(),
            "reason",plan.reasons().isEmpty()?"-":String.join(", ",plan.reasons()),
            "recovery",plan.recovery().isEmpty()?"-":plan.recovery())));
    }

    private static boolean usage(ModelCoreRuntime runtime,Player viewer) {
        viewer.sendMessage(runtime.message("render.help"));
        return true;
    }

    static boolean execute(ModelCoreRuntime runtime,CommandSender sender,String[] args) {
        if(!available(runtime,sender)) { sender.sendMessage(runtime.message("router.unknown")); return true; }
        Player p=(Player)sender;
        var api=runtime.api();
        var trials=runtime.compatibility();
        String verb=args.length==0?"status":args[0].toLowerCase(Locale.ROOT);
        try {
            switch(verb) {
                case "quality","performance","compatibility","reset" -> {
                    if(args.length!=1) return usage(runtime,p);
                    var selected=verb.equals("reset")?null:Mode.valueOf(verb.toUpperCase(Locale.ROOT));
                    if(selected!=null && !runtime.renderPreferences().settings().allowPlayer()) {
                        p.sendMessage(runtime.message("render.locked",runtime.renderPreferences().settings().mode().name()));
                        return true;
                    }
                    var next=trials.change(p,selected);
                    if(next!=null) report(runtime,p,next.plan());
                }
                case "status" -> {
                    if(args.length>2) return usage(runtime,p);
                    if(args.length==2) {
                        for(var target:SceneCapabilities.Target.values()) {
                            if(target==SceneCapabilities.Target.WORLD?!world(runtime,p):!menu(runtime,p)) continue;
                            report(runtime,p,api.renderPlan(p,args[1],target,Components.Style.NONE));
                        }
                        return true;
                    }
                }
                case "show" -> {
                    if(args.length<2 || !world(runtime,p)) return usage(runtime,p);
                    var plan=api.renderPlan(p,args[1],SceneCapabilities.Target.WORLD,Components.Style.NONE);
                    if(!plan.available()) { report(runtime,p,plan); return true; }
                    String action=args.length>2?String.join(" ",Arrays.copyOfRange(args,2,args.length)):null;
                    var handle=api.previewPrivately(runtime.plugin(),p,args[1],action);
                    report(runtime,p,handle.plan());
                    return true;
                }
                case "stop" -> {
                    if(args.length!=1 || !world(runtime,p)) return usage(runtime,p);
                    trials.stopPreview(p);
                }
                case "menu" -> {
                    if(args.length!=2 || !menu(runtime,p)) return usage(runtime,p);
                    open(runtime,p,args[1]);
                    return true;
                }
                default -> { p.sendMessage(runtime.message("render.help")); return true; }
            }
            p.sendMessage(runtime.message("render.mode",Map.of("mode",api.renderMode(p),
                "default",runtime.renderPreferences().settings().mode(),"player",runtime.renderPreferences().settings().allowPlayer())));
            if(args.length==0) p.sendMessage(runtime.message("render.help"));
        } catch(CompatibilityTrials.Rejected reason) {
            p.sendMessage(runtime.message("compat.failure."+reason.failure.name().toLowerCase(Locale.ROOT).replace('_','-')));
        } catch(IllegalArgumentException | IllegalStateException | UnsupportedOperationException bad) {
            p.sendMessage(runtime.message("render.error",String.valueOf(bad.getMessage())));
        }
        return true;
    }

    static void open(ModelCoreRuntime runtime,Player p,String id) {
        var api=runtime.api();
        var plan=api.renderPlan(p,id,SceneCapabilities.Target.MENU,Components.Style.NONE);
        report(runtime,p,plan);
        if(!plan.available()) return;
        var page=new MenuPreview.Page(id).turn(180);
        var active=api.openReadOnlyMenu(runtime.plugin(),p,page,ModelAccessProvider.ALLOW_ALL,render->{
            var chest=runtime.plugin().getServer().createInventory(null,54,render.title().append(Component.text(id)));
            if(render.portrait()==MenuPreview.Mode.RAY) {
                chest.setItem(45,new ItemStack(Material.ARROW));
                chest.setItem(46,new ItemStack(Material.COMPASS));
            }
            chest.setItem(53,new ItemStack(Material.BARRIER));
            return chest;
        },ReadOnlyMenu.Layout.bottomRow(),(current,slot)->plan.actual()==RenderPlan.Backend.THUMBNAIL?current:
            slot==45?current.turn(-22.5):slot==46?current.turn(22.5):current,()->{});
        if(active.isEmpty()) p.sendMessage(runtime.message("render.error","menu_unavailable"));
    }
}

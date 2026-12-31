package lessonprobe;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

/** A separate QA plugin. Only built when a local PlaceholderAPI jar is supplied. */
public final class MeterExpansion extends JavaPlugin {
    private int calls,pulses;
    private boolean registered;
    private final PlaceholderExpansion expansion=new PlaceholderExpansion(){
        public String getIdentifier(){return "mcqa";}
        public String getAuthor(){return "ModelCore QA";}
        public String getVersion(){return "1";}
        public boolean persist(){return true;}
        public String onRequest(OfflinePlayer viewer,String key){
            if(!getServer().isPrimaryThread())throw new IllegalStateException("Off-thread expansion");
            if(viewer==null)return null;
            calls++;
            getLogger().info("Reading "+key+" for "+viewer.getName()+" on owner thread");
            return switch(key){
                case "rpm" -> "317";
                case "viewer" -> viewer.getName();
                case "pulse" -> Integer.toString(300+ ++pulses);
                case "broken" -> throw new IllegalStateException("Expected QA failure");
                default -> null;
            };
        }
    };
    @Override public void onEnable(){
        registered=expansion.register();
        if(!registered)throw new IllegalStateException("Could not register mcqa");
    }
    @Override public void onDisable(){
        if(!registered)return;
        expansion.unregister();
        registered=false;
        getLogger().info("Removed mcqa after "+calls+" reads");
    }
}

package lab.modelcore;

import java.util.*;
import lab.modelcore.api.RenderPlan.Mode;
import org.bukkit.entity.Player;

/** No polling. The choice belongs to this Player connection, never a later login of the UUID. */
final class RenderPreferences {
    record Settings(Mode mode,boolean allowPlayer) {
        static Settings read(Map<String,Object> values) {
            String raw=String.valueOf(values.getOrDefault("network.render-mode","quality"));
            try {
                return new Settings(Mode.valueOf(raw.strip().toUpperCase(Locale.ROOT)),
                    (boolean)values.getOrDefault("network.player-render-mode",true));
            } catch(IllegalArgumentException e) {
                throw new IllegalArgumentException("network.render-mode expects quality, performance or compatibility");
            }
        }
    }
    private record Choice(Player player,Mode mode) {}
    private volatile Settings settings=new Settings(Mode.QUALITY,true);
    private final Map<UUID,Choice> overrides=new java.util.concurrent.ConcurrentHashMap<>();

    Settings settings() { return settings; }
    void settings(Settings value) {
        settings=Objects.requireNonNull(value);
        if(!value.allowPlayer()) overrides.clear();
    }
    Mode mode(Player player) {
        var config=settings;
        if(!config.allowPlayer() || overrides.isEmpty()) return config.mode();
        var choice=overrides.get(player.getUniqueId());
        return choice!=null && choice.player()==player?choice.mode():config.mode();
    }
    void select(Player player,Mode mode) {
        if(mode==null) { forget(player); return; }
        if(!settings.allowPlayer()) throw new IllegalStateException("player_render_mode_disabled");
        overrides.put(player.getUniqueId(),new Choice(player,mode));
    }
    void forget(Player player) {
        overrides.computeIfPresent(player.getUniqueId(),(id,old)->old.player()==player?null:old);
    }
    void clear() { overrides.clear(); }
}

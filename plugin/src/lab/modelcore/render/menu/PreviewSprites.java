package lab.modelcore.render.menu;

import java.util.concurrent.ConcurrentHashMap;
import lab.modelcore.api.ModelImage;
import lab.modelcore.api.ModelInfo;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

/** One catalog generation, at most one untinted sprite and three immutable bitmap rows per model.
 * Menu pages and asynchronous tooltips may read concurrently. No camera, player or item keys. */
public final class PreviewSprites {
    private final ConcurrentHashMap<String,Component> sprites=new ConcurrentHashMap<>();
    private record Row(String id,int row) {}
    private final ConcurrentHashMap<Row,Component> thumbnails=new ConcurrentHashMap<>();

    public Component sprite(ModelInfo model) {
        return sprites.computeIfAbsent(model.id(),ignored->new ModelImage(model).component());
    }

    public Component thumbnail(ModelInfo model,int row) {
        if(row<0 || row>2) throw new IllegalArgumentException("Invalid thumbnail row");
        return thumbnails.computeIfAbsent(new Row(model.id(),row),key->
            Component.text(new String(new char[]{(char)(0xe100+key.row()),(char)(0xe110+key.row())}))
                .font(Key.key("modelcore","menu/"+key.id())).color(TextColor.color(0xffffff))
                .shadowColor(ShadowColor.none()).decoration(TextDecoration.ITALIC,false)
                .decoration(TextDecoration.BOLD,false));
    }
}

package example;

import lab.modelcore.api.BonePoint;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.Plugin;

/** One private Paper label. Call update after changing the pose, and close with the owning lesson. */
public final class PartLabel implements AutoCloseable {
    /** Author pixels relative to the selected pivot. The world matrix already includes display scale. */
    public record Offset(double x,double y,double z) {
        public static final Offset ZERO=new Offset(0,0,0);
        public Offset {
            if(!(Math.abs(x)<=128 && Math.abs(y)<=128 && Math.abs(z)<=128))
                throw new IllegalArgumentException("Label offsets must be within -128..128 author pixels");
        }
        double coordinate(double[] matrix,int row) {
            int i=row*4;
            return matrix[i]*x+matrix[i+1]*y+matrix[i+2]*z+matrix[i+3];
        }
    }

    private final Plugin owner;
    private final Player viewer;
    private final BonePoint anchor;
    private final Component text;
    private final double[] matrix=new double[12];
    private final Location target;
    private final Offset offset;
    private TextDisplay entity;
    private boolean closed;

    public PartLabel(Plugin owner,Player viewer,BonePoint anchor,Component description) {
        this(owner,viewer,anchor,description,Offset.ZERO);
    }

    public PartLabel(Plugin owner,Player viewer,BonePoint anchor,Component description,Offset offset) {
        this.owner=owner;
        this.viewer=viewer;
        this.anchor=anchor;
        this.offset=offset;
        text=description.append(Component.newline()).append(Component.text("▼",NamedTextColor.GOLD));
        target=new Location(viewer.getWorld(),0,0,0);
    }

    public void update() {
        if(closed) return;
        var world=target.getWorld();
        if(!anchor.valid() || !viewer.isOnline() || viewer.isDead() || viewer.getWorld()!=world) {
            close();
            return;
        }
        if(!anchor.visible()) { hide(); return; }
        anchor.matrix(BonePoint.Space.WORLD,matrix,0);
        double x=offset.coordinate(matrix,0),y=offset.coordinate(matrix,1)+.35,z=offset.coordinate(matrix,2);
        if(!Double.isFinite(x+y+z) || y<world.getMinHeight() || y>=world.getMaxHeight()
                || !world.isChunkLoaded(((int)Math.floor(x))>>4,((int)Math.floor(z))>>4)) {
            hide();
            return;
        }
        if(entity!=null && !entity.isValid()) { close(); return; }
        if(entity!=null && x==target.getX() && y==target.getY() && z==target.getZ()) return;
        target.setX(x);
        target.setY(y);
        target.setZ(z);
        if(entity==null) {
            entity=world.spawn(target,TextDisplay.class,label->{
                label.setPersistent(false);
                label.setVisibleByDefault(false);
                label.setBillboard(Display.Billboard.CENTER);
                label.setTeleportDuration(1);
                label.setSeeThrough(false);
                label.setShadowed(true);
                label.setDefaultBackground(false);
                label.setBackgroundColor(Color.fromARGB(198,12,24,32));
                label.setTransformationMatrix(new org.joml.Matrix4f().scaling(1.4f));
                label.setLineWidth(160);
                label.text(text);
            });
            viewer.showEntity(owner,entity);
        } else if(!entity.teleport(target)) close();
    }

    private void hide() {
        if(entity!=null) { entity.remove(); entity=null; }
    }

    @Override public void close() { closed=true; hide(); }
}

package lab.modelcore;

import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import static lab.modelcore.DisplayPackets.*;

/** A display on the main thread. Virtual parts share their group's position and audience. */
final class DisplayPart {
    final ItemDisplay real;
    final PacketDisplays.Group group;
    final int wireId;
    private final UUID uuid;
    private ItemStack item;
    private Transformation transform;
    private Display.Brightness brightness;
    private int duration,teleport;
    private float range=1,width,height;
    private boolean dirty,start;
    private State sent;

    DisplayPart(ItemDisplay entity) {
        real=entity;
        uuid=entity.getUniqueId();
        group=null;
        wireId=0;
    }
    DisplayPart(PacketDisplays.Group group,int id,ItemStack item,Transformation transform) {
        this.group=group;
        real=null;
        uuid=UUID.randomUUID();
        wireId=id;
        this.item=item;
        this.transform=transform;
    }
    UUID getUniqueId() { return uuid; }
    boolean isValid() { return real==null ? !group.closed : real.isValid(); }
    World getWorld() { return real==null ? group.at.getWorld() : real.getWorld(); }
    float getPitch() { return real==null ? group.at.getPitch() : real.getPitch(); }
    boolean teleport(Location location) {
        return real==null ? group.move(location) : real.teleport(location);
    }
    void remove() {
        if(real==null) group.close();
        else real.remove();
    }
    ItemStack getItemStack() { return real==null ? item : real.getItemStack(); }
    void setItemStack(ItemStack value) {
        if(real!=null) real.setItemStack(value);
        else { item=value; group.dirty=dirty=true; }
    }
    Transformation getTransformation() { return real==null ? transform : real.getTransformation(); }
    // Internal immutable snapshot. External API arguments are copied at the boundary.
    void setTransformation(Transformation value) {
        if(real!=null) real.setTransformation(value);
        else { transform=value; group.dirty=dirty=true; }
    }
    void setBrightness(Display.Brightness value) {
        if(real!=null) real.setBrightness(value);
        else { brightness=value; group.dirty=dirty=true; }
    }
    int getInterpolationDuration() { return real==null ? duration : real.getInterpolationDuration(); }
    void setInterpolationDuration(int ticks) {
        if(real!=null) real.setInterpolationDuration(ticks);
        else { duration=ticks; group.dirty=dirty=true; }
    }
    int getInterpolationDelay() { return real==null ? 0 : real.getInterpolationDelay(); }
    void setInterpolationDelay(int ticks) {
        if(real!=null) real.setInterpolationDelay(ticks);
        else { start=true; group.dirty=dirty=true; }
    }
    int getTeleportDuration() { return real==null ? teleport : real.getTeleportDuration(); }
    void setTeleportDuration(int ticks) {
        if(real!=null) real.setTeleportDuration(ticks);
        else { teleport=ticks; group.dirty=dirty=true; }
    }
    float getViewRange() { return real==null ? range : real.getViewRange(); }
    void setViewRange(float value) {
        if(real!=null) real.setViewRange(value);
        else { range=value; group.dirty=dirty=true; }
    }
    void setDisplayWidth(float value) {
        if(real!=null) real.setDisplayWidth(value);
        else { width=value; group.dirty=dirty=true; }
    }
    void setDisplayHeight(float value) {
        if(real!=null) real.setDisplayHeight(value);
        else { height=value; group.dirty=dirty=true; }
    }

    State snapshot() { return sent; }
    // Compare the final value of the tick with the last published value. In particular a
    // bounds recalculation or several API calls can change a field and then put it back.
    int publish() {
        if(!dirty && sent!=null) return 0;
        var old=sent;
        sent=new State(item,transform,duration,teleport,range,width,height,brightness);
        dirty=false;
        int mask=start ? START : 0;
        start=false;
        if(old==null) return INITIAL;
        if(old.item()!=item && !old.item().equals(item)) mask|=ITEM;
        if(old.transform()!=transform) {
            var prev=old.transform();
            if(!prev.getTranslation().equals(transform.getTranslation())) mask|=TRANSLATION;
            if(!prev.getScale().equals(transform.getScale())) mask|=SCALE;
            if(!prev.getLeftRotation().equals(transform.getLeftRotation())) mask|=LEFT;
            if(!prev.getRightRotation().equals(transform.getRightRotation())) mask|=RIGHT;
        }
        if(old.duration()!=duration) mask|=DURATION;
        if(old.teleport()!=teleport) mask|=TELEPORT;
        if(old.range()!=range) mask|=RANGE;
        if(old.width()!=width) mask|=WIDTH;
        if(old.height()!=height) mask|=HEIGHT;
        if(!java.util.Objects.equals(old.brightness(),brightness)) mask|=BRIGHTNESS;
        // Several writes may cancel within the same server tick.
        return (mask & TRANSFORM) == 0 ? mask & ~START : mask;
    }
}

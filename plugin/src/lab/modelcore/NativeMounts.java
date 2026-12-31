package lab.modelcore;

import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.api.ModelAttachment.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.joml.Matrix4d;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/** The display itself remains the only animation player. A link owns its carrier, never its clock. */
final class NativeMounts {
    private final NativeDisplays.Group parent;
    final Map<String,Link> slots=new LinkedHashMap<>();
    NativeMounts(NativeDisplays.Group parent) { this.parent=parent; }
    private static int parts(NativeDisplays.Group group,int depth) {
        if(depth>8) throw new IllegalArgumentException("Attachment depth exceeds 8");
        int result=group.rig.groups();
        if(group.mounts!=null) for(var link:group.mounts.slots.values())
            result+=link.child==null?1:parts(link.child,depth+1);
        return result;
    }
    ModelAttachment install(String slot,String node,ItemStack stack,NativeDisplays.Group child,
                            Ownership ownership,Placement placement) {
        Objects.requireNonNull(placement);
        Objects.requireNonNull(ownership);
        if(slot==null || !slot.matches("[a-zA-Z0-9_./:-]{1,96}")) throw new IllegalArgumentException("Invalid attachment slot");
        int index=parent.bonePose.find(node);
        int depth=1;
        var root=parent;
        for(;;) {
            if(root==child) throw new IllegalArgumentException("Attachment cycle");
            if(root.mount==null) break;
            root=root.mount.parent();
            depth++;
        }
        if(depth>8) throw new IllegalArgumentException("Attachment depth exceeds 8");
        var old=slots.get(slot);
        if(child!=null) {
            child.requireAlive();
            if(child.source!=parent.source || !parent.sameRuntime(child) || child.world!=parent.world ||
                    child.packet==null || child.managed || child.hostBound || child.mount!=null)
                throw new IllegalArgumentException("Expected an independent, same-owner Native packet display in this world");
        }
        int before=old==null?0:old.child==null?1:parts(old.child,0);
        int after=child==null?1:parts(child,depth);
        if(parts(root,0)-before+after>parent.treeLimit())
            throw new IllegalStateException("Attachment part budget exhausted");
        var next=new Link(slot,node,index,child,ownership,placement);
        // Validate the complete starting transform before allocating any packet IDs.
        next.compute(parent,index);
        if(child==null) {
            if(Objects.requireNonNull(stack).isEmpty()) throw new IllegalArgumentException("Empty attachment item");
            var copy=stack.clone();
            parent.reserveView();
            try { next.item=new Item(next,parent,index,copy); }
            catch(RuntimeException | Error e) { parent.releaseView(); throw e; }
        }
        slots.put(slot,next);
        if(child!=null) child.mount=next;
        try {
            if(parent.looks!=null) parent.looks.linked(next);
        } catch(RuntimeException | Error failure) {
            if(child!=null) child.mount=null;
            if(old==null) slots.remove(slot); else slots.put(slot,old);
            next.dispose();
            throw failure;
        }
        if(child!=null) {
            child.refreshGate();
            child.refreshOverrides();
            child.recheck(null);
        }
        if(old!=null) old.dispose();
        return next;
    }
    void dirty() {
        for(var link:slots.values()) {
            link.next=Long.MIN_VALUE;
            if(link.item!=null) link.item.next=Long.MIN_VALUE;
        }
    }
    void move() {
        for(var link:slots.values()) {
            if(link.child!=null) {
                var child=link.child;
                if(parent.world!=child.world) {
                    child.migrateAttached(parent.at);
                } else if(!parent.at.equals(child.at)) child.follow(parent.at,0);
                if(child.mounts!=null) child.mounts.move();
            } else link.item.move();
        }
    }
    void update() {
        for(var link:slots.values()) {
            if(link.child==null) link.item.update();
            else {
                if(link.shown && link.child.needsPose() &&
                        (parent.syncActive || parent.worldTick()>=link.next)) {
                    link.compute(parent,link.index);
                    link.apply(link.child);
                    link.next=parent.worldTick()+parent.cadence();
                }
                if(link.child.looks!=null) link.child.looks.render();
                if(link.child.mounts!=null) link.child.mounts.update();
            }
        }
    }
    void recheck(Player viewer) {
        for(var link:slots.values()) link.recheck(viewer);
    }
    void close() {
        for(var slot:List.copyOf(slots.values())) slot.close();
        slots.clear();
    }

    /** Each item uses one private filtered packet group, with no empty bone entities. */
    final class Item {
        final Link link;
        final NativeDisplays.Group anchor;
        final int index;
        final PacketDisplays.Group packet;
        final DisplayPart part;
        long next=Long.MIN_VALUE;
        Item(Link link,NativeDisplays.Group anchor,int index,ItemStack copy) {
            this.link=link;
            this.anchor=anchor;
            this.index=index;
            packet=parent.transport().create(anchor.at,(p,r)->link.close(),()->next=Long.MIN_VALUE);
            packet.inherit(parent.packet);
            try {
                packet.filter(viewer->link.permits(viewer) && parent.visual(viewer)==anchor);
                packet.motion(parent.lodDistance(),parent.margin());
                part=packet.add(copy,link.snapshot());
                part.setViewRange(parent.entities.getFirst().getViewRange());
                packet.track();
            } catch(RuntimeException | Error e) { packet.close(); throw e; }
        }
        void move() {
            if(!packet.at.equals(parent.at)) packet.moveLoaded(parent.at);
        }
        void update() {
            if(!packet.watching()) return;
            long now=parent.worldTick();
            if(!parent.syncActive && now<next) return;
            int cadence=parent.syncActive?1:parent.cadence(packet.nearest);
            int ticks=parent.interpolate && next!=Long.MIN_VALUE && !parent.syncActive?cadence:0;
            next=now+cadence;
            link.compute(anchor,index);
            var t=part.getTransformation();
            if(t.getTranslation().equals(link.translation) && t.getLeftRotation().equals(link.rotation) &&
                    t.getScale().x==link.size) return;
            if(parent.syncActive) parent.syncSample(packet); else packet.sample(parent.farTicks());
            part.setInterpolationDuration(ticks);
            if(ticks>0) part.setInterpolationDelay(0);
            part.setTransformation(link.snapshot());
        }
        void close() {
            packet.close();
            parent.releaseView();
        }
    }

    final class Link implements ModelAttachment {
        private final String slot,node;
        final int index;
        final NativeDisplays.Group child;
        final Ownership ownership;
        private final Matrix4d matrix=new Matrix4d();
        private final Vector3d position=new Vector3d();
        private final Quaterniond orientation=new Quaterniond();
        private final Vector3f translation=new Vector3f(),originalOffset;
        private final Quaternionf rotation=new Quaternionf(),originalRotation;
        private final float originalScale;
        private float size;
        private Placement placement;
        boolean shown=true,disposed;
        long next=Long.MIN_VALUE;
        Item item;
        Link(String slot,String node,int index,NativeDisplays.Group child,Ownership ownership,Placement placement) {
            this.slot=slot; this.node=node; this.index=index; this.child=child;
            this.ownership=ownership; this.placement=placement;
            originalOffset=child==null?null:new Vector3f(child.offset);
            originalRotation=child==null?null:new Quaternionf(child.parent);
            originalScale=child==null?1:child.scale;
        }
        NativeDisplays.Group parent() { return parent; }
        Item copyItem(NativeDisplays.Group view,int index) {
            return new Item(this,view,index,item.part.getItemStack());
        }
        void compute(NativeDisplays.Group base,int point) {
            base.sampleCurrent();
            matrix.translation(base.offset.x,base.offset.y,base.offset.z).rotate(base.parent).scale(base.scale);
            compose(base,point);
        }
        // A logical child query must not depend on the last network update.
        // Reconstruct the chain into the links' existing scratch matrices without
        // touching the child's published transform, scheduling or packet state.
        org.bukkit.Location queryAnchor() {
            parent.requestPose();
            parent.sampleCurrent();
            var ancestor=parent.mount;
            var anchor=ancestor==null?parent.at:ancestor.queryAnchor();
            if(ancestor==null)
                matrix.translation(parent.offset.x,parent.offset.y,parent.offset.z).rotate(parent.parent).scale(parent.scale);
            else matrix.set(ancestor.matrix);
            compose(parent,index);
            return anchor;
        }
        void queryRoot(Matrix4d out) {
            var anchor=queryAnchor();
            NativeBonePose.root(out,anchor,translation,rotation,size);
        }
        void queryBones(RuntimeBones.Buffer buffer,int clip,double phase) {
            var anchor=queryAnchor();
            buffer.world(clip,phase,anchor,translation,rotation,size,size,size,null,child.bonePose);
        }
        private void compose(NativeDisplays.Group base,int point) {
            base.bonePose.mount(point,matrix);
            matrix.getTranslation(position);
            double scale=placement.inheritScale()?matrix.getScale(newScale).x:1;
            if(placement.inheritRotation()) matrix.getUnnormalizedRotation(orientation).normalize();
            else orientation.identity();
            var q=placement.rotation();
            matrix.translation(position).rotate(orientation).scale(scale)
                .translate(placement.x(),placement.y(),placement.z())
                .rotate(orientation.set(q.x(),q.y(),q.z(),q.w())).scale(placement.scale());
            if(child!=null) matrix.translate(originalOffset.x,originalOffset.y,originalOffset.z)
                .rotate(originalRotation).scale(originalScale);
            matrix.getTranslation(position);
            translation.set((float)position.x,(float)position.y,(float)position.z);
            matrix.getUnnormalizedRotation(rotation).normalize();
            size=(float)matrix.getScale(newScale).x;
            if(!translation.isFinite() || !rotation.isFinite() || !(size>=1e-6f && size<=65536))
                throw new IllegalArgumentException("Attachment transform out of range");
        }
        private final Vector3d newScale=new Vector3d();
        void apply(NativeDisplays.Group target) {
            target.mountTransform(translation,rotation,size);
        }
        Transformation snapshot() { return new Transformation(translation,rotation,new Vector3f(size),new Quaternionf()); }
        void recheck(Player viewer) {
            if(child==null) item.packet.recheck(viewer);
            else child.recheck(viewer);
        }
        boolean permits(Player viewer) {
            return !disposed && shown && parent.accepts(viewer) && parent.slotVisible(viewer,this);
        }
        public String slot() { return slot; }
        public String node() { return node; }
        public boolean active() { ExternalDisplays.requireMain(); return !disposed && slots.get(slot)==this; }
        public Optional<NativeDisplay> child() { return Optional.ofNullable(child); }
        private void check() { if(!active()) throw new IllegalStateException("Attachment retired"); }
        public boolean visible() { check(); return shown; }
        public void visible(boolean value) {
            check();
            if(shown==value) return;
            shown=value;
            next=Long.MIN_VALUE;
            recheck(null);
            if(item!=null && parent.looks!=null) parent.looks.recheck(null);
        }
        public Status status(Player viewer) {
            if(!active()) return Status.RETIRED;
            if(parent.looks!=null && parent.looks.point(viewer,this)<0) return Status.MISSING_POINT;
            return permits(viewer)?Status.VISIBLE:Status.HIDDEN;
        }
        public Placement placement() { check(); return placement; }
        public void placement(Placement next) {
            check();
            var old=placement;
            placement=Objects.requireNonNull(next);
            try { compute(parent,index); }
            catch(RuntimeException e) { placement=old; throw e; }
            dirty();
            if(parent.looks!=null) parent.looks.dirty();
        }
        void dispose() {
            if(disposed) return;
            disposed=true;
            if(parent.looks!=null) parent.looks.unlinked(this);
            if(item!=null) item.close();
            if(child!=null && child.mount==this) {
                child.mount=null;
                if(child.isAlive()) {
                    if(ownership==Ownership.TRANSFER) child.remove();
                    else {
                        if(child.looks!=null) child.looks.refreshAll();
                        child.refreshGate();
                        child.mountTransform(originalOffset,originalRotation,originalScale);
                        child.refreshOverrides();
                    }
                }
            }
        }
        public void close() {
            ExternalDisplays.requireMain();
            if(!slots.remove(slot,this)) return;
            dispose();
            if(slots.isEmpty()) parent.emptyMounts();
        }
    }
}

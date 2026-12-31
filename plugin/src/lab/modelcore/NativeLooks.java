package lab.modelcore;

import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.api.NativeDisplay.Representation;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Sparse per-connection overlays. Equivalent results share a packet group.
 * A mirror reads the original clock and never constructs an animation controller. */
final class NativeLooks {
    private final NativeDisplays.Group base;
    private final Map<Player,List<Layer>> layers=new IdentityHashMap<>();
    private final Map<Player,Selection> selected=new IdentityHashMap<>();
    private final Map<Key,Mirror> mirrors=new LinkedHashMap<>();
    private long sequence;
    NativeLooks(NativeDisplays.Group base) { this.base=base; }

    void resumeAutomaticLod() {
        for(var mirror:mirrors.values()) if(mirror.view.inheritsGeometry)
            mirror.view.packet.resumeAutomaticLod();
    }

    private record Key(Catalog.Model model,int clip,boolean follow,BitSet hidden,BitSet parts,
                       NativeDisplays.Group upstream,BoneConstraints constraints) {}
    private record Selection(Mirror mirror,Representation representation,Map<String,Boolean> slots) {}
    private final class Layer implements ViewerAppearance.Handle {
        Plugin owner;
        Player viewer;
        int priority;
        long order;
        ViewerAppearance appearance;
        // An action-only layer can select a different physical page even if
        // the logical model and its first page survive catalog publication.
        String actionRoot,actionPage;
        Layer(Plugin owner,Player viewer) { this.owner=owner; this.viewer=viewer; }
        public boolean active() { ExternalDisplays.requireMain(); return owner!=null && base.isAlive(); }
        public ViewerAppearance value() { return appearance; }
        public void update(ViewerAppearance next,int priority) {
            if(!active() || !owner.isEnabled() || !viewer.isOnline()) throw new IllegalStateException("Appearance retired");
            var old=appearance;
            long stamp=order;
            int prior=this.priority;
            appearance=Objects.requireNonNull(next);
            var oldRoot=actionRoot;
            var oldPage=actionPage;
            actionRoot=actionPage=null;
            this.priority=priority;
            order=++sequence;
            try { refresh(viewer); }
            catch(RuntimeException | Error e) {
                appearance=old; order=stamp; this.priority=prior;
                actionRoot=oldRoot; actionPage=oldPage;
                throw e;
            }
        }
        void revoke() { owner=null; viewer=null; }
        public void close() {
            ExternalDisplays.requireMain();
            if(owner==null) return;
            var player=viewer;
            var list=layers.get(player);
            list.remove(this);
            if(list.isEmpty()) layers.remove(player);
            revoke();
            restore(player);
        }
    }
    ViewerAppearance.Handle install(Plugin plugin,Player viewer,int priority,ViewerAppearance value) {
        if(!plugin.isEnabled() || !viewer.isOnline()) throw new IllegalArgumentException("Inactive plugin or connection");
        var list=layers.computeIfAbsent(viewer,k->new ArrayList<>());
        if(list.size()>=32) throw new IllegalStateException("Appearance limit of 32 layers per viewer");
        var layer=new Layer(plugin,viewer);
        list.add(layer);
        try { layer.update(value,priority); return layer; }
        catch(RuntimeException | Error e) {
            list.remove(layer);
            if(list.isEmpty()) layers.remove(viewer);
            releaseIfEmpty();
            throw e;
        }
    }
    NativeDisplays.Group visual(Player viewer) {
        var s=selected.get(viewer);
        return s==null || s.mirror==null?base:s.mirror.view;
    }
    int point(Player viewer,NativeMounts.Link link) {
        var s=selected.get(viewer);
        return s==null || s.mirror==null?link.index:s.mirror.points.getOrDefault(link,-1);
    }
    boolean visible(Player viewer,NativeMounts.Link link) {
        var s=selected.get(viewer);
        if(s==null) return true;
        if(!s.slots.getOrDefault(link.slot(),true)) return false;
        if(s.mirror==null) return true;
        int index=point(viewer,link);
        return index>=0 && !s.mirror.key.hidden.get(index);
    }
    ViewerAppearance.State state(Player viewer) {
        var s=selected.get(viewer);
        var target=visual(viewer);
        var hidden=new LinkedHashSet<String>();
        if(s!=null && s.mirror!=null) {
            var bits=s.mirror.key.hidden;
            var nodes=target.rig.controls();
            for(int i=bits.nextSetBit(0);i>=0;i=bits.nextSetBit(i+1)) hidden.add(nodes.nodes().get(i).key());
        }
        return new ViewerAppearance.State(target.model.id(),target.timing.name(),base.progress(),
            base.representation(viewer),hidden,s==null?Map.of():s.slots);
    }
    void forget(Player viewer) {
        var removed=layers.remove(viewer);
        if(removed!=null) for(var layer:removed) layer.revoke();
        apply(viewer,null);
    }
    void clear(Plugin owner) {
        for(var viewer:List.copyOf(layers.keySet())) {
            var list=layers.get(viewer);
            if(list.removeIf(layer->{
                if(layer.owner!=owner) return false;
                layer.revoke();
                return true;
            })) {
                if(list.isEmpty()) layers.remove(viewer);
                restore(viewer);
            }
        }
    }
    void clearConstraints() {
        for(var player:List.copyOf(layers.keySet())) {
            var values=layers.get(player);
            if(values==null) continue;
            if(values.removeIf(layer->{
                if(layer.appearance.constraints()==null) return false;
                layer.revoke();
                return true;
            })) {
                if(values.isEmpty()) layers.remove(player);
                restore(player);
            }
        }
    }
    void reset() {
        // Include selections inherited from a parent even when this display has no explicit layers.
        for(var list:layers.values()) for(var layer:list) layer.revoke();
        layers.clear();
        for(var player:List.copyOf(selected.keySet())) apply(player,null);
        releaseIfEmpty();
    }
    void shutdown() {
        for(var list:layers.values()) for(var layer:list) layer.revoke();
        layers.clear();
        for(var mirror:mirrors.values()) mirror.close();
        mirrors.clear();
        selected.clear();
        base.removeLooks();
    }
    private void releaseIfEmpty() {
        if(layers.isEmpty() && selected.isEmpty() && mirrors.isEmpty()) base.removeLooks();
    }
    void recheck(Player viewer) {
        for(var mirror:mirrors.values()) mirror.recheck(viewer);
    }
    void interpolation(int ticks) {
        for(var mirror:mirrors.values()) mirror.view.packetInterpolation(ticks);
    }
    void move() {
        for(var mirror:mirrors.values()) mirror.move();
    }
    boolean watching() {
        for(var mirror:mirrors.values()) if(mirror.view.packet.watching()) return true;
        return false;
    }
    void dirty() { for(var mirror:mirrors.values()) mirror.view.next=Long.MIN_VALUE; }
    void copyLayers(Map<Player,Representation> layers) {
        selected.forEach((p,s)->{ if(s.representation!=null) layers.put(p,s.representation); });
    }
    void prepareTransform(Player viewer) {
        var s=selected.get(viewer);
        if(s!=null && s.mirror!=null) {
            if(base.mount!=null && base.mount.parent().looks!=null)
                base.mount.parent().looks.prepareTransform(viewer);
            s.mirror.transform();
        }
    }
    private static boolean compatible(String id,ArtifactStore.Build before,ArtifactStore.Build after) {
        int old=before.catalog().find(id),next=after.catalog().find(id);
        return old>=0 && next>=0 && before.catalog().get(old).equals(after.catalog().get(next)) &&
            after.rigs().containsKey(id) && Objects.equals(before.rigVersions().get(id),after.rigVersions().get(id));
    }
    void migrate(ArtifactStore.Build before,ArtifactStore.Build after) {
        for(var mirror:mirrors.values()) {
            var view=mirror.view;
            var id=view.model.id();
            if(compatible(id,before,after)) view.rig=after.rigs().get(id);
        }
        for(var viewer:List.copyOf(layers.keySet())) {
            var list=layers.get(viewer);
            if(list.removeIf(layer->{
                var id=layer.appearance.model();
                if(layer.actionPage!=null && compatible(layer.actionRoot,before,after) &&
                        !compatible(layer.actionPage,before,after)) id=layer.actionPage;
                else {
                    if(id.isEmpty()) return false;
                    try {
                        if(compatible(base.publisher().nativeModel(id).id(),before,after)) return false;
                    } catch(IllegalArgumentException missing) { /* layer expires below */ }
                }
                base.warn("Removed incompatible appearance "+id+" from "+base.model.id());
                layer.revoke();
                return true;
            })) {
                if(list.isEmpty()) layers.remove(viewer);
                restore(viewer);
            }
        }
    }
    void render() {
        for(var mirror:mirrors.values()) mirror.render();
    }
    int groups() { return mirrors.size(); }
    void linked(NativeMounts.Link link) {
        try {
            for(var mirror:mirrors.values()) mirror.add(link);
            if(link.child!=null) refreshAll();
        } catch(RuntimeException | Error e) { unlinked(link); throw e; }
    }
    void unlinked(NativeMounts.Link link) {
        for(var mirror:mirrors.values()) mirror.remove(link);
    }
    void refreshAll() {
        var staged=new ArrayList<Runnable>();
        var rollback=new ArrayDeque<Runnable>();
        try {
            for(var viewer:selected.keySet()) {
                var upstream=base.mount==null?null:base.mount.parent().visual(viewer);
                prepare(viewer,upstream,staged,rollback);
            }
        } catch(RuntimeException | Error e) {
            while(!rollback.isEmpty()) rollback.pop().run();
            throw e;
        }
        for(var step:staged) step.run();
    }
    private void restore(Player player) {
        try { refresh(player); }
        catch(RuntimeException e) {
            // A lower layer may refer to resources that disappeared while masked.
            base.warn("Cannot restore viewer appearance: "+e.getMessage());
            forget(player);
        }
    }
    private void refresh(Player viewer) {
        var staged=new ArrayList<Runnable>();
        var rollback=new ArrayDeque<Runnable>();
        try {
            var upstream=base.mount==null?null:base.mount.parent().visual(viewer);
            prepare(viewer,upstream,staged,rollback);
        } catch(RuntimeException | Error e) {
            while(!rollback.isEmpty()) rollback.pop().run();
            throw e;
        }
        for(var step:staged) step.run();
    }
    private void prepare(Player viewer,NativeDisplays.Group upstream,List<Runnable> staged,Deque<Runnable> rollback) {
        var list=layers.getOrDefault(viewer,List.of());
        if(!list.isEmpty()) list.sort(Comparator.comparingInt((Layer l)->l.priority).thenComparingLong(l->l.order));
        String model="",animation="";
        Layer modelLayer=null,animationLayer=null;
        Representation representation=null;
        BoneConstraints constraints=null;
        var slots=new HashMap<String,Boolean>();
        var rules=new ArrayList<ViewerAppearance.Visibility>();
        for(var l:list) {
            var a=l.appearance;
            if(!a.model().isEmpty()) { model=a.model(); modelLayer=l; }
            if(!a.animation().isEmpty()) { animation=a.animation(); animationLayer=l; }
            if(a.representation()!=null) representation=a.representation();
            if(a.constraints()!=null) {
                base.requirePoints();
                constraints=a.constraints();
            }
            slots.putAll(a.attachments());
            rules.addAll(a.nodes());
        }
        var packs=base.publisher();
        var target=model.isEmpty()?base.model:packs.nativeModel(model);
        String root=target.id();
        boolean same=target.id().equals(base.model.id());
        boolean follow=animation.isEmpty() && same;
        int clip=base.animation.animation();
        if(!follow) {
            PackPublisher.Action action;
            if(!animation.isEmpty()) action=packs.action(target,animation);
            else {
                try { action=packs.action(target,base.timing.name()); }
                catch(IllegalArgumentException missing) { action=new PackPublisher.Action(target,DisplayAnimation.standard(0)); }
            }
            target=action.model();
            clip=action.choice().animation();
        }
        var rig=packs.rig(target.id());
        if(rig==null && (same && follow)) rig=base.rig;
        if(rig==null) throw new IllegalArgumentException("No Native rig for "+target.id());
        var hidden=new BitSet();
        var controls=rig.controls();
        if(!rules.isEmpty() && controls==null)
            throw new UnsupportedOperationException("Recompile "+target.id()+" with runtime_bones");
        var visibility=rules.isEmpty()?null:controls.visibility();
        for(var rule:rules) {
            int at=controls.resolve(rule.node());
            for(int i=0;i<controls.nodes().size();i++) if(controls.matches(i,at,rule.subtree())) hidden.set(i,!rule.visible());
            visibility.set(at,rule.subtree(),rule.visible());
        }
        var parts=visibility==null?new BitSet():visibility.hiddenParts();
        if(upstream!=null && upstream==base.mount.parent()) upstream=null;
        boolean different=constraints!=null || !follow || !hidden.isEmpty() || !parts.isEmpty() || upstream!=null;
        if(representation!=null && (!base.supports(representation) ||
                representation!=Representation.PARTS && (different || base.controlled() || base.syncActive && representation==Representation.RAY)))
            throw new UnsupportedOperationException("Incompatible explicit representation "+representation);
        Mirror mirror=null;
        if(different) {
            var key=new Key(target,clip,follow,hidden,parts,upstream,constraints);
            mirror=mirrors.get(key);
            if(mirror==null) {
                if(mirrors.size()>=32) throw new IllegalStateException("Appearance group budget exhausted");
                var created=new Mirror(key,rig);
                mirrors.put(key,created);
                rollback.push(()->{ mirrors.remove(key); created.close(); releaseIfEmpty(); });
                mirror=created;
            }
        }
        if(representation!=null && representation!=Representation.PARTS) {
            base.reserveRepresentation(representation);
            var kind=representation;
            rollback.push(()->base.trimRepresentation(kind));
        }
        var next=list.isEmpty() && mirror==null?null:new Selection(mirror,representation,Map.copyOf(slots));
        Layer source=animationLayer!=null?animationLayer:modelLayer;
        String page=target.id();
        staged.add(()->{
            if(source!=null) {
                source.actionRoot=root;
                source.actionPage=root.equals(page)?null:page;
            }
            apply(viewer,next);
        });
        if(base.mounts!=null) for(var link:base.mounts.slots.values()) if(link.child!=null) {
            var child=link.child;
            if(mirror!=null || child.looks!=null) {
                var looks=child.ensureLooks();
                rollback.push(looks::releaseIfEmpty);
                looks.prepare(viewer,mirror==null?base:mirror.view,staged,rollback);
            }
        }
    }
    private void apply(Player player,Selection next) {
        var previous=next==null?selected.remove(player):selected.put(player,next);
        if(next!=null && next.mirror!=null) next.mirror.count++;
        if(previous!=null && previous.mirror!=null && --previous.mirror.count==0) {
            var mirror=previous.mirror;
            mirrors.remove(mirror.key);
            mirror.close();
        }
        base.layerRepresentation(player,next==null?null:next.representation);
        base.refreshGate();
        base.recheck(player);
        releaseIfEmpty();
    }
    private final class Mirror {
        final Key key;
        final NativeDisplays.Group view;
        final Map<NativeMounts.Link,Integer> points=new IdentityHashMap<>();
        final Map<NativeMounts.Link,NativeMounts.Item> items=new IdentityHashMap<>();
        int count;
        Mirror(Key key,lab.modelcore.compiler.NativeRig rig) {
            this.key=key;
            view=base.mirror(key.model,rig,key.clip,key.follow,key.parts,key.constraints);
            try {
                if(base.mounts!=null) for(var link:base.mounts.slots.values()) add(link);
            } catch(RuntimeException | Error e) { close(); throw e; }
        }
        void add(NativeMounts.Link link) {
            if(view.bonePose==null) return;
            int index;
            try { index=view.bonePose.find(link.node()); }
            catch(IllegalArgumentException missing) { return; }
            points.put(link,index);
            if(link.item!=null && !key.hidden.get(index)) {
                base.reserveView();
                try {
                    link.compute(view,index);
                    items.put(link,link.copyItem(view,index));
                } catch(RuntimeException | Error e) { base.releaseView(); throw e; }
            }
        }
        void remove(NativeMounts.Link link) {
            points.remove(link);
            var item=items.remove(link);
            if(item!=null) item.close();
        }
        void recheck(Player viewer) {
            view.packet.recheck(viewer);
            for(var item:items.values()) item.packet.recheck(viewer);
        }
        void move() {
            if(!view.at.equals(base.at)) {
                view.at.setWorld(base.world);
                view.world=base.world;
                view.at.setX(base.at.getX()); view.at.setY(base.at.getY()); view.at.setZ(base.at.getZ());
                view.at.setYaw(base.at.getYaw()); view.at.setPitch(base.at.getPitch());
                view.packet.moveLoaded(view.at);
                view.next=Long.MIN_VALUE;
            }
            for(var item:items.values()) item.move();
        }
        boolean transform() {
            if(key.upstream==null) view.mountTransform(base.offset,base.parent,base.scale);
            else {
                var link=base.mount;
                int node=key.upstream.bonePose==null?-1:key.upstream.mirrorPoint(link);
                if(node<0) return false;
                link.compute(key.upstream,node);
                link.apply(view);
            }
            if(view.inheritsPose && view.bonePose!=base.bonePose)
                view.bonePose.inherit(base.bonePose);
            return true;
        }
        void render() {
            if(!view.packet.watching()) return;
            long now=base.worldTick();
            boolean wake=view.next==Long.MIN_VALUE;
            if(now>=view.next || base.syncActive) {
                if(!transform()) return;
                int cadence=base.syncActive?1:base.cadence(view.packet.nearest);
                if(base.syncActive) base.syncSample(view.packet); else view.packet.sample(base.farTicks());
                view.draw(key.clip,base.progress(),base.interpolate && !wake && !base.syncActive?cadence:0,true);
                view.next=now+cadence;
            }
            for(var item:items.values()) item.update();
        }
        void close() {
            for(var item:items.values()) item.close();
            items.clear();
            points.clear();
            view.packet.close();
            base.releaseMirrors(view.rig.groups());
        }
    }
    int mirrorPoint(NativeDisplays.Group view,NativeMounts.Link link) {
        for(var m:mirrors.values()) if(m.view==view) return m.points.getOrDefault(link,-1);
        return -1;
    }
}

package lab.modelcore;

import java.util.*;
import java.util.function.Supplier;
import lab.modelcore.api.*;
import lab.modelcore.api.NativeDisplay.Reason;
import org.bukkit.Location;
import org.bukkit.entity.*;
import org.bukkit.plugin.Plugin;

/** Paper-only. One binding per host means one visibility lease per host/connection pair. */
final class BoundEntities {
    private final Plugin plugin;
    private final PackPublisher packs;
    private final NativeDisplays displays;
    private final Map<UUID,Binding> claims=new HashMap<>();
    private final Map<Entity,Binding> live=new IdentityHashMap<>();
    int activeCount() { return live.size(); }
    private final Map<NativeDisplays.Group,Tail> tails=new IdentityHashMap<>();
    private final Map<LivingEntity,Set<Player>> retry=new IdentityHashMap<>();
    private boolean closed;

    BoundEntities(Plugin plugin,PackPublisher packs,NativeDisplays displays) {
        this.plugin=plugin;
        this.packs=packs;
        this.displays=displays;
    }
    boolean empty() { return live.isEmpty(); }
    private void requireOwner(Plugin owner) {
        if(closed || !plugin.isEnabled() || !owner.isEnabled() ||
                plugin.getServer().getPluginManager().getPlugin(owner.getName())!=owner)
            throw new IllegalStateException("Expected a current enabled binding owner");
    }
    private void check(Plugin owner,LivingEntity host) {
        requireOwner(owner);
        if(host instanceof HumanEntity || host instanceof ArmorStand || host instanceof ComplexLivingEntity)
            throw new UnsupportedOperationException("Managed bindings support ordinary non-player living entities");
        if(!host.isValid() || host.isDead()) throw new IllegalArgumentException("Binding host is not alive");
    }
    Optional<ModelBinding> find(Plugin owner,LivingEntity host) {
        requireOwner(owner);
        var entry=live.get(host);
        return entry!=null && entry.owner==owner && entry.active()?Optional.of(entry):Optional.empty();
    }
    ModelBinding bind(Plugin owner,LivingEntity host,String model,BindingOptions options,
                      Supplier<ModelCoreServiceImpl.Snapshot> catalog) {
        check(owner,host);
        if(BindingDeclaration.read(host)!=null)
            throw new IllegalStateException("Host has a saved binding, restore or clear it first");
        return create(owner,host,model,options,catalog,null);
    }
    Optional<ModelBinding> restore(Plugin owner,LivingEntity host,BindingOptions.ViewerPolicy policy,
                                   Supplier<ModelCoreServiceImpl.Snapshot> catalog) {
        check(owner,host);
        if(live.containsKey(host)) return find(owner,host);
        var saved=BindingDeclaration.read(host);
        if(saved==null || !saved.owner().equals(owner.getName())) return Optional.empty();
        if(saved.requiresPolicy() && policy==null)
            throw new IllegalArgumentException("Restoring this binding requires a fresh visibility policy");
        return Optional.of(create(owner,host,saved.model(),saved.options().withPolicy(policy),catalog,saved));
    }
    boolean clear(Plugin owner,LivingEntity host) {
        requireOwner(owner);
        var entry=live.get(host);
        if(entry!=null) {
            if(entry.owner!=owner) return false;
            entry.close();
            return true;
        }
        if(!host.isValid() || claims.containsKey(host.getUniqueId())) return false;
        var saved=BindingDeclaration.read(host);
        if(saved==null || !saved.owner().equals(owner.getName())) return false;
        BindingDeclaration.write(host,saved,null);
        return true;
    }
    private Binding create(Plugin owner,LivingEntity host,String model,BindingOptions options,
                           Supplier<ModelCoreServiceImpl.Snapshot> catalog,BindingDeclaration saved) {
        if(options.mode()==BindingOptions.Mode.REPLACE && options.policy()==null)
            throw new IllegalArgumentException("REPLACE requires an independent viewer eligibility policy");
        if(options.migrate() && packs.virtual==null)
            throw new UnsupportedOperationException("Cross-world migration requires packet displays");
        var entry=new Binding(owner,host,options,catalog,saved);
        if(claims.putIfAbsent(entry.id,entry)!=null) throw new IllegalStateException("Binding already exists");
        try {
            entry.install(model,saved==null?Map.of():saved.variables());
            return entry;
        } catch(RuntimeException | Error error) {
            claims.remove(entry.id,entry);
            throw error;
        }
    }

    void teleported(Entity entity) {
        var entry=live.get(entity);
        if(entry!=null) entry.motion.teleported();
    }
    void removed(Entity host,boolean unload) {
        var entry=live.get(host);
        if(entry==null) return;
        entry.group.retire(null,unload?Reason.HOST_UNLOADED:Reason.HOST_REMOVED);
    }
    void death(LivingEntity host) {
        var entry=live.get(host);
        if(entry==null) return;
        var old=entry.group;
        try {
            if(host.isValid() && entry.options.deathTicks()>0 && old.isAlive() &&
                    old.runtime!=null && old.runtime.hasTrigger("death") && !entry.views.isEmpty())
                entry.deathVisual();
        } catch(RuntimeException | LinkageError failure) {
            warn("Cannot create death visual",failure);
        } finally { old.retire(null,Reason.HOST_DIED); }
    }
    void beforeTick() {
        retryShows();
        if(!tails.isEmpty()) for(var tail:List.copyOf(tails.values())) try {
            tail.tick();
        } catch(RuntimeException | LinkageError e) {
            warn("Cannot update death visual",e);
            tail.group.retire(null,Reason.FAILURE);
        }
        visit(false);
    }
    void afterFlush() { visit(true); }
    private void visit(boolean flushed) {
        if(live.isEmpty()) return;
        for(var entry:List.copyOf(live.values())) {
            if(live.get(entry.host)!=entry) continue;
            var group=entry.group;
            try {
                if(!entry.owner.isEnabled()) group.retire(null,Reason.OWNER_DISABLED);
                else if(!entry.host.isValid()) group.retire(null,Reason.HOST_REMOVED);
                else if(entry.host.isDead()) death(entry.host);
                else if(!group.isAlive()) group.retire(null,Reason.PART_LOST);
                else if(flushed) entry.flushed();
                else entry.update();
            } catch(RuntimeException | LinkageError failure) {
                warn("Cannot update binding "+entry.key(),failure);
                group.retire(null,Reason.FAILURE);
            }
        }
    }
    void forget(Player player) {
        if(!live.isEmpty()) for(var entry:List.copyOf(live.values())) {
            entry.drop(player);
        }
        if(!tails.isEmpty()) for(var tail:List.copyOf(tails.values())) tail.drop(player);
    }
    void disconnected(Player player) {
        forget(player);
        for(var entry:live.values()) {
            entry.excluded.remove(player);
            if(entry.policyDenied!=null) entry.policyDenied.remove(player);
        }
    }
    void retireAll() {
        for(var entry:List.copyOf(live.values())) entry.group.retire(null,Reason.SHUTDOWN);
        for(var tail:List.copyOf(tails.values())) tail.group.retire(null,Reason.SHUTDOWN);
        retryShows();
    }
    void shutdown() {
        closed=true;
        retireAll();
        if(!retry.isEmpty()) plugin.getLogger().warning("Failed to restore visibility for "+retry.size()+" hosts at shutdown");
        retry.clear();
        packs.revoke=null;
    }
    private void warn(String message,Throwable error) { plugin.getLogger().warning(message+": "+error); }

    private static Set<Player> connections() { return Collections.newSetFromMap(new IdentityHashMap<>()); }
    private void release(LivingEntity host,Player viewer) {
        try {
            if(viewer.isOnline() && host.isValid()) viewer.showEntity(plugin,host);
        } catch(RuntimeException | LinkageError failure) {
            if(retry.computeIfAbsent(host,key->connections()).add(viewer))
                warn("Cannot restore host visibility, will retry",failure);
        }
    }
    private void retryShows() {
        if(retry.isEmpty()) return;
        for(var host:List.copyOf(retry.keySet())) {
            var players=retry.get(host);
            for(var viewer:List.copyOf(players)) try {
                if(viewer.isOnline() && host.isValid()) viewer.showEntity(plugin,host);
                players.remove(viewer);
            } catch(RuntimeException | LinkageError failure) {
                if(closed) warn("Unable to release host visibility during shutdown",failure);
            }
            if(players.isEmpty()) retry.remove(host);
        }
    }

    private final class Binding implements ModelBinding {
        final Plugin owner;
        final LivingEntity host;
        final UUID id;
        final BindingOptions options;
        final Supplier<ModelCoreServiceImpl.Snapshot> catalog;
        final Location scratch;
        final Location viewerPosition=new Location(null,0,0,0);
        final Location origin=new Location(null,0,0,0);
        final Set<Player> views=connections(),held=connections(),excluded=connections();
        // Keep only denials observed by the normal audience pass. Diagnosis never calls plugin policies.
        final Set<Player> policyDenied;
        HostMotion motion;
        NativeDisplays.Group group;
        BindingDeclaration saved;
        String model;
        double radiusSquared;
        boolean installing,policyError;
        int saveTicks;
        Binding(Plugin owner,LivingEntity host,BindingOptions options,Supplier<ModelCoreServiceImpl.Snapshot> catalog,
                BindingDeclaration saved) {
            this.owner=owner;
            this.host=host;
            this.id=host.getUniqueId();
            this.options=options;
            policyDenied=options.policy()==null?null:connections();
            this.catalog=catalog;
            this.saved=saved;
            scratch=host.getLocation();
        }
        public String key() { return options.key(); }
        public boolean active() {
            ExternalDisplays.requireMain();
            return live.get(host)==this && owner.isEnabled() && group.isAlive() && host.isValid() && !host.isDead();
        }
        public NativeDisplay display() {
            if(!active()) throw new IllegalStateException("Binding retired");
            return group;
        }
        public void pause() {
            display();
            if(group.runtime==null) group.pause(); else group.runtime.pause();
        }
        public void resume() {
            display();
            if(group.runtime==null) group.resume(); else group.runtime.resume();
        }
        public void replace(String model) {
            display();
            if(installing) throw new IllegalStateException("Binding replacement in progress");
            requireOwner(owner);
            install(model,Map.of());
        }
        public void close() {
            ExternalDisplays.requireMain();
            if(live.get(host)!=this) return;
            try {
                if(saved!=null && host.isValid()) BindingDeclaration.write(host,saved,null);
            } finally {
                saved=null;
                group.retire(null,Reason.REMOVED);
            }
        }

        private void install(String requested,Map<String,Double> variables) {
            installing=true;
            NativeDisplays.Group staged=null;
            try {
                var snapshot=catalog.get();
                int index=snapshot.nativeIndex(requested);
                if(index<0) throw new IllegalArgumentException("Unknown Native model "+requested);
                var target=snapshot.build().catalog().get(index);
                var rig=snapshot.build().rigs().get(target.id());
                if(rig==null) throw new IllegalArgumentException("Binding requires a Native motion rig");
                for(var entry:variables.entrySet()) {
                    var variable=rig.runtimeAnimation()==null?null:rig.runtimeAnimation().variables().get(entry.getKey());
                    if(variable==null || !variable.persistent())
                        throw new IllegalArgumentException("Unexpected persistent variable "+entry.getKey());
                    variable.check(entry.getValue());
                }
                var capture=new HostMotion();
                var feet=host.getLocation(scratch);
                var input=rig.runtimeAnimation()==null?AnimationHost.DEFAULT:capture.read(host,feet);
                var at=EntityBinding.position(feet,options.attachment());
                if(!PacketDisplays.loaded(at)) throw new IllegalArgumentException("Binding requires a loaded chunk");
                staged=displays.placeManaged(owner.getName(),owner,at,target,rig,DisplayAnimation.standard(0),options.scale());
                check(owner,host);
                if(claims.get(id)!=this || host.getWorld()!=at.getWorld() || catalog.get()!=snapshot || !staged.isAlive())
                    throw new IllegalStateException("Binding invalidated during placement");
                if(staged.runtime!=null) {
                    staged.host(input);
                    if(!variables.isEmpty()) staged.runtime.variables(variables);
                }
                var next=staged;
                if(options.persistent()) next.managedSaving=()->{ if(group==next) save(); };
                next.managedRetired=reason->retired(next,reason);
                next.managedVisibility=this::visibility;
                next.observeAudience=this::observeAudience;
                var old=group;
                double radius=displays.info(rig).distance();
                if(options.persistent()) persist(next,target.id());
                model=target.id();
                radiusSquared=radius*radius;
                motion=capture;
                group=next;
                staged=null;
                live.put(host,this);
                if(old!=null) {
                    releaseViews();
                    old.retire(null,Reason.REMOVED);
                }
            } finally {
                installing=false;
                if(staged!=null) staged.retire(null,Reason.FAILURE);
            }
        }
        private void persist(NativeDisplays.Group current,String model) {
            Map<String,Double> variables=current.runtime==null?Map.of():current.runtime.persistentVariables();
            if(current==group && saved!=null && saved.model().equals(model) && saved.variables().equals(variables)
                    && saved.requiresPolicy()==(options.policy()!=null)) return;
            var value=new BindingDeclaration(id,owner.getName(),model,options,options.policy()!=null,variables);
            BindingDeclaration.write(host,saved,value);
            saved=value;
        }
        private void save() {
            if(saved==null || !host.isValid()) return;
            try { persist(group,model); }
            catch(RuntimeException | LinkageError error) { warn("Cannot save binding "+key(),error); }
        }
        private void retired(NativeDisplays.Group previous,Reason reason) {
            if(previous!=group || !live.remove(host,this)) return;
            claims.remove(id,this);
            try {
                if(reason==Reason.REMOVED || reason==Reason.HOST_DIED || reason==Reason.HOST_REMOVED) {
                    if(saved!=null && host.isValid()) BindingDeclaration.write(host,saved,null);
                }
            } finally {
                releaseViews();
                excluded.clear();
            }
        }
        private void update() {
            var previous=group;
            var feet=host.getLocation(origin);
            if(group.runtime!=null) group.host(motion.read(host,feet));
            scratch.setWorld(feet.getWorld());
            scratch.setX(feet.getX()); scratch.setY(feet.getY()); scratch.setZ(feet.getZ());
            scratch.setYaw(feet.getYaw()); scratch.setPitch(feet.getPitch());
            var at=EntityBinding.position(scratch,options.attachment());
            if(!PacketDisplays.loaded(at)) {
                group.retire(null,Reason.HOST_UNLOADED);
                return;
            }
            if(group.world!=at.getWorld()) {
                if(!options.migrate()) { group.retire(null,Reason.HOST_WORLD_CHANGED); return; }
                for(var viewer:List.copyOf(views)) drop(viewer);
                group.migrate(at);
            } else if(!group.at.equals(at) && !group.follow(at,options.attachment().interpolationTicks())) return;
            if(previous!=group || !active()) return;
            if(saved!=null && ++saveTicks>=20) { saveTicks=0; save(); }
            if(policyDenied!=null) policyDenied.clear();
            for(var viewer:List.copyOf(views)) if(!eligible(viewer)) drop(viewer);
            for(var viewer:host.getTrackedBy()) if(!views.contains(viewer) && eligible(viewer)) {
                if(previous!=group || live.get(host)!=this) return;
                views.add(viewer);
                try { group.route(viewer,true); }
                catch(RuntimeException | LinkageError failure) {
                    drop(viewer);
                    warn("Cannot show binding display",failure);
                }
            }
        }
        private boolean eligible(Player viewer) {
            if(excluded.contains(viewer) || host.isInvisible() || !host.isVisibleByDefault() ||
                    !packs.loaded(viewer,catalog.get().build().pack()) || viewer.getWorld()!=group.world ||
                    origin.getWorld()!=group.world) return false;
            var position=viewer.getLocation(viewerPosition);
            if(!inRange(viewer,position,origin,radiusSquared) || !inRange(viewer,position,group.at,radiusSquared))
                return false;
            if(!held.contains(viewer) && (!viewer.canSee(host) || !host.isTrackedBy(viewer))) return false;
            var pending=retry.get(host);
            if(pending!=null && pending.contains(viewer)) return false;
            if(options.policy()==null) return true;
            try {
                if(options.policy().eligible(viewer,host)) { policyDenied.remove(viewer); return true; }
                policyDenied.add(viewer);
                return false;
            } catch(RuntimeException | LinkageError failure) {
                policyDenied.add(viewer);
                if(!policyError) warn("Viewer policy rejected binding "+key(),failure);
                policyError=true;
                return false;
            }
        }
        private RuntimeDiagnosis.Audience observeAudience(Player viewer) {
            var tracking=RuntimeDiagnosis.Fact.UNKNOWN;
            boolean heldByUs=held.contains(viewer), visible=heldByUs || viewer.canSee(host);
            boolean inRange=false;
            if(origin.getWorld()==group.world && viewer.getWorld()==group.world) {
                var position=viewer.getLocation();
                inRange=inRange(viewer,position,origin,radiusSquared) && inRange(viewer,position,group.at,radiusSquared);
                if(!inRange) tracking=RuntimeDiagnosis.Fact.NO;
                else if(heldByUs || host.isTrackedBy(viewer)) tracking=RuntimeDiagnosis.Fact.YES;
                else if(visible) tracking=RuntimeDiagnosis.Fact.NO;
            }
            var permitted=RuntimeDiagnosis.Fact.UNKNOWN;
            if(excluded.contains(viewer) || host.isInvisible() || !host.isVisibleByDefault() ||
                    policyDenied!=null && policyDenied.contains(viewer) || inRange && !visible)
                permitted=RuntimeDiagnosis.Fact.NO;
            else if(views.contains(viewer) || policyDenied==null && visible)
                permitted=RuntimeDiagnosis.Fact.YES;
            return new RuntimeDiagnosis.Audience(tracking,permitted);
        }
        private void flushed() {
            if(options.mode()!=BindingOptions.Mode.REPLACE) return;
            var expected=group;
            for(var viewer:List.copyOf(views)) {
                if(!eligible(viewer)) { drop(viewer); continue; }
                if(group!=expected || live.get(host)!=this || !views.contains(viewer)) return;
                if(!group.delivered(viewer)) {
                    if(held.remove(viewer)) release(host,viewer);
                } else if(held.add(viewer)) {
                    try { viewer.hideEntity(plugin,host); }
                    catch(RuntimeException | LinkageError failure) {
                        drop(viewer);
                        warn("Cannot hide binding host",failure);
                    }
                }
            }
        }
        private void visibility(Player viewer,boolean show) {
            if(show) excluded.remove(viewer);
            else { excluded.add(viewer); drop(viewer); }
        }
        private void drop(Player viewer) {
            if(!views.remove(viewer)) return;
            try { if(group.isAlive()) group.route(viewer,false); }
            catch(RuntimeException | LinkageError error) {
                warn("Cannot revoke binding display",error);
                group.retire(null,Reason.FAILURE);
            } finally { if(held.remove(viewer)) release(host,viewer); }
        }
        private void releaseViews() {
            views.clear();
            for(var player:List.copyOf(held)) if(held.remove(player)) release(host,player);
        }

        private void deathVisual() {
            var old=group;
            var at=EntityBinding.position(host.getLocation(),options.attachment());
            if(at.getWorld()!=old.world || !PacketDisplays.loaded(at)) return;
            var viewers=connections();
            for(var player:List.copyOf(views)) if(eligible(player) && old.delivered(player)) viewers.add(player);
            if(viewers.isEmpty()) return;
            var input=motion.last();
            var visual=displays.placeManaged(owner.getName(),owner,at,old.model,old.rig,DisplayAnimation.standard(0),old.scale);
            try {
                if(live.get(host)!=this || group!=old || !old.isAlive()) throw new IllegalStateException("Host retired during handoff");
                var tail=new Tail(visual,viewers,options.deathTicks(),radiusSquared,catalog.get().build().pack());
                tails.put(visual,tail);
                visual.observeAudience=tail::observeAudience;
                visual.managedRetired=reason->tails.remove(visual);
                if(old.customParent()) visual.transform(old.offset,old.parent,old.scale,0);
                var pose=old.boneOverrides();
                if(!pose.isEmpty()) visual.setBoneOverrides(pose);
                visual.host(new AnimationHost(0,0,0,input.maxHealth(),input.onGround(),false,false,false,false,
                    input.headYaw(),input.headPitch(),true));
                visual.runtime.variables(old.runtime.persistentVariables());
                visual.runtime.trigger("death");
                for(var viewer:viewers) visual.route(viewer,true);
            } catch(RuntimeException | Error error) {
                visual.retire(null,Reason.FAILURE);
                throw error;
            }
        }
    }
    private static boolean inRange(Player viewer,Location position,Location at,double limit) {
        long key=((at.getBlockX()>>4)&0xffffffffL) | ((long)(at.getBlockZ()>>4)<<32);
        return viewer.isChunkSent(key) && position.distanceSquared(at)<=limit;
    }
    /** An isolated post-death visual has no reference to its old host, listeners or policy. */
    private final class Tail {
        final NativeDisplays.Group group;
        final Set<Player> viewers;
        final double radius;
        final PackPublisher.Published pack;
        int remaining;
        Tail(NativeDisplays.Group group,Set<Player> viewers,int ticks,double radius,PackPublisher.Published pack) {
            this.group=group;
            this.viewers=viewers;
            this.remaining=ticks;
            this.radius=radius;
            this.pack=pack;
        }
        RuntimeDiagnosis.Audience observeAudience(Player viewer) {
            var tracking=RuntimeDiagnosis.Fact.of(viewer.getWorld()==group.world &&
                inRange(viewer,viewer.getLocation(),group.at,radius));
            return new RuntimeDiagnosis.Audience(tracking,RuntimeDiagnosis.Fact.of(viewers.contains(viewer)));
        }
        void drop(Player player) {
            if(viewers.remove(player) && group.isAlive()) group.route(player,false);
        }
        void tick() {
            if(remaining--<=0 || !group.isAlive() || !PacketDisplays.loaded(group.at)) {
                group.retire(null,Reason.REMOVED);
                return;
            }
            for(var player:List.copyOf(viewers))
                if(!packs.loaded(player,pack) || player.getWorld()!=group.world || !inRange(player,player.getLocation(),group.at,radius))
                    drop(player);
            if(viewers.isEmpty()) group.retire(null,Reason.REMOVED);
        }
    }
}

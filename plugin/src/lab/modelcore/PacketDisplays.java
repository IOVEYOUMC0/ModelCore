package lab.modelcore;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.IntFunction;
import lab.modelcore.api.NativeDisplay.Reason;
import lab.modelcore.api.ViewerBudget;
import lab.modelcore.render.packet.DeliveryPolicy;
import lab.modelcore.ViewerPlan.Tier;
import lab.modelcore.DisplayPackets.State;
import lab.modelcore.NativeDisplays.Band;
import static lab.modelcore.DisplayPackets.*;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;

/** One interest calculation per occupied chunk, shared movement deltas and per-connection poses.
 * A display transaction serializes changes. The network may retain published packets. */
final class PacketDisplays {
    /** Per-connection item substitutions, evaluated against the tick-local position snapshot. */
    record ItemSelection(int level, ItemStack[] items) {
        ItemSelection {
            if (level < 0 || items == null) throw new IllegalArgumentException("Invalid item selection");
            items = items.clone();
            for (var item : items) if (item == null) throw new IllegalArgumentException("Null item selection");
        }
    }
    @FunctionalInterface
    interface ItemSelector {
        ItemSelection select(Player viewer, double distance, int previousLevel);
    }
    private final Plugin plugin;
    private final PackPublisher packs;
    private final DisplayPackets wire;
    private final Set<Group> groups=new LinkedHashSet<>();
    private final List<Group> frame=new ArrayList<>();
    // Coalesce adjacent groups with exactly the same audience. A bundle adds two
    // delimiter packets per connection. Never split a model's spawn or update.
    static final int BATCH_LIMIT=DeliveryPolicy.DEFAULT_BUNDLE;
    private final DeliveryPolicy policy;
    private RenderProfiles profiles=RenderProfiles.EMPTY;
    void validateProfiles(RenderProfiles next) {
        if(next.equals(profiles)) return;
        if(regions!=null && !groups.isEmpty())
            throw new IllegalArgumentException("Restart to update render-profiles on a regional server");
        for(var g:groups) if(!g.requested.isEmpty()) next.selected(g.profileModel,g.requested);
    }
    void profiles(RenderProfiles next) {
        if(next.equals(profiles)) return;
        validateProfiles(next);
        profiles=next;
        for(var g:groups) g.resolvePolicy();
    }
    RenderProfiles profiles() { return profiles; }
    // Parallel queues retain coalescing across adjacent models with mixed audiences.
    private final Batch normal=new Batch(), distant=new Batch(), held=new Batch(), alternate=new Batch();
    // Groups publish serially. Batch.append copies the packet references before
    // returning and only immutable bundles escape to the transport.
    private final ArrayList<Object> changes=new ArrayList<>(), spawns=new ArrayList<>();
    private long tick;
    private long groupSerial;
    private final Map<Player,ViewerPlan> budgets=new IdentityHashMap<>();
    void budget(Player player,ViewerBudget value) {
        if(regions!=null) throw new UnsupportedOperationException("Requires Paper packet displays");
        var old=budgets.remove(player);
        if(old!=null) old.release(player);
        if(value.mode()!=ViewerBudget.Mode.OFF) budgets.put(player,new ViewerPlan(value));
    }
    Optional<ViewerBudget.Report> budget(Player player) {
        return Optional.ofNullable(budgets.get(player)).map(ViewerPlan::report);
    }
    void clearBudgets() {
        for(var player:List.copyOf(budgets.keySet())) budget(player,ViewerBudget.OFF);
    }
    private Tier tier(Group g,Player viewer) {
        if(budgets.isEmpty()) return Tier.FULL;
        var plan=budgets.get(viewer);
        return plan==null?Tier.FULL:plan.tier(g);
    }
    private final Map<World,Map<Long,Audience>> chunks=new IdentityHashMap<>();
    private final Map<Player,Location> locations=new IdentityHashMap<>();
    private RegionAudience regions;
    // Storage limits, never visibility limits. Don't retain large arrays or
    // player references when a busy scene is gone.
    private static final int SHARE_AT=4, REUSE_CHUNKS=256, REUSE_PLAYERS=256;
    private final Audience[] reusable=new Audience[REUSE_CHUNKS];
    private int used;

    private Audience borrow() {
        if(used==reusable.length) return new Audience();
        if(reusable[used]==null) reusable[used]=new Audience();
        return reusable[used++];
    }
    private void release() {
        for(int i=0;i<used;i++) {
            var audience=reusable[i];
            int size=audience.members.size();
            if(size>REUSE_PLAYERS || audience.peak>Math.max(32,4*size)) {
                reusable[i]=null;
                continue;
            }
            audience.peak=Math.max(size,audience.peak);
            audience.members.clear();
            audience.verified=null;
            audience.count=0;
            audience.pointsReady=false;
        }
        used=0;
    }

    // Only the opaque membership label survives a frame. One unrestricted
    // group proves it by comparing its actual connections with this tick's
    // audience. A UUID match alone does not prove connection identity.
    private final class Audience {
        final Map<UUID,Player> members=new HashMap<>();
        Object verified;
        int count,peak;
        boolean pointsReady;
        double[] points=new double[0];

        // Retain per-group nearest distances and resample current positions
        // every tick. Only build a dense list if another group can use it.
        double nearest(Location at) {
            int limit=3*members.size();
            if(!pointsReady) {
                if(points.length<limit) points=new double[limit];
                int index=0;
                for(var viewer:members.values()) {
                    var loc=locations.get(viewer);
                    points[index++]=loc.getX();
                    points[index++]=loc.getY();
                    points[index++]=loc.getZ();
                }
                pointsReady=true;
            }
            double x=at.getX(),y=at.getY(),z=at.getZ(),min=Double.POSITIVE_INFINITY;
            for(int i=0;i<limit;i+=3) {
                double dx=points[i]-x,dy=points[i+1]-y,dz=points[i+2]-z;
                min=Math.min(min,dx*dx+dy*dy+dz*dz);
            }
            return Math.sqrt(min);
        }
    }

    PacketDisplays(Plugin plugin,PackPublisher packs,DisplayPackets wire) {
        this(plugin,packs,wire,RuntimeThreads.REGIONS);
    }
    PacketDisplays(Plugin plugin,PackPublisher packs,DisplayPackets wire,boolean regional) {
        this.plugin=plugin;
        this.packs=packs;
        this.policy=packs.policy;
        this.wire=wire;
        regions=regional ? new RegionAudience(new RegionalViewers(plugin,packs,wire),true) : null;
    }
    void shareViewers(PacketDisplays root) {
        if(!groups.isEmpty() || root.regions==null) throw new IllegalStateException("Expected an empty regional producer");
        if(regions!=null) regions.close();
        profiles=root.profiles;
        regions=new RegionAudience(root.regions.hub,false);
    }
    void regional() {
        if(regions==null) regions=new RegionAudience(new RegionalViewers(plugin,packs,wire),true);
    }
    private UUID connectionId(Player player) {
        return regions==null?player.getUniqueId():regions.ids.get(player);
    }

    Group create(Location location,BiConsumer<Group,Reason> lost,Runnable wake) {
        location.checkFinite();
        if(!loaded(location)) throw new IllegalArgumentException("Packet display needs a loaded chunk");
        return new Group(location.clone(),lost,wake);
    }
    static boolean loaded(Location location) {
        RuntimeThreads.requireLocation(location);
        return location.getWorld().isChunkLoaded(location.getBlockX()>>4,location.getBlockZ()>>4);
    }
    static long chunk(Location at) {
        return ((at.getBlockX()>>4)&0xffffffffL) | ((long)(at.getBlockZ()>>4)<<32);
    }
    private Audience audience(Location at) {
        World world=at.getWorld();
        int x=at.getBlockX()>>4,z=at.getBlockZ()>>4;
        long key=(x&0xffffffffL) | ((long)z<<32);
        var byChunk=chunks.computeIfAbsent(world,w->new HashMap<>());
        var result=byChunk.get(key);
        if(result!=null) return result;
        if(regions!=null) return byChunk.computeIfAbsent(key,ignored->borrow());
        if(!world.isChunkLoaded(x,z)) return null;
        result=borrow();
        for(Player viewer:world.getPlayersSeeingChunk(x,z)) {
            if(!viewer.isOnline() || viewer.getWorld()!=world || !viewer.isChunkSent(key) || !packs.ready(viewer)) continue;
            locations.computeIfAbsent(viewer,p->p.getLocation());
            result.members.put(viewer.getUniqueId(),viewer);
        }
        byChunk.put(key,result);
        return result;
    }
    void begin() {
        tick++;
        if(regions!=null) regions.begin();
        else retryRemovals(false);
        if(groups.isEmpty() && budgets.isEmpty()) return;
        for(var group:groups) frame.add(group);
        for(var group:frame) if(!group.closed) try {
            var watching=audience(group.at);
            if(watching==null) group.retire(Reason.PART_LOST);
            else {
                group.previousDistance=group.nearest;
                group.observe(watching);
                if(budgets.isEmpty()) group.wakeIfNeeded();
            }
        } catch(RuntimeException | LinkageError e) { group.fail(e); }
        if(!budgets.isEmpty()) {
            budgets.forEach((viewer,plan)->plan.plan(viewer,locations.get(viewer),frame,tick));
            for(var group:frame) if(!group.closed) try { group.wakeIfNeeded(); }
            catch(RuntimeException | LinkageError e) { group.fail(e); }
        }
    }
    void flush() {
        try {
            for(var group:frame) if(!group.closed) try {
                group.flush();
                if(packs.costs.active()) packs.costs.sample(group.cost,group.tracked.size(),group.parts.size());
            }
            catch(RuntimeException | LinkageError e) { group.fail(e); }
            normal.dispatch();
            alternate.dispatch();
            distant.dispatch();
            held.dispatch();
        } finally {
            normal.clear();
            alternate.clear();
            distant.clear();
            held.clear();
            frame.clear();
            chunks.clear();
            locations.clear();
            release();
            wire.endFrame();
        }
    }
    private final class Batch {
        final ArrayList<Object> pending=new ArrayList<>();
        final List<Player> recipients=new ArrayList<>();
        final List<Group> owners=new ArrayList<>();
        IdentityHashMap<Player,Boolean> unordered;
        int[] ends=new int[16];
        void append(Group group,Collection<Player> viewers,List<Object> messages) {
            // Two disjoint sets are common for paired views (A sees the base,
            // B a replacement) and near/far deltas with different baselines.
            // Never delay a packet past another one for the same connection.
            if(this==normal && regions==null && !pending.isEmpty() && !sameConnections(viewers)) {
                if(viewers.size()<=REUSE_PLAYERS && disjoint(viewers)) {
                    alternate.append(group,viewers,messages);
                    return;
                }
                alternate.dispatch();
            }
            if(!pending.isEmpty() && (regions!=null || pending.size()+messages.size()>policy.bundleSize() || !sameConnections(viewers)))
                dispatch();
            if(group.closed) return;
            if(pending.isEmpty()) recipients.addAll(viewers);
            if(packs.costs.active()) packs.costs.submit(group.cost,viewers.size(),messages.size(),messages==spawns);
            if(!budgets.isEmpty()) for(var viewer:viewers) {
                var plan=budgets.get(viewer);
                if(plan!=null) plan.sent(messages.size(),(messages==spawns?64L:32L)*messages.size());
            }
            // ArrayList.addAll(Collection) materializes an intermediate array
            // for each logical model. Keep the only copy in the reusable batch.
            pending.ensureCapacity(pending.size()+messages.size());
            for(int i=0;i<messages.size();i++) pending.add(messages.get(i));
            if(owners.size()==ends.length) ends=Arrays.copyOf(ends,ends.length*2);
            ends[owners.size()]=pending.size();
            owners.add(group);
        }
        private boolean disjoint(Collection<Player> viewers) {
            for(var player:viewers) if(containsConnection(player)) return false;
            return true;
        }
        boolean sameConnections(Collection<Player> viewers) {
            if(viewers.size()!=recipients.size()) return false;
            int i=0;
            // Each lane has one entry per connection, but chunk trackers can iterate
            // the same players in different orders. Never compare by UUID or equals.
            for(var player:viewers) if(player!=recipients.get(i++) && !containsConnection(player)) return false;
            return true;
        }
        boolean containsConnection(Player player) {
            if(recipients.size()<=8) {
                for(int i=0;i<recipients.size();i++) if(player==recipients.get(i)) return true;
                return false;
            }
            if(unordered==null) unordered=new IdentityHashMap<>();
            if(unordered.isEmpty()) for(var recipient:recipients) unordered.put(recipient,Boolean.TRUE);
            return unordered.containsKey(player);
        }
        void clear() {
            if(unordered!=null && !unordered.isEmpty()) {
                if(unordered.size()>REUSE_PLAYERS) unordered=null;
                else unordered.clear();
            }
            pending.clear();
            recipients.clear();
            owners.clear();
        }
        void dispatch() {
            if(pending.isEmpty()) return;
            try {
                // Encoding another lane may have retired a model. Never send
                // stale deltas or spawns after its destroy packet.
                for(int i=owners.size()-1;i>=0;i--) if(owners.get(i).closed) {
                    pending.subList(i==0?0:ends[i-1],ends[i]).clear();
                    owners.remove(i);
                }
                if(pending.isEmpty()) return;
                Object packet=pending.size()==1 ? pending.getFirst() : wire.bundle(pending);
                if(regions!=null) {
                    regions.submit(recipients,owners,packet);
                    return;
                }
                for(var viewer:recipients) {
                    try { wire.send(viewer,packet); }
                    catch(RuntimeException | LinkageError error) {
                        // Other connections retain their own valid baselines.
                        plugin.getLogger().warning("Packet display send failed for "+viewer.getUniqueId()+": "+error);
                        for(var owner:owners) owner.drop(viewer,true);
                    }
                }
            } catch(RuntimeException | LinkageError error) {
                for(var owner:owners) owner.fail(error);
            } finally { clear(); }
        }
    }

    // Only failed synchronous writes reach this queue. Keep the immutable remove
    // packet, never the retired group, item stacks, or animation. Retry even if no
    // models remain. A new connection or world has no old client entities.
    private static final int MAX_PENDING_IDS=4096, MAX_RETRIES_PER_TICK=32;
    private final Map<Player,RemovalQueue> removals=new IdentityHashMap<>();
    private static final class RemovalQueue {
        final World world;
        final Map<Object,Integer> packets=new IdentityHashMap<>();
        int ids,backoff=1;
        long due,nextWarning;
        boolean overflow;
        RemovalQueue(World world,long tick) { this.world=world; due=tick+1; }
    }
    private void remove(Player viewer,Object packet,int ids) {
        if(regions!=null) {
            regions.destroy(viewer,packet,ids);
            return;
        }
        if(!viewer.isOnline()) return;
        try { wire.send(viewer,packet); }
        catch(RuntimeException | LinkageError error) {
            var queue=removals.get(viewer);
            if(queue==null || queue.world!=viewer.getWorld()) {
                queue=new RemovalQueue(viewer.getWorld(),tick);
                removals.put(viewer,queue);
            }
            if(queue.packets.containsKey(packet)) return;
            if(queue.ids+ids>MAX_PENDING_IDS) {
                if(!queue.overflow) plugin.getLogger().severe("Packet display cleanup queue exhausted for "+
                    viewer.getUniqueId()+". Some displays may remain until the next client world reset.");
                queue.overflow=true;
                return;
            }
            queue.packets.put(packet,ids);
            queue.ids+=ids;
            if(tick>=queue.nextWarning) {
                queue.nextWarning=tick+200;
                plugin.getLogger().warning("Retrying display cleanup for "+viewer.getUniqueId()+": "+error);
            }
        }
    }
    private void retryRemovals(boolean shutdown) {
        if(removals.isEmpty()) return;
        for(var it=removals.entrySet().iterator();it.hasNext();) {
            var entry=it.next();
            var viewer=entry.getKey();
            var queue=entry.getValue();
            if(!viewer.isOnline() || viewer.getWorld()!=queue.world) { it.remove(); continue; }
            if(!shutdown && queue.due>tick) continue;
            int remaining=shutdown ? Integer.MAX_VALUE : MAX_RETRIES_PER_TICK;
            for(var items=queue.packets.entrySet().iterator();items.hasNext() && remaining-- > 0;) {
                var item=items.next();
                try { wire.send(viewer,item.getKey()); }
                catch(RuntimeException | LinkageError error) {
                    queue.backoff=Math.min(40,2*queue.backoff);
                    queue.due=tick+queue.backoff;
                    if(shutdown || tick>=queue.nextWarning) {
                        queue.nextWarning=tick+200;
                        plugin.getLogger().warning("Display cleanup pending for "+viewer.getUniqueId()+
                            " ("+queue.ids+" IDs): "+error);
                    }
                    break;
                }
                queue.ids-=item.getValue();
                items.remove();
                queue.backoff=1;
            }
            if(queue.packets.isEmpty() || shutdown) it.remove();
        }
    }
    void forget(Player viewer,boolean destroy) {
        if(regions!=null) regions.invalidate(viewer);
        if(!destroy) removals.remove(viewer);
        for(var group:groups) {
            if(!destroy && group.permitted!=null && group.permitted.get(viewer.getUniqueId())==viewer)
                group.permitted.remove(viewer.getUniqueId());
            group.drop(viewer,destroy);
        }
    }
    void joined(Player player) {
        if(regions!=null) regions.join(player);
    }
    void quit(Player player) {
        budgets.remove(player);
        forget(player,false);
        if(regions!=null) regions.quit(player);
    }
    void unload(World world,int x,int z) {
        // A host may already be in another region while its previous chunk unloads.
        // Its entity task validates the sampled destination or retires the binding.
        for(var group:List.copyOf(groups)) if(!group.following && group.at.getWorld()==world &&
            group.at.getBlockX()>>4==x && group.at.getBlockZ()>>4==z) group.retire(Reason.PART_LOST);
    }
    void unload(World world) {
        for(var group:List.copyOf(groups)) if(group.at.getWorld()==world) group.retire(Reason.PART_LOST);
    }
    boolean craftEngineActive() { return wire instanceof CraftEnginePackets ce && ce.active(); }
    void craftEngine(boolean enable) {
        if(!(wire instanceof CraftEnginePackets ce)) return;
        if(!enable) ce.paperOnly();
        else if(!ce.active()) try { ce.enable(); }
        catch(ReflectiveOperationException | LinkageError | RuntimeException ex) {
            plugin.getLogger().warning("CraftEngine delivery unavailable, keeping Paper packets: "+ex);
        }
    }
    void craftEngineDisabled() {
        if(wire instanceof CraftEnginePackets ce) ce.disable();
    }
    void close() {
        budgets.clear();
        for(var group:List.copyOf(groups)) group.retire(Reason.SHUTDOWN);
        if(regions!=null) regions.close();
        else retryRemovals(true);
        if(wire instanceof CraftEnginePackets ce)
            plugin.getLogger().info("ModelCore packet submissions: CraftEngine="+ce.submittedPackets()+", Paper fallback="+ce.fallbackPackets()+", Paper selected="+ce.directPackets());
    }
    int size() { return groups.size(); }

    // These maps belong exclusively to this display's owner. The shared hub only
    // publishes numeric snapshots and consumes already encoded immutable packets.
    private final class RegionAudience {
        final RegionalViewers hub;
        final RegionalViewers.Interest interest;
        final boolean primary;
        final Map<Player,UUID> ids=new IdentityHashMap<>();
        final Map<Player,RegionalViewers.Connection> connections=new IdentityHashMap<>();
        final Map<Player,RegionalViewers.Snapshot> snapshots=new IdentityHashMap<>();
        final Map<Player,IdentityHashMap<Object,RegionalViewers.Stream>> streams=new IdentityHashMap<>();
        RegionAudience(RegionalViewers hub,boolean primary) {
            this.hub=hub;
            this.primary=primary;
            interest=hub.register();
        }
        void join(Player player) { hub.joined(player); }
        void quit(Player player) { hub.quit(player); }
        void close() {
            hub.release(interest);
            if(primary) hub.close();
        }
        void invalidate(Player player) { hub.invalidate(player); }
        boolean active(Player viewer,Object destroy) {
            var channels=streams.get(viewer);
            var stream=channels==null?null:channels.get(destroy);
            return stream==null || stream.active();
        }
        void destroy(Player player,Object packet,int ignored) {
            var channels=streams.get(player);
            if(channels==null) return;
            var stream=channels.get(packet);
            if(stream!=null) stream.cancel=true;
        }
        void submit(List<Player> viewers,List<Group> owners,Object packet) {
            var g=owners.getFirst();
            var key=new RegionalViewers.Chunk(g.at.getWorld(),chunk(g.at));
            for(var viewer:viewers) {
                var c=connections.get(viewer);
                var view=snapshots.get(viewer);
                if(c==null || view==null || c.retired) { g.drop(viewer,false); continue; }
                var channels=streams.computeIfAbsent(viewer,ignored->new IdentityHashMap<>());
                var stream=channels.get(g.destroy);
                if(stream==null) {
                    stream=c.open(interest,g.destroy,view,g.parts.size());
                    if(stream==null) { g.drop(viewer,false); continue; }
                    channels.put(g.destroy,stream);
                }
                if(!stream.offer(key,packet)) hub.resets.increment();
            }
        }
        void begin() {
            if(primary) hub.reap();
            var occupied=new HashSet<RegionalViewers.Chunk>();
            for(var group:groups) occupied.add(new RegionalViewers.Chunk(group.at.getWorld(),chunk(group.at)));
            hub.publish(interest,occupied);
            for(var iterator=streams.entrySet().iterator();iterator.hasNext();) {
                var entry=iterator.next();
                var player=entry.getKey();
                var c=connections.get(player);
                for(var channel:entry.getValue().values())
                    if(c==null || c.retired || c.epoch.get()!=channel.epoch) channel.cancel=true;
                if(entry.getValue().values().stream().anyMatch(stream->!stream.active()))
                    for(var group:groups) group.drop(player,true);
                entry.getValue().values().removeIf(stream->stream.done || c==null || c.retired);
                if(entry.getValue().isEmpty()) iterator.remove();
            }
            // A failed destroy can outlive chunk membership. Retain its connection
            // until the viewer acknowledges cleanup or the connection is retired.
            ids.keySet().removeIf(player->!streams.containsKey(player));
            connections.keySet().removeIf(player->!streams.containsKey(player));
            snapshots.clear();
            if(occupied.isEmpty()) return;
            for(var key:occupied) for(var c:hub.online(key)) {
                var viewer=c.player;
                var view=c.sample;
                if(c.retired || view==null || view.epoch()!=c.epoch.get() || !view.sent().contains(key)) continue;
                var channels=streams.get(viewer);
                if(channels!=null && channels.values().stream().anyMatch(stream->!stream.active())) continue;
                ids.put(viewer,c.id);
                connections.put(viewer,c);
                snapshots.put(viewer,view);
                locations.computeIfAbsent(viewer,k->new Location(view.world(),view.x(),view.y(),view.z()));
                chunks.computeIfAbsent(view.world(),ignored->new HashMap<>())
                    .computeIfAbsent(key.key(),ignored->borrow()).members.put(c.id,viewer);
            }
        }
    }

    void revokeProducer() {
        if(regions!=null) regions.hub.release(regions.interest);
    }
    void signalRetired() {
        if(regions!=null) regions.interest.closed=true;
    }
    RegionalViewers.Stats regionalStats() { return regions.hub.stats(); }
    void reapConnections() {
        if(regions!=null) regions.hub.reap();
    }

    static long coordinate(double x) { return Math.round(x*4096.0); }
    static byte angle(float angle) { return (byte)Math.floor(angle*256f/360f); }
    static boolean fits(long n) { return n>=Short.MIN_VALUE && n<=Short.MAX_VALUE; }

    private static final int POSE=TRANSFORM|DURATION|START;
    private static int poseDelta(State old,State value) {
        if(old==value) return 0;
        var a=old.transform();
        var b=value.transform();
        int mask=0;
        if(a!=b) {
            if(!a.getTranslation().equals(b.getTranslation())) mask|=TRANSLATION;
            if(!a.getLeftRotation().equals(b.getLeftRotation())) mask|=LEFT;
            if(!a.getScale().equals(b.getScale())) mask|=SCALE;
            if(!a.getRightRotation().equals(b.getRightRotation())) mask|=RIGHT;
        }
        if(mask!=0 && value.duration()>0) mask|=START;
        if(old.duration()!=value.duration()) mask|=DURATION;
        return mask;
    }
    private static State pose(State fields,Transformation transform,int duration) {
        return new State(fields.item(),transform,duration,fields.teleport(),fields.range(),
            fields.width(),fields.height(),fields.brightness());
    }
    private static State withItem(State fields,ItemStack item) {
        if(item==fields.item()) return fields;
        return new State(item,fields.transform(),fields.duration(),fields.teleport(),fields.range(),
            fields.width(),fields.height(),fields.brightness());
    }
    // A connection retains a reference to its last immutable pose, never a copy
    // per bone per viewer. Identical updates share encoding and wire packets.
    private static final class Stream {
        State[] sent;
        Band band;
        long due;
        boolean behind;
        ItemSelection selection;
        long switches;
    }
    private static final class Recipients {
        final List<Player> players=new ArrayList<>();
        State[] from,to;
        ItemSelection before,after;
    }

    // The 26.3 ItemDisplay has zero height and zero vehicle attachment.
    // rideTick follows its root's interpolated position but does not update
    // the passenger's relative movement codec. Preserve the root's decoded
    // target so a later sync can't introduce a new angle or sub-grid drift.
    private static final class Mounted {
        final Object link;
        Location target;
        boolean rebase,turning;
        Mounted(Object link) { this.link=link; }
        void reset(Location at,boolean spawn) {
            target=at.clone();
            if(spawn) rotate(angle(at.getYaw()),angle(at.getPitch()));
            rebase=turning=false;
        }
        void rotate(byte yaw,byte pitch) {
            target.setYaw(yaw*360f/256f);
            target.setPitch(pitch*360f/256f);
        }
    }

    final class Group {
        private Group source=this;
        private String profileModel="",requested="";
        private DeliveryPolicy limits=policy;
        void model(String id) {
            profileModel=id;
            resolvePolicy();
        }
        void inherit(Group parent) {
            source=parent.source;
            membership=null;
        }
        private void resolvePolicy() {
            limits=profiles.resolve(policy,profileModel,requested);
            membership=null;
        }
        void profile(String name) {
            if(closed) throw new IllegalStateException("Display retired");
            profiles.selected(profileModel,Objects.requireNonNull(name,"Expected a profile or an empty string"));
            if(!name.equals(requested)) {
                requested=name;
                resolvePolicy();
            }
        }
        lab.modelcore.api.ModelDisplay.Delivery delivery() {
            return profiles.describe(source.limits,source.profileModel,source.requested);
        }
        SceneCosts.Key cost=SceneCosts.Key.UNKNOWN;
        final long serial=++groupSerial;
        final Location at;
        private final BiConsumer<Group,Reason> lost;
        private final Runnable wake;
        private final List<DisplayPart> parts=new ArrayList<>();
        private final Set<UUID> exceptions=new HashSet<>();
        private final Map<UUID,Player> tracked=new HashMap<>();
        private final List<Player> entering=new ArrayList<>();
        private boolean restricted;
        private Map<UUID,Player> permitted;
        private java.util.function.Predicate<Player> filter;
        private Motion motion;
        private Object membership;
        private Object destroy;
        private Mounted mounted;
        private ItemSelector itemSelector;
        private boolean resetSelection,itemsOnly;
        private long x,y,z;
        private byte yaw,pitch;
        private boolean moved;
        boolean closed,dirty,following;
        double nearest=Double.POSITIVE_INFINITY,previousDistance;
        boolean recheckDistance,resumePose;

        int partCount() { return parts.size(); }
        boolean entering(Player viewer) {
            for(int i=0;i<entering.size();i++) if(entering.get(i)==viewer) return true;
            return false;
        }
        void releaseBudget(Player viewer) {
            membership=null;
            if(!closed) resume(viewer);
        }
        void resume(Player viewer) {
            if(motion==null) return;
            var stream=motion.streams.get(viewer);
            if(stream==null) return;
            stream.due=0;
            stream.behind=true;
            motion.lagged=resumePose=true;
        }
        void wakeIfNeeded() {
            if(recheckDistance) {
                double min=Double.POSITIVE_INFINITY;
                for(var viewer:tracked.values()) min=Math.min(min,locations.get(viewer).distanceSquared(at));
                for(var viewer:entering) min=Math.min(min,locations.get(viewer).distanceSquared(at));
                nearest=Math.sqrt(min);
                recheckDistance=false;
            }
            boolean needed=resumePose && watching() || !entering.isEmpty() ||
                motion!=null && previousDistance>motion.limit && nearest<=motion.limit;
            resumePose=false;
            if(wake!=null && needed) wake.run();
        }

        private Group(Location at,BiConsumer<Group,Reason> lost,Runnable wake) {
            this.at=at;
            this.lost=lost;
            this.wake=wake;
        }
        DisplayPart add(ItemStack item,Transformation transform) {
            var part=new DisplayPart(this,wire.nextId(at.getWorld()),item,transform);
            parts.add(part);
            return part;
        }
        UUID firstId() { return parts.getFirst().getUniqueId(); }
        boolean watching() {
            if(!entering.isEmpty()) return true;
            if(regions==null) return !tracked.isEmpty();
            for(var viewer:tracked.values()) if(regions.active(viewer,destroy)) return true;
            return false;
        }
        /** Called after dispatch. Synchronous submission failures remove the connection first. */
        boolean delivered(Player viewer) {
            return regions==null && !closed && tracked.get(viewer.getUniqueId())==viewer;
        }
        boolean inRange(Player viewer) {
            var limit=source.limits;
            if(!limit.limited()) return true;
            var location=viewer.getLocation();
            return location.getWorld()==at.getWorld() &&
                limit.visible(at,location,location.distanceSquared(at),delivered(viewer));
        }
        void privateAudience() {
            if(destroy!=null) throw new IllegalStateException("Display is already tracked");
            restricted=true;
        }
        void privateConnections() {
            privateAudience();
            permitted=new HashMap<>();
        }
        // An internal predicate can further restrict an audience. With a private
        // allow-list every connection must also match the exact Player instance.
        void filter(java.util.function.Predicate<Player> filter) {
            this.filter=filter;
            recheck();
        }
        boolean permitted(Player viewer) {
            return permitted!=null?permitted.get(viewer.getUniqueId())==viewer:restricted==exceptions.contains(viewer.getUniqueId());
        }
        boolean restrictedAudience() { return restricted || filter!=null; }
        void recheck(Player viewer) {
            // Null denotes a structural change, for example a new parent or a hidden slot.
            if(viewer==null) { recheck(); return; }
            membership=null;
            if(!closed && excluded(connectionId(viewer),viewer)) drop(viewer,true);
        }
        void recheck() {
            membership=null;
            if(closed) return;
            for(var it=tracked.entrySet().iterator();it.hasNext();) {
                var entry=it.next();
                var viewer=entry.getValue();
                if(!excluded(entry.getKey(),viewer)) continue;
                it.remove();
                if(motion!=null) motion.streams.remove(viewer);
                removeFrom(viewer);
            }
            for(int i=entering.size()-1;i>=0;i--) {
                var viewer=entering.get(i);
                if(excluded(connectionId(viewer),viewer)) entering.remove(i);
            }
        }
        void motion(double limit,double margin) {
            if(destroy!=null) throw new IllegalStateException("Display is already tracked");
            itemsOnly=false;
            motion=new Motion(limit,margin);
        }
        void items(ItemSelector selector) {
            if(closed) throw new IllegalStateException("Display is closed");
            if(itemSelector==selector) return;
            if(motion==null) {
                // A single, static Native display can switch models after track().
                // Seed the last published baseline before the new stack is flushed.
                motion=new Motion(Double.POSITIVE_INFINITY,0);
                itemsOnly=true;
                if(!tracked.isEmpty()) {
                    motion.capture();
                    for(var viewer:tracked.values()) motion.spawn(viewer,null,Band.NEAR);
                }
            }
            itemSelector=selector;
            resetSelection=true;
            dirty=true;
        }
        // A forced debug level has no history in the distance hysteresis window.
        void resumeAutomaticLod() { resetSelection=true; }
        int lod(Player viewer) {
            if(tracked.get(connectionId(viewer))!=viewer) return -1;
            var stream=motion==null?null:motion.streams.get(viewer);
            return stream==null || stream.selection==null ? 0 : stream.selection.level();
        }
        long switches(Player viewer) {
            var stream=motion==null?null:motion.streams.get(viewer);
            return stream==null ? 0 : stream.switches;
        }
        void sample(int farTicks) { sample(farTicks,null); }
        void sample(int farTicks,IntFunction<Transformation> farTarget) {
            if(motion==null) return;
            motion.farTicks=farTicks;
            motion.farTarget=farTarget;
        }
        void syncPose() { if(motion!=null) motion.sync=true; }
        void track() {
            if(parts.isEmpty() || closed || destroy!=null) throw new IllegalStateException("Invalid display group");
            int[] ids=new int[parts.size()];
            for(int i=0;i<ids.length;i++) ids[i]=parts.get(i).wireId;
            destroy=wire.remove(ids);
            if(motion!=null && ids.length>1) {
                var link=wire.passengers(ids);
                if(link!=null) mounted=new Mounted(link);
            }
            groups.add(this);
        }
        boolean move(Location target) {
            target.checkFinite();
            if(!loaded(target)) return false;
            moveLoaded(target);
            return true;
        }
        void moveLoaded(Location target) {
            if(at.getWorld()!=target.getWorld()) {
                clearViewers();
                at.setWorld(target.getWorld());
            }
            at.setX(target.getX()); at.setY(target.getY()); at.setZ(target.getZ());
            at.setYaw(target.getYaw()); at.setPitch(target.getPitch());
            moved=true;
        }
        void visible(Player viewer,boolean show) {
            var id=viewer.getUniqueId();
            if(permitted!=null) {
                if(show) permitted.put(id,viewer);
                else if(permitted.get(id)==viewer) permitted.remove(id);
                membership=null;
            } else if(show==restricted ? exceptions.add(id) : exceptions.remove(id)) membership=null;
            if(!show) drop(viewer,true);
        }
        private boolean excluded(UUID id,Player viewer) {
            return (permitted!=null?permitted.get(id)!=viewer:restricted!=exceptions.contains(id)) ||
                filter!=null && !filter.test(viewer);
        }
        void drop(Player viewer,boolean destroy) {
            membership=null;
            // A reconnect may reuse the UUID, never the connection's baseline.
            var key=connectionId(viewer);
            if(tracked.get(key)==viewer) {
                tracked.remove(key);
                if(motion!=null) motion.streams.remove(viewer);
                if(destroy) removeFrom(viewer);
            }
            for(int i=entering.size()-1;i>=0;i--) if(entering.get(i)==viewer) entering.remove(i);
        }
        private void observe(Audience audience) {
            // Visibility depends on each origin when limits are enabled, even inside one chunk.
            var limit=source.limits;
            boolean shared=!limit.limited() && ++audience.count>=SHARE_AT;
            if(shared && membership!=null && membership==audience.verified) {
                nearest=audience.nearest(at);
                return;
            }
            var watching=audience.members;
            var previous=membership;
            membership=null;
            double min=Double.POSITIVE_INFINITY;
            for(var iterator=tracked.entrySet().iterator();iterator.hasNext();) {
                var pair=iterator.next();
                Player viewer=pair.getValue();
                if(watching.get(pair.getKey())!=viewer) {
                    previous=null;
                    iterator.remove();
                    if(motion!=null) motion.streams.remove(viewer);
                    removeFrom(viewer);
                }
            }
            for(var entry:watching.entrySet()) {
                var viewer=entry.getValue();
                boolean resident=tracked.get(entry.getKey())==viewer;
                var location=locations.get(viewer);
                double distance=location.distanceSquared(at);
                if(excluded(entry.getKey(),viewer) || limit.limited() && !limit.visible(at,location,distance,resident)) {
                    if(resident) {
                        previous=null;
                        drop(viewer,true);
                    }
                    continue;
                }
                if(!resident) {
                    // The replacement may be an entirely different packet group
                    // (e.g. parts -> a single frame display). Keep existing
                    // streams running, but never overlay a stale representation.
                    if(!removals.isEmpty() && removals.containsKey(viewer)) continue;
                    entering.add(viewer);
                }
                min=Math.min(min,distance);
            }
            nearest=Math.sqrt(min);
            // A failed spawn or client reset invokes drop() before the next
            // begin(), invalidating the provisional label for that group.
            if(shared && !restricted && filter==null && exceptions.isEmpty() && tracked.size()+entering.size()==watching.size()) {
                if(audience.verified==null)
                    audience.verified=previous!=null && entering.isEmpty()?previous:new Object();
                membership=audience.verified;
            }
        }
        private void flush() {
            try { publish(); }
            finally {
                changes.clear();
                spawns.clear();
                if(motion!=null) motion.clearFrame();
                resetSelection=false;
                if(itemsOnly && itemSelector==null) {
                    motion=null;
                    itemsOnly=false;
                }
            }
        }
        private void publish() {
            if(entering.isEmpty() && (tracked.isEmpty() || !moved && !dirty && itemSelector==null &&
                (motion==null || !motion.pending()))) return;
            // Between animation samples every connection receives identical
            // movement. A deferred pose, join or sync must still take the full path.
            boolean movingOnly=entering.isEmpty() && !dirty && itemSelector==null &&
                (motion==null || !motion.lagged && !motion.pending());
            boolean route=motion!=null && !movingOnly;
            if(route && motion.masks==null) motion.init();
            dirty=false;
            long nextX=coordinate(at.getX()),nextY=coordinate(at.getY()),nextZ=coordinate(at.getZ());
            long dx=nextX-x,dy=nextY-y,dz=nextZ-z;
            byte nextYaw=angle(at.getYaw()),nextPitch=angle(at.getPitch());
            boolean position=moved && (dx!=0 || dy!=0 || dz!=0);
            boolean rotation=moved && (nextYaw!=yaw || nextPitch!=pitch);
            boolean absolute=position && !(fits(dx) && fits(dy) && fits(dz));
            boolean spawn=!entering.isEmpty();
            boolean rootOnly=false;
            Location jump=at;
            if(mounted!=null) {
                if(tracked.isEmpty()) mounted.reset(at,true);
                else if(position || rotation) {
                    boolean turning=mounted.turning || rotation || absolute &&
                        (at.getYaw()!=mounted.target.getYaw() || at.getPitch()!=mounted.target.getPitch());
                    if(absolute) mounted.reset(at,false);
                    else {
                        // VecDeltaCodec keeps the exact base on unchanged axes.
                        if(dx!=0) mounted.target.setX(nextX/4096.0);
                        if(dy!=0) mounted.target.setY(nextY/4096.0);
                        if(dz!=0) mounted.target.setZ(nextZ/4096.0);
                        if(rotation) mounted.rotate(nextYaw,nextPitch);
                    }
                    int ticks=parts.getFirst().getTeleportDuration();
                    rootOnly=position && !absolute && !rotation && ticks>0 && !mounted.turning;
                    if(!rootOnly) {
                        // Snaps must reach every part before the next rideTick.
                        // Position and angles share one interpolation clock.
                        // During a multi-tick turn, a new position restarts both
                        // clocks, so stay in lockstep until a snap or one-tick move.
                        mounted.turning=ticks>1 && turning;
                        if(mounted.rebase) {
                            absolute=true;
                            jump=mounted.target;
                        }
                    }
                    mounted.rebase=rootOnly;
                }
            }
            int combined=0;
            for(int i=0;i<parts.size();i++) {
                if(rootOnly && movingOnly && i>0) break;
                var part=parts.get(i);
                int mask=movingOnly ? 0 : part.publish();
                if(route) {
                    motion.masks[i]=mask;
                    combined|=mask;
                }
                if(spawn && itemSelector==null) {
                    spawns.add(wire.spawn(part.wireId,part.getUniqueId(),at));
                    spawns.add(wire.metadata(part.wireId,part.snapshot(),DisplayPackets.INITIAL));
                }
                if(tracked.isEmpty() || (mask==0 && !position && !rotation)) continue;
                Object move=rootOnly && i>0 ? null : absolute ? wire.teleport(part.wireId,jump) :
                    position || rotation ? wire.relative(part.wireId,(short)dx,(short)dy,(short)dz,
                        nextYaw,nextPitch,position,rotation) : null;
                if(route) {
                    motion.moves[i]=move;
                    continue;
                }
                // Teleport interpolation duration must reach the client before its move.
                if(mask!=0) changes.add(wire.metadata(part.wireId,part.snapshot(),mask));
                if(move!=null) changes.add(move);
            }
            moved=false;
            x=nextX; y=nextY; z=nextZ; yaw=nextYaw; pitch=nextPitch;
            if(motion!=null) motion.publish(combined,movingOnly);
            if(!changes.isEmpty()) (motion==null ? normal : held).append(this,tracked.values(),changes);
            if(spawn) {
                if(itemSelector==null) {
                    if(mounted!=null) spawns.add(mounted.link);
                    // With no per-viewer item substitution the complete spawn
                    // can be shared by all recipients.
                    normal.append(this,entering,spawns);
                    if(closed) return;
                    for(var viewer:entering) {
                        tracked.put(connectionId(viewer),viewer);
                        if(motion!=null) motion.spawn(viewer,null,motion.band(viewer,null));
                    }
                } else {
                    // Select before sending any metadata. A cached selection is
                    // shared by every connection using these same item models.
                    var lanes=new IdentityHashMap<ItemSelection,List<Player>>();
                    for(var viewer:entering) {
                        var selected=motion.select(viewer,locations.get(viewer).distance(at),-1);
                        lanes.computeIfAbsent(selected,ignored->new ArrayList<>()).add(viewer);
                    }
                    for(var lane:lanes.entrySet()) {
                        var selected=lane.getKey();
                        spawns.clear();
                        for(int i=0;i<parts.size();i++) {
                            var part=parts.get(i);
                            spawns.add(wire.spawn(part.wireId,part.getUniqueId(),at));
                            spawns.add(wire.metadata(part.wireId,withItem(part.snapshot(),selected.items()[i]),INITIAL));
                        }
                        if(mounted!=null) spawns.add(mounted.link);
                        normal.append(this,lane.getValue(),spawns);
                        if(closed) return;
                        for(var viewer:lane.getValue()) {
                            tracked.put(connectionId(viewer),viewer);
                            motion.spawn(viewer,selected,motion.band(viewer,null));
                        }
                    }
                }
                entering.clear();
            }
        }
        /** Opt-in Native playback. Movement, item, lighting, culling and explicit
         * controls always reach every tracked connection, including sleepers. */
        private final class Motion {
            final double limit,margin;
            final Map<Player,Stream> streams=new IdentityHashMap<>();
            final List<Recipients> buckets=new ArrayList<>();
            final ArrayList<Object> messages=new ArrayList<>();
            int[] masks;
            Object[] moves;
            State[] current,far;
            int used,farTicks;
            IntFunction<Transformation> farTarget;
            boolean sync,lagged;

            Motion(double limit,double margin) { this.limit=limit; this.margin=margin; }
            void init() {
                masks=new int[parts.size()];
                moves=new Object[parts.size()];
            }
            boolean pending() { return sync || farTicks>0 || lagged && nearest<=limit+margin; }
            void clearFrame() {
                farTarget=null;
                far=null;
                farTicks=0;
                sync=false;
                if(used==0) return;
                Arrays.fill(moves,null);
                for(int i=0;i<used;i++) {
                    var bucket=buckets.get(i);
                    bucket.players.clear();
                    bucket.from=bucket.to=null;
                    bucket.before=bucket.after=null;
                }
                used=0;
                messages.clear();
            }
            Band band(Player viewer,Band previous) {
                return NativeDisplays.band(locations.get(viewer).distance(at),limit,margin,previous);
            }
            void capture() {
                current=new State[parts.size()];
                for(int i=0;i<current.length;i++) current[i]=parts.get(i).snapshot();
            }
            void spawn(Player viewer,ItemSelection selected,Band band) {
                var stream=new Stream();
                stream.band=band;
                stream.selection=selected;
                stream.sent=current;
                streams.put(viewer,stream);
            }
            ItemSelection select(Player viewer,double distance,int previous) {
                Tier quality=tier(Group.this,viewer);
                var selected=itemSelector.select(viewer,quality==Tier.LOW || quality==Tier.HOLD?Double.MAX_VALUE:distance,previous);
                if(selected.items().length!=parts.size())
                    throw new IllegalStateException("Item selection size mismatch");
                return selected;
            }
            State[] distantPose() {
                if(far!=null) return far;
                if(farTarget==null) {
                    boolean same=true;
                    for(var value:current) if(value.duration()>0 && value.duration()!=farTicks) { same=false; break; }
                    if(same) return current;
                }
                far=current.clone();
                for(int i=0;i<far.length;i++) {
                    State value=parts.get(i).snapshot();
                    var target=farTarget==null ? value.duration()>0 ? value.transform() : null : farTarget.apply(i);
                    far[i]=target==null ? value : pose(value,target,farTicks);
                }
                return far;
            }
            void route(Player viewer,State[] from,State[] to,ItemSelection before,ItemSelection after) {
                // An unchanged selection has no impact on the pose or movement
                // packet. These may still be shared across geometry levels.
                if(before==after) before=after=null;
                for(int i=0;i<used;i++) {
                    var bucket=buckets.get(i);
                    if(bucket.from==from && bucket.to==to && bucket.before==before && bucket.after==after) {
                        bucket.players.add(viewer);
                        return;
                    }
                }
                if(used==buckets.size()) buckets.add(new Recipients());
                var bucket=buckets.get(used++);
                bucket.from=from;
                bucket.to=to;
                bucket.before=before;
                bucket.after=after;
                bucket.players.add(viewer);
            }
            void publish(int combined,boolean movingOnly) {
                State[] previous=current;
                boolean changed=(combined&POSE)!=0;
                if(changed || current==null) capture();
                boolean force=sync || changed && farTicks==0;
                lagged=false;
                for(var viewer:tracked.values()) {
                    var stream=streams.get(viewer);
                    double distance=locations.get(viewer).distance(at);
                    var band=stream.band=NativeDisplays.band(distance,limit,margin,stream.band);
                    // Distance can cross both hysteresis boundaries between poses.
                    if(band==Band.NEAR) stream.due=0;
                    if(movingOnly) continue;
                    State[] target=null;
                    if(force) {
                        target=current;
                        stream.due=0;
                    } else if(band==Band.NEAR) {
                        if(farTicks!=0 || stream.behind) target=current;
                    } else if(band==Band.FAR && tick>=stream.due) {
                        if(farTicks!=0) {
                            target=distantPose();
                            stream.due=tick+farTicks;
                        } else if(stream.behind) target=current;
                    }
                    Tier quality=tier(Group.this,viewer);
                    if(!force && (quality==Tier.HOLD || quality!=Tier.FULL && (tick+serial)%4!=0)) target=null;
                    var before=stream.selection;
                    var after=itemSelector==null?null:select(viewer,distance,
                        resetSelection || before==null ? -1 : before.level());
                    if(before!=null && after!=null && before.level()!=after.level()) stream.switches++;
                    stream.selection=after;
                    if(target==null) {
                        // A skipped update is retried even when the next tick has
                        // no dirty part. The comparison uses this viewer's baseline.
                        if(changed) stream.behind=true;
                        lagged|=stream.behind && quality!=Tier.HOLD;
                        if(before!=after || (combined&~POSE)!=0 || moves[0]!=null) route(viewer,null,null,before,after);
                    } else {
                        route(viewer,stream.sent,target,before,after);
                        stream.sent=target;
                        stream.behind=false;
                    }
                }
                for(int j=0;j<used;j++) {
                    var bucket=buckets.get(j);
                    messages.clear();
                    for(int i=0;i<parts.size();i++) {
                        var part=parts.get(i);
                        var value=part.snapshot();
                        int mask=masks[i]&~POSE;
                        if(bucket.to!=null) {
                            if(bucket.to==current && bucket.from==previous) mask|=masks[i]&POSE;
                            else {
                                var target=bucket.to[i];
                                mask|=poseDelta(bucket.from[i],target);
                                if(bucket.to==far && (mask&POSE)!=0) value=target;
                            }
                        }
                        // The item baseline belongs to the actual connection. Substituting
                        // an item alone must not reset a pending far interpolation.
                        if(itemSelector!=null) mask&=~ITEM;
                        if(bucket.before!=bucket.after) {
                            var next=bucket.after==null?value.item():bucket.after.items()[i];
                            if(bucket.before==null || !Objects.equals(bucket.before.items()[i],next)) {
                                mask|=ITEM;
                                value=withItem(value,next);
                            }
                        }
                        if(mask!=0) messages.add(wire.metadata(part.wireId,value,mask));
                        if(moves[i]!=null) messages.add(moves[i]);
                    }
                    if(!messages.isEmpty()) {
                        Batch batch=bucket.to==null ? held : bucket.to==current ? normal : distant;
                        batch.append(Group.this,bucket.players,messages);
                    }
                }
            }
        }
        private void removeFrom(Player viewer) {
            if(packs.costs.active()) packs.costs.submit(cost,1,1,false);
            var plan=budgets.get(viewer);
            if(plan!=null) plan.sent(1,4L*parts.size()+2);
            remove(viewer,destroy,parts.size());
        }
        private void clearViewers() {
            membership=null;
            for(var viewer:tracked.values()) removeFrom(viewer);
            tracked.clear();
            if(motion!=null) motion.streams.clear();
            entering.clear();
            nearest=Double.POSITIVE_INFINITY;
        }
        void close() {
            if(closed) return;
            closed=true;
            groups.remove(this);
            for(var plan:budgets.values()) plan.forget(this);
            clearViewers();
            if(permitted!=null) permitted.clear();
            filter=null;
        }
        private void retire(Reason reason) {
            if(closed) return;
            close();
            lost.accept(this,reason);
        }
        private void fail(Throwable e) {
            plugin.getLogger().warning("Retiring packet display group: "+e);
            retire(Reason.FAILURE);
        }
    }
}

package lab.modelcore;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.logging.Logger;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import lab.modelcore.api.*;
import lab.modelcore.pack.PackBuilder;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.PacketDisplaysTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

/** Production Ray compiler, artifact loader, API, item selection and packet deltas.
 * The server registry and network socket are replaced by value tokens and a recording wire. */
class RayPlaybackTest {
    private static Path build(Path dir) throws Exception {
        Path models=Files.createDirectory(dir.resolve("models"));
        assertTrue(ImageIO.write(new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB),"png",models.resolve("bank.png").toFile()));
        Files.writeString(models.resolve("bank.geo.json"),"""
            {"minecraft:geometry":[{"description":{"identifier":"geometry.bank","texture_width":16,"texture_height":16},
             "bones":[{"name":"body","pivot":[0,0,0],"cubes":[{"origin":[-1,1,-1],"size":[2,2,2],"uv":[0,0]}]}]}]}
            """);
        var clips=map();
        for(int i=0;i<17;i++) {
            String name=String.format(Locale.ROOT,"clip%02d.%s",i+1,i==0 || i==16?"idle":"swing"+i);
            clips.put(name,map("loop",true,"animation_length",1,"bones",map("body",map("position",List.of(0,i,0)))));
        }
        Files.writeString(models.resolve("bank.animation.json"),json(map("animations",clips)));
        Files.writeString(models.resolve("bank.ui.json"),json(map("backend","ray","animations","all","clip_page_size",16)));
        Path out=dir.resolve("deployment");
        PackBuilder.build(dir,out,new PackBuilder.Options(1,900,Duration.ofMinutes(1),256L<<20,dir.resolve("cache")),null);
        try(var zip=new ZipFile(out.resolve(ArtifactStore.PACK).toFile())) {
            for(String id:List.of("bank","bank.p2")) assertNotNull(zip.getEntry("assets/modelcore/items/"+id+".json"));
        }
        return out;
    }
    private static final class Resource extends ItemStack {
        final String model;
        final int rgb;
        Resource(Catalog.Model source,WorldTag tag) { model=source.itemModel().asString(); rgb=tag.encode(); }
        @Override public boolean equals(Object o) { return o instanceof Resource r && model.equals(r.model) && rgb==r.rgb; }
        @Override public int hashCode() { return Objects.hash(model,rgb); }
        @Override public String toString() { return model+" "+rgb; }
    }
    private long now=23_997;
    private final UUID worldId=new UUID(1,1),playerId=new UUID(1,2);
    private final List<Player> viewers=new ArrayList<>();
    private final World world=proxy(World.class,(p,m,a)->switch(m.getName()) {
        case "isChunkLoaded" -> true;
        case "getPlayersSeeingChunk" -> viewers;
        case "getUID" -> worldId;
        case "getName" -> "world";
        case "getGameTime" -> now;
        case "equals" -> p==a[0];
        case "hashCode" -> worldId.hashCode();
        default -> throw new AssertionError(m);
    });
    private final Player viewer=proxy(Player.class,(p,m,a)->switch(m.getName()) {
        case "isOnline","isChunkSent" -> true;
        case "getUniqueId" -> playerId;
        case "getWorld" -> world;
        case "getLocation" -> new Location(world,4,0,0);
        case "equals" -> p==a[0];
        case "hashCode" -> playerId.hashCode();
        default -> throw new AssertionError(m);
    });
    private final Server server=proxy(Server.class,(p,m,a)->switch(m.getName()) {
        case "isPrimaryThread" -> true;
        case "getWorld" -> worldId.equals(a[0])?world:null;
        case "getOnlinePlayers" -> viewers;
        default -> throw new AssertionError(m);
    });
    private final Plugin plugin=proxy(Plugin.class,(p,m,a)->switch(m.getName()) {
        case "getServer" -> server;
        case "getLogger" -> Logger.getAnonymousLogger();
        case "getConfig" -> new YamlConfiguration();
        case "getName" -> "owner";
        case "isEnabled" -> true;
        default -> throw new AssertionError(m);
    });
    private boolean reject;
    private final PacketDisplaysTest.Wire wire=new PacketDisplaysTest().new Wire();
    private final PackPublisher packs=new PackPublisher(plugin,wire,path->{
        throw new AssertionError("Unexpected Native item "+path);
    },(source,tag)->{
        if(reject) throw new IllegalStateException("item unavailable");
        return new Resource(source,tag);
    });
    private final ExternalDisplays displays=new ExternalDisplays(plugin,1,packs);
    private List<Object> tick() {
        packs.virtual.begin();
        displays.tick();
        packs.virtual.flush();
        return wire.read(viewer);
    }
    private int item(WorldDisplay display,String id,WorldTag tag,boolean spawn) {
        var packets=tick();
        assertEquals(spawn?2:1,packets.size(),packets::toString);
        var data=assertInstanceOf(PacketDisplaysTest.Data.class,packets.getLast());
        if(spawn) {
            var added=assertInstanceOf(PacketDisplaysTest.Add.class,packets.getFirst());
            assertEquals(display.entityId(),added.uuid());
            assertEquals(added.id(),data.id());
        } else assertEquals(DisplayPackets.ITEM,data.mask()&DisplayPackets.ITEM);
        assertEquals(id,display.modelId());
        var stack=assertInstanceOf(Resource.class,data.state().item());
        assertEquals("modelcore:"+id,stack.model);
        assertEquals(tag,WorldTag.decode(stack.rgb));
        assertEquals(display.playback().carrier().itemModel(),stack.model);
        assertEquals(display.playback().carrier().rgb(),stack.rgb);
        return data.id();
    }

    @Test void switchPauseReloadRetryAndReturnOnOneCarrier(@TempDir Path root) throws Exception {
        var out=build(root);
        var build=ArtifactStore.validate(out);
        var same=ArtifactStore.validate(out);
        assertTrue(build.sameArtifacts(same));
        viewers.add(viewer);
        var field=Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        assertNull(field.get(null));
        field.set(null,server);
        try {
            var service=new ModelCoreServiceImpl(build,null,displays,packs);
            packs.metadata(build);
            displays.migrate(build.catalog(),build.rigs().keySet());
            assertEquals("ray",service.details("bank").orElseThrow().backend());
            var actions=service.actions("bank");
            assertEquals(17,actions.size());
            assertEquals("bank.p2",actions.getLast().modelId());
            assertEquals(0,actions.getLast().clip().index());
            assertEquals("clip17.idle",actions.getLast().clip().name());
            var display=service.place(plugin,new Location(world,0,0,0),"bank",DisplayAnimation.standard(0),1);
            var uuid=display.entityId();
            int id=item(display,"bank",WorldTag.at(now,0,0,0),true);
            var loose=service.playback("bank",DisplayAnimation.standard(0),world);
            var enabled=java.util.EnumSet.copyOf(RuntimeModules.DEFAULTS.enabled());
            enabled.remove(RuntimeModules.Key.ITEMS);
            displays.modules(new RuntimeModules(enabled));
            assertThrows(IllegalStateException.class,loose::progress);
            assertThrows(UnsupportedOperationException.class,()->service.createItem("bank",DisplayAnimation.standard(0),world));
            assertTrue(display.isAlive());
            assertTrue(tick().isEmpty());
            now+=2;
            display.playAnimation("swing15");
            assertEquals(id,item(display,"bank",WorldTag.at(now,15,0,0),false));
            displays.modules(RuntimeModules.DEFAULTS);
            assertThrows(IllegalStateException.class,loose::progress);
            var previous=display.playback();
            for(String bad:List.of("idle","unknown",""))
                assertThrows(IllegalArgumentException.class,()->display.playAnimation(bad));
            reject=true;
            assertThrows(IllegalStateException.class,()->display.playAnimation("clip17.idle"));
            assertThrows(IllegalStateException.class,display::pause);
            reject=false;
            now+=5;
            display.resume();
            assertEquals(.25,display.progress(),1e-9);
            assertSame(previous,display.playback());
            assertTrue(tick().isEmpty());

            display.playAnimation("  CLIP17.IDLE  ");
            assertEquals(0,display.progress());
            assertEquals(id,item(display,"bank.p2",WorldTag.at(now,0,0,0),false));
            assertThrows(IllegalArgumentException.class,()->display.play(DisplayAnimation.standard(1)));
            now+=10;
            display.pause();
            assertEquals(id,item(display,"bank.p2",WorldTag.paused(.5,0),false));
            var paused=display.playback();
            now+=75;
            reject=true;
            assertThrows(IllegalStateException.class,display::resume);
            assertThrows(IllegalStateException.class,()->display.playAnimation("clip01.idle"));
            reject=false;
            assertSame(paused,display.playback());
            assertEquals(.5,display.progress(),1e-9);
            service.publish(ModelCoreServiceImpl.snapshot(same,null,displays,packs));
            packs.metadata(same);
            displays.migrate(same.catalog(),same.rigs().keySet());
            assertThrows(IllegalStateException.class,paused::progress);
            assertTrue(display.isAlive());
            assertEquals(uuid,display.entityId());
            assertEquals(.5,display.progress(),1e-9);
            assertTrue(tick().isEmpty());
            display.resume();
            assertEquals(id,item(display,"bank.p2",WorldTag.at(now-10,0,0,0),false));
            now+=5;
            assertEquals(.75,display.progress(),1e-9);
            var moving=display.playback();
            service.publish(ModelCoreServiceImpl.snapshot(build,null,displays,packs));
            packs.metadata(build);
            displays.migrate(build.catalog(),build.rigs().keySet());
            assertThrows(IllegalStateException.class,moving::progress);
            assertThrows(IllegalStateException.class,paused::progress,"reusing an earlier verified build cannot revive stale sessions");
            assertEquals(.75,display.progress(),1e-9);
            assertEquals(now-15,display.playback().startedAt());
            assertTrue(tick().isEmpty());

            wire.reject=viewer;
            display.playAnimation("clip01.idle");
            var failed=tick();
            assertArrayEquals(new int[]{id},assertInstanceOf(PacketDisplaysTest.Remove.class,failed.getFirst()).ids());
            assertTrue(display.isAlive());
            wire.reject=null;
            now+=2;
            assertEquals(id,item(display,"bank",WorldTag.at(now-2,0,0,0),true));
            assertEquals(.1,display.progress(),1e-9);
            var last=display.playback();
            assertEquals(1,service.clear(plugin));
            assertEquals(0,service.clear(plugin));
            assertFalse(display.isAlive());
            assertThrows(IllegalStateException.class,last::progress);
            var removed=tick();
            assertEquals(1,removed.size());
            assertArrayEquals(new int[]{id},assertInstanceOf(PacketDisplaysTest.Remove.class,removed.getFirst()).ids());
            assertTrue(tick().isEmpty());

            // The released quota can immediately be reused. Even a handle removed before
            // its first tick must invalidate its initial playback and never reach the wire.
            var fresh=service.place(plugin,new Location(world,0,0,0),"bank",DisplayAnimation.standard(0),1);
            var initial=fresh.playback();
            fresh.remove();
            assertThrows(IllegalStateException.class,initial::progress);
            assertTrue(tick().isEmpty());
        } finally {
            try { displays.clearAll(); } finally { field.set(null,null); }
        }
    }
}

package liveqa;

import io.netty.channel.*;
import io.netty.buffer.ByteBuf;
import java.io.*;
import java.nio.file.*;
import java.util.UUID;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.game.*;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;

/** 26.3 test server only. No changes to writes, acknowledgements, inventory or state IDs. */
final class Meter extends ChannelDuplexHandler {
    private final Channel channel;
    private final PrintWriter file;
    private final String name="qa_live_menu";
    private long rx,tx;
    Meter(Player who,Path dir)throws IOException {
        file=new PrintWriter(Files.newBufferedWriter(dir.resolve("packets.csv"),StandardOpenOption.CREATE_NEW));
        file.println("ns,direction,kind,window,state,slot,rx,tx");
        channel=((CraftPlayer)who).getHandle().connection.connection.channel;
        channel.pipeline().addFirst(name+"_bytes",new ChannelDuplexHandler(){
            @Override public void write(ChannelHandlerContext ctx,Object msg,ChannelPromise promise)throws Exception{
                if(msg instanceof ByteBuf buf)tx+=buf.readableBytes();
                super.write(ctx,msg,promise);
            }
            @Override public void channelRead(ChannelHandlerContext ctx,Object msg)throws Exception{
                if(msg instanceof ByteBuf buf)rx+=buf.readableBytes();
                super.channelRead(ctx,msg);
            }
        });
        channel.pipeline().addBefore("packet_handler",name,this);
    }
    @Override public void write(ChannelHandlerContext ctx,Object msg,ChannelPromise promise)throws Exception{
        inspect(msg,"out");
        super.write(ctx,msg,promise);
    }
    @Override public void channelRead(ChannelHandlerContext ctx,Object msg)throws Exception{
        inspect(msg,"in");
        super.channelRead(ctx,msg);
    }
    void sample(){
        channel.eventLoop().execute(()->log("server","tick",-1,-1,-1));
    }
    void close(){
        channel.eventLoop().execute(()->{
            for(String key:new String[]{name,name+"_bytes"})if(channel.pipeline().get(key)!=null)channel.pipeline().remove(key);
            log("server","end",-1,-1,-1);
            file.close();
        });
    }
    private void log(String direction,String kind,int id,int state,int slot){
        file.println(System.nanoTime()+","+direction+","+kind+","+id+","+state+","+slot+","+rx+","+tx);
    }
    private void inspect(Object msg,String dir){
        switch(msg) {
            case BundlePacket<?> bundle -> {for(var child:bundle.subPackets())inspect(child,dir);}
            case ClientboundOpenScreenPacket p -> log(dir,"open",p.getContainerId(),-1,-1);
            case ClientboundContainerClosePacket p -> log(dir,"close",p.getContainerId(),-1,-1);
            case ClientboundContainerSetSlotPacket p -> log(dir,"slot",p.getContainerId(),p.getStateId(),p.getSlot());
            case ClientboundContainerSetContentPacket p -> log(dir,"all",p.containerId(),p.stateId(),-1);
            case ServerboundContainerClickPacket p -> log(dir,"click",p.containerId(),p.stateId(),p.slotNum());
            case ServerboundContainerClosePacket p -> log(dir,"close",p.getContainerId(),-1,-1);
            default -> {}
        }
    }
}

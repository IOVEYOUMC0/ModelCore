package liveqa;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.zip.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import net.minecraft.data.AtlasIds;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import org.lwjgl.opengl.*;
import static org.lwjgl.opengl.GL11.*;

/** Read the already rendered back buffer before SDL swap. Never request refresh, write pixels or change any game data. */
public final class Observe {
    private static final Path dir=Path.of(System.getProperty("liveqa.output"));
    private static final String capture=System.getProperty("liveqa.capture","menu");
    private static int screens,containers,rebuilds,resizes,pip;
    private static long index,lastCapture;
    private static PrintWriter frames,events;
    private static ByteBuffer buffer;
    private static final ArrayBlockingQueue<byte[]> queue=new ArrayBlockingQueue<>(32);
    private static final ArrayBlockingQueue<byte[]> pool=new ArrayBlockingQueue<>(32);
    private static final byte[] done=new byte[0];
    private static Thread thread;
    private static volatile Throwable failure;
    private static boolean recorded;
    // Read-only GL queries on the render thread. Never bind or replace a client texture.
    private static void inspectAtlas(Minecraft mc) {
        recorded=true;
        try(var out=printer("atlas.csv","atlas,level,width,height,format,compressed,bytes")) {
            TextureAtlas atlas=mc.getAtlasManager().getAtlasOrThrow(AtlasIds.ITEMS);
            if(atlas.getTexture() instanceof GlTexture gl &&
                (GL.getCapabilities().OpenGL45 || GL.getCapabilities().GL_ARB_direct_state_access)) {
                for(int level=0;level<gl.getMipLevels();level++) {
                    int id=gl.glId();
                    int w=GL45.glGetTextureLevelParameteri(id,level,GL_TEXTURE_WIDTH);
                    int h=GL45.glGetTextureLevelParameteri(id,level,GL_TEXTURE_HEIGHT);
                    int format=GL45.glGetTextureLevelParameteri(id,level,GL_TEXTURE_INTERNAL_FORMAT);
                    int comp=GL45.glGetTextureLevelParameteri(id,level,GL13.GL_TEXTURE_COMPRESSED);
                    long bytes=comp!=0?GL45.glGetTextureLevelParameteri(id,level,GL13.GL_TEXTURE_COMPRESSED_IMAGE_SIZE):
                        format==GL_RGBA8?4L*w*h:-1;
                    out.println("items,"+level+","+w+","+h+","+format+","+comp+","+bytes);
                }
            } else {
                var tex=atlas.getTexture();
                for(int i=0;i<tex.getMipLevels();i++)out.println("items,"+i+","+tex.getWidth(i)+","+tex.getHeight(i)+","+tex.getFormat()+",-1,-1");
            }
            var sprite=atlas.getSprite(Identifier.parse("modelcore:item/lesson_glyphs"));
            if(sprite!=atlas.missingSprite()) {
                var source=sprite.contents();
                out.println("glyphs,0,"+source.width()+","+source.height()+",region,0,"+4L*source.width()*source.height());
            }
            System.out.println("[live-qa] font options unicode="+mc.options.forceUnicodeFont().get()
                +" japanese="+mc.options.japaneseGlyphVariants().get());
        }catch(Exception e){e.printStackTrace();}
    }
    private static PrintWriter printer(String file,String columns)throws Exception{
        PrintWriter w=new PrintWriter(Files.newBufferedWriter(dir.resolve(file),StandardOpenOption.CREATE_NEW));
        w.println(columns);
        return w;
    }
    static {
        try{
            frames=printer("frames.csv","frame,ns,read_ns,screen,menu,window,state,screenInit,containerInit,rebuild,resize,pip,width,height,scale,mouseX,mouseY,cursor,gameTime,pixels");
            events=printer("init.csv","ns,event,screen");
            if(!capture.equals("none")){
                thread=Thread.ofPlatform().daemon().name("Live QA pixels").start(Observe::writer);
            }
            Runtime.getRuntime().addShutdownHook(new Thread(()->{
                frames.close(); events.close();
                if(thread!=null)try{
                    if(thread.isAlive())queue.offer(done,10,TimeUnit.SECONDS);
                    thread.join(16000);
                }catch(Exception e){e.printStackTrace();}
            }));
        }catch(Exception e){throw new ExceptionInInitializerError(e);}
    }
    private static void writer(){
        try(var raw=new BufferedOutputStream(Files.newOutputStream(dir.resolve("pixels.zlib"),StandardOpenOption.CREATE_NEW),1048576);
            var z=new DeflaterOutputStream(raw,new Deflater(1),262144)){
            for(byte[] bytes;(bytes=queue.take())!=done;){
                z.write(bytes);
                pool.offer(bytes);
            }
        }catch(Throwable e){failure=e;e.printStackTrace();}
    }
    private static void event(Object o,String name){
        events.println(System.nanoTime()+","+name+","+System.identityHashCode(o));
        events.flush();
    }
    public static void screenInit(Object o){if(o instanceof ContainerScreen){screens++;event(o,"screen");}}
    public static void containerInit(Object o){if(o instanceof ContainerScreen){containers++;event(o,"container");}}
    public static void resize(Object o){if(o instanceof ContainerScreen){resizes++;event(o,"resize");}}
    public static void rebuild(Object o){if(o instanceof ContainerScreen){rebuilds++;event(o,"widgets");}}
    public static void oversized(Object o){pip++;}
    public static void frame(Object ignored){
        var mc=Minecraft.getInstance();
        if(mc==null || mc.player==null || mc.level==null || mc.gui==null)return;
        long t=System.nanoTime();
        var w=mc.getWindow();
        var s=mc.gui.screen();
        var m=mc.player.containerMenu;
        int width=w.getWidth(),height=w.getHeight(),scale=w.getGuiScale();
        boolean in=s instanceof ContainerScreen;
        if(in&&!recorded&&Boolean.getBoolean("liveqa.atlas"))inspectAtlas(mc);
        boolean take=thread!=null && mc.gui.overlay()==null && (in || t-lastCapture>40000000L);
        if(take){
            boolean small=capture.equals("motion");
            int rw=Math.min(width,(small?168:184)*scale),rh=Math.min(height,(small?112:230)*scale);
            int offset=small?37*scale:0;
            int y=Math.clamp((height-rh)/2+offset,0,height-rh);
            int n=rw*rh*4;
            int total=Math.multiplyExact(Math.multiplyExact(width,height),4);
            if(buffer==null ||buffer.capacity()<total)buffer=ByteBuffer.allocateDirect(total);
            buffer.clear();
            int old=GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            if(old!=0)GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER,0);
            int pbo=glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
            int stride=glGetInteger(GL_PACK_ROW_LENGTH),left=glGetInteger(GL_PACK_SKIP_PIXELS),top=glGetInteger(GL_PACK_SKIP_ROWS);
            int alignment=glGetInteger(GL_PACK_ALIGNMENT);
            if(index<3 || lastCapture==0)System.out.println("[live-qa] readback stride="+stride+" pbo="+pbo+" offset="+left+"x"+top+" align="+alignment+" fbo="+old);
            try{
                if(pbo!=0)GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,0);
                glPixelStorei(GL_PACK_ROW_LENGTH,0);
                glPixelStorei(GL_PACK_SKIP_PIXELS,0);
                glPixelStorei(GL_PACK_SKIP_ROWS,0);
                glPixelStorei(GL_PACK_ALIGNMENT,1);
                glReadPixels((width-rw)/2,y,rw,rh,GL12.GL_BGRA,GL_UNSIGNED_BYTE,buffer);
            } finally {
                glPixelStorei(GL_PACK_ROW_LENGTH,stride);
                glPixelStorei(GL_PACK_SKIP_PIXELS,left);
                glPixelStorei(GL_PACK_SKIP_ROWS,top);
                glPixelStorei(GL_PACK_ALIGNMENT,alignment);
                if(pbo!=0)GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,pbo);
                if(old!=0)GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER,old);
            }
            byte[] row=pool.poll();
            if(row==null || row.length!=16+n)row=new byte[16+n];
            ByteBuffer.wrap(row).putLong(index).putInt(rw).putInt(rh);
            buffer.get(row,16,n);
            try{
                if(failure!=null || !queue.offer(row,3,TimeUnit.SECONDS))throw new IllegalStateException("Capture backlog",failure);
            } catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            lastCapture=t;
        }
        frames.println(index+","+t+","+(System.nanoTime()-t)+","+System.identityHashCode(s)+","+System.identityHashCode(m)
            +","+m.containerId+","+m.getStateId()+","+screens+","+containers+","+rebuilds+","+resizes+","+pip+","
            +width+","+height+","+scale+","+mc.mouseHandler.xpos()+","+mc.mouseHandler.ypos()+","+m.getCarried().getCount()+","+mc.level.getGameTime()+","+(take?1:0));
        if(++index%60==0)frames.flush();
    }
}

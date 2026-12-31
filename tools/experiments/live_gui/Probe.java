package liveqa;

import java.lang.classfile.*;
import java.lang.constant.*;
import java.lang.instrument.*;
import java.security.ProtectionDomain;
import java.util.*;

/** Optional, read-only counters for one local 26.3 client. No parameters are supplied to the game. */
public final class Probe implements ClassFileTransformer {
    private static final Map<String,Map<String,String>> TARGETS=Map.of(
        "net/minecraft/client/gui/screens/Screen",Map.of("init(II)V","screenInit","resize(II)V","resize","rebuildWidgets()V","rebuild"),
        "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen",Map.of("init()V","containerInit"),
        "net/minecraft/client/gui/render/pip/OversizedItemRenderer",Map.of("renderToTexture","oversized"),
        "com/mojang/renderpearl/backend/opengl/GlSurface",Map.of("present()V","frame")
    );
    public static void premain(String folder,Instrumentation instrumentation) {
        System.setProperty("liveqa.output",folder);
        instrumentation.addTransformer(new Probe());
        Thread.ofPlatform().daemon().name("Live QA clock").start(()->{
            try(var file=new java.io.PrintWriter(java.nio.file.Files.newBufferedWriter(java.nio.file.Path.of(folder,"clock.csv")))){
                file.println("send,server,receive");
                for(int pass=0;pass<10;pass++){
                    for(int i=0;i<10;i++){
                        var url=java.net.URI.create("http://127.0.0.1:29739/clock").toURL();
                        long before=System.nanoTime();
                        try(var in=url.openStream()){
                            var stamp=new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                            file.println(before+","+stamp+","+System.nanoTime());
                        }
                    }
                    file.flush();Thread.sleep(30000);
                }
            } catch(Exception e){e.printStackTrace();}
        });
    }
    @Override public byte[] transform(ClassLoader loader,String name,Class<?> type,ProtectionDomain domain,byte[] bytes) {
        if(name==null || !TARGETS.containsKey(name))return null;
        try {
            var cf=ClassFile.of();
            var model=cf.parse(bytes);
            for(var entry:TARGETS.get(name).entrySet()) {
                var key=entry.getKey();
                var transform=ClassTransform.transformingMethodBodies(m->{
                    String method=m.methodName().stringValue();
                    return (key.equals(method) && (m.flags().flagsMask()&0x40)==0)
                        ||key.equals(method+m.methodType().stringValue());
                },new CodeTransform(){
                    public void atStart(CodeBuilder code) {
                        System.out.println("[live-qa] observe "+name+"."+key);
                        code.aload(0).invokestatic(ClassDesc.of("liveqa.Observe"),entry.getValue(),
                            MethodTypeDesc.of(ConstantDescs.CD_void,ConstantDescs.CD_Object));
                    }
                    public void accept(CodeBuilder b,CodeElement e) { b.with(e); }
                });
                bytes=cf.transformClass(model,transform);
                model=cf.parse(bytes);
            }
            return bytes;
        } catch(Throwable t) {
            t.printStackTrace();
            return null;
        }
    }
}

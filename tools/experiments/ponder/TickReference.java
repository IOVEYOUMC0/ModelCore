package liveqa;

import java.util.*;
import java.util.concurrent.*;
import lab.modelcore.api.BoneSampler;
import lab.modelcore.api.ModelCoreService;

/** Optional server-side control for the marked experiments. Never drives the GPU overlay. */
final class TickReference {
    record Target(String model,String bone,double[] offset,int clip,double from,double to,
                  double[] center,double factor,double heading,double pitch,double[] pan){}
    private final ModelCoreService api;
    private final LiveGui.Audit log;
    private final Map<String,CompletableFuture<BoneSampler>> pending=new HashMap<>();
    private final Map<String,BoneSampler.Frame> frames=new HashMap<>();
    private final double[] output=new double[3];
    TickReference(ModelCoreService api,LiveGui.Audit log){this.api=api;this.log=log;}
    void prepare(Target t) {
        String id=t.model+"/"+t.bone;
        pending.computeIfAbsent(id,k->api.prepareBones(t.model,List.of(t.bone)).toCompletableFuture());
    }
    void sample(Target t,double progress,double yaw,double zoom,String name) {
        String id=t.model+"/"+t.bone;
        var req=pending.get(id);
        if(req==null || !req.isDone())return;
        if(req.isCompletedExceptionally()){
            try {req.join();} catch(CompletionException bad){log.log("reference_error","key",id,"error",bad.toString());}
            pending.remove(id);
            return;
        }
        var cursor=frames.computeIfAbsent(id,k->req.join().frame());
        long start=System.nanoTime();
        cursor.sample(t.clip,t.from+(t.to-t.from)*progress);
        cursor.point(0,t.offset[0],t.offset[1],t.offset[2],output,0);
        double a=Math.toRadians(yaw+t.heading),p=Math.toRadians(t.pitch);
        double s=Math.sin(a),c=Math.cos(a),q=Math.sin(p),k=Math.cos(p);
        double x=output[0]-t.center[0],y=output[1]-t.center[1],z=output[2]-t.center[2];
        double u=41+t.pan[0]+(c*x-s*z)*t.factor*zoom;
        double v=49+t.pan[1]-(k*y-q*(s*x+c*z))*t.factor*zoom;
        long elapsed=System.nanoTime()-start;
        log.log("reference","key",name,"progress",progress,"yaw",yaw,"x",u,"y",v,"cost",elapsed);
    }
}

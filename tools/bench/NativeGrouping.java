package lab.modelcore.compiler;

import java.time.Duration;
import java.util.*;
import static lab.modelcore.compiler.Data.map;

/** CPU-only development probe. Compile against each CLI jar and run from a fresh JVM. */
public final class NativeGrouping {
    public static void main(String[] args) {
        int bones=Integer.parseInt(args[0]),groups=Integer.parseInt(args[1]);
        var scene=new Scene();
        var channels=map();
        for(int i=0;i<bones;i++) {
            String name="b"+i;
            scene.bones.add(new Scene.Bone(name,name,-1,new double[3],new double[3]));
            scene.boxes.add(new Scene.Box(i,new double[3],new double[]{1,1,1},
                Affine.rotation(new double[3],new double[3]),new Scene.Face[6],false));
            // Deliberately order second copies after the other representatives.
            channels.put(name,map("position",map("0",List.of(i,0,0),"1",List.of(i+i%groups,0,0))));
        }
        Animation.gecko(scene,map("animations",map("idle",map("animation_length",1,"bones",channels))),map());
        var budget=new Budget(Duration.ofSeconds(60),256L<<20);
        var policy=new NativeMotion.Policy(1024,10,48);
        for(int iteration=-5;iteration<15;iteration++) {
            long start=System.nanoTime();
            var plan=NativeMotion.plan(scene,map(),policy,budget);
            long nanos=System.nanoTime()-start;
            if(plan.groups().size()!=groups || budget.reserved()!=0) throw new AssertionError("wrong result");
            if(iteration>=0) System.out.printf(Locale.ROOT,"%d,%d,%d,%d,%d%n",bones,groups,iteration,plan.samples(),nanos);
        }
    }
}

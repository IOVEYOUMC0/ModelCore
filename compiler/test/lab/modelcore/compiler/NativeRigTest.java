package lab.modelcore.compiler;

import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static lab.modelcore.checks.TestWorkspace.V3;
import static lab.modelcore.compiler.Data.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeRigTest {
    @Test void replayVanillaItemCoordinatesAgainstSource() throws Exception {
        var budget=new Budget(Duration.ofSeconds(60),128L<<20);
        for(String name:List.of("manta","lantern")) {
            var options=map("backend","native","native_motion",true,"animation","idle",
                "world",map("scale",1.25,"origin",List.of(2,-4,3)));
            try(var in=new Inputs(V3,budget)) {
                var scene=new ModelReader(in,in.local(in.root,"examples/"+name+".bbmodel"),options).load();
                var product=NativeModel.compile(name,scene,options,budget);
                var rig=NativeRig.read(product.report());
                assertEquals(name.equals("manta")?10:3,rig.groups());
                var clip=Animation.select(scene,options).getFirst();
                if(name.equals("manta")) {
                    for(int tick=0;tick<40;tick+=2) {
                        assertEquals(2,rig.sampleTicks(0,tick/40.,40,2));
                        assertEquals(4,rig.sampleTicks(0,tick/40.,40,4));
                    }
                }
                var pose=new Animation.Pose(scene);
                var transform=sub(sub(product.item(),"model"),"transformation");
                var translation=vec(transform.get("translation"),3);
                var scale=vec(transform.get("scale"),3);
                var origin=xyz(sub(options,"world"),"origin");
                float[] v=new float[7];
                var elements=rows(product.model(),"elements");
                assertEquals(scene.boxes.size(),elements.size());
                for(double phase:new double[]{0,.25,.5,.75,1}) {
                    clip.pose(scene,clip.length*phase,pose);
                    for(int group=0;group<rig.groups();group++) {
                        rig.pose(0,group,phase,v);
                        for(int index:rig.cubes(group)) {
                            var box=scene.boxes.get(index);
                            var expected=new Geometry(box,pose.matrix,box.bone()*12);
                            var element=obj(elements.get(index));
                            var low=vec(element.get("from"),3);
                            var high=vec(element.get("to"),3);
                            var rotation=sub(element,"rotation");
                            var r=Affine.rotation(new double[3],new double[]{get(rotation,"x",0),
                                get(rotation,"y",0),get(rotation,"z",0)});
                            for(int corner=0;corner<8;corner++) {
                                double[] point=new double[3];
                                for(int i=0;i<3;i++) {
                                    double x=(low[i]+high[i])*.5;
                                    for(int j=0;j<3;j++) x+=r[4*i+j]*(high[j]-low[j])*.5*((corner&(4>>j))==0?-1:1);
                                    // The item JSON and the vanilla ItemDisplay renderer each rotate by pi about Y.
                                    int sign=i==1?1:-1;
                                    point[i]=sign*(translation[i]+sign*scale[i]*x/16-.5);
                                }
                                double[] cross=new double[3];
                                for(int i=0;i<3;i++) {
                                    int j=(i+1)%3,k=(i+2)%3;
                                    cross[i]=2*(v[j+3]*point[k]-v[k+3]*point[j]);
                                }
                                for(int i=0;i<3;i++) {
                                    int j=(i+1)%3,k=(i+2)%3;
                                    double actual=point[i]+v[i]+v[6]*cross[i]+v[j+3]*cross[k]-v[k+3]*cross[j];
                                    assertEquals((expected.corner(i,corner)-origin[i])*1.25/16,actual,2e-6);
                                }
                            }
                        }
                    }
                }
                var metadata=sub(product.report(),"native_motion");
                rig.pose(0,0,-0.0,v);
                assertThrows(IllegalArgumentException.class,()->rig.pose(-1,0,0,v));
                metadata.put("version",1);
                assertThrows(IllegalArgumentException.class,()->NativeRig.read(product.report()));
                metadata.put("version",NativeRig.VERSION);
                metadata.put("tracks",List.of("AA=="));
                assertThrows(IllegalArgumentException.class,()->NativeRig.read(product.report()));
            }
            assertEquals(0,budget.reserved());
        }
    }
}

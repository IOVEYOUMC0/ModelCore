package lab.modelcore.pack;

import java.io.IOException;
import java.util.*;
import java.util.zip.ZipFile;
import lab.modelcore.compiler.Affine;
import lab.modelcore.compiler.Budget;
import lab.modelcore.compiler.NativeRig;
import lab.modelcore.compiler.NativeGeometry;
import lab.modelcore.compiler.Product;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Data.*;

/** 1.21.x has no outer item transformation. Reserve FIXED for the world pose. */
final class LegacyNative {
    private LegacyNative() {}
    private static final double[] ZERO = new double[3];
    private static final double[] Y = {-1,1,-1};
    private static final double[] IDENTITY = Affine.rotation(ZERO,ZERO);

    static void validate(Map<String,Object> options) {
        require(!options.containsKey("native_frames"),"native_frames requires a 26.x Native target");
        require(!sub(sub(options,"world"),"display").containsKey("fixed"),
                "1.21.x reserves world.display.fixed for Native world placement");
    }

    static Product adapt(Product product) {
        var spec=new LinkedHashMap<>(sub(product.item(),"model"));
        var transform=obj(spec.remove("transformation"));
        var model=new LinkedHashMap<>(product.model());
        model.put("display",display(sub(model,"display"),transform,IDENTITY,ZERO));
        return new Product(null,map("model",spec),model,product.report());
    }

    // Display rotations are Rx Ry Rz. Element rotations are Rz Ry Rx (Affine).
    // In centered model pixels a corner p goes to A * S * (C + k * Y * (R*p + P)) + a.
    private static Map<String,Object> display(Map<String,Object> source,Map<String,Object> transform,
                                              double[] r,double[] p) {
        double[] scale=xyz(transform,"scale"), center=xyz(transform,"translation");
        require(scale[0]>0 && scale[0]==scale[1] && scale[1]==scale[2]
                && rows(transform,"left_rotation").equals(List.of(0,1,0,0))
                && rows(transform,"right_rotation").equals(List.of(0,0,0,1)),
                "Unsupported Native item transform for 1.21.x");
        for(int i=0;i<3;i++) center[i]=16*(center[i]-.5+Y[i]*scale[i]*.5)+scale[i]*Y[i]*p[i];
        var result=map();
        source.forEach((key,value)->{
            var d=key.equals("fixed")?Map.<String,Object>of():obj(value);
            boolean left=key.endsWith("lefthand");
            double[] t=xyz(d,"translation"),angles=xyz(d,"rotation");
            double[] s=d.isEmpty()?new double[]{1,1,1}:xyz(d,"scale");
            require(r==IDENTITY || s[0]==s[1] && s[1]==s[2],
                    "1.21.5-1.21.10 cannot preserve nonuniform display scale on a rotated layer in "+key);
            if(left) { t[0]*=-1; angles[1]*=-1; angles[2]*=-1; }
            double[] inverse=Affine.rotation(ZERO,new double[]{-angles[0],-angles[1],-angles[2]});
            double[] b=new double[12];
            for(int i=0;i<3;i++) {
                for(int j=0;j<3;j++) {
                    double a=inverse[4*j+i];
                    t[i]+=a*s[j]*center[j];
                    for(int k=0;k<3;k++) b[4*i+k]+=a*Y[j]*r[4*j+k];
                }
                require(Math.abs(t[i])<=80 && Math.abs(s[i]*scale[i])<=4,
                        "1.21.x display transform exceeds translation or scale limits in "+key);
            }
            for(int i=0;i<3;i++) s[i]*=scale[i];
            double cosY=Math.hypot(b[0],b[1]);
            angles[1]=Math.toDegrees(Math.atan2(b[2],cosY));
            angles[0]=Math.toDegrees(cosY<1e-12?Math.atan2(b[9],b[5]):Math.atan2(-b[6],b[10]));
            angles[2]=cosY<1e-12?0:Math.toDegrees(Math.atan2(-b[1],b[0]));
            if(left) { t[0]*=-1; angles[1]*=-1; angles[2]*=-1; }
            result.put(key,map("rotation",values(angles),"translation",values(t),"scale",values(s)));
        });
        return result;
    }

    static void writeLayers(String id,Product product,Map<String,byte[]> files,PackTarget target) {
        var elements=rows(product.model(),"elements");
        writeItem(id,product,elements,files,target);
        if(!product.report().containsKey("native_motion")) return;
        var rig=NativeRig.read(product.report());
        for(int i=0;i<rig.groups();i++) {
            Budget.poll();
            writeItem(NativeRig.path(id,i),product,rig.cubes(i).stream().map(elements::get).toList(),files,target);
        }
    }

    // The ordinary item and layer zero already participate in the rig digest.
    // Follow the emitted item definition so missing secondary geometry cannot go unnoticed.
    static void verifyLayers(String name,ZipFile pack,ZipFile module,List<String> extra) throws IOException {
        String item=PackBuilder.PREFIX+"items/"+name+".json";
        var model=sub(PackBuilder.zipJson(pack,item),"model");
        var layers="minecraft:composite".equals(model.get("type")) ? rows(model,"models") : List.of(model);
        require(!layers.isEmpty() && layers.size()<=256,"Invalid Native layer count "+name);
        for(int i=0;i<layers.size();i++) {
            Budget.poll();
            var spec=obj(layers.get(i));
            String path=name+(i==0?"":"/layer"+i);
            require("minecraft:model".equals(spec.get("type")) && ("modelcore:item/"+path).equals(spec.get("model"))
                && !spec.containsKey("transformation"),"Invalid Native layer reference "+path);
            String file=PackBuilder.PREFIX+"models/item/"+path+".json";
            var entry=pack.getEntry(file);
            var copy=module.getEntry(file);
            require(entry!=null && copy!=null && entry.getSize()==copy.getSize() && entry.getCrc()==copy.getCrc(),
                    "Missing or damaged Native layer "+file);
            if(extra!=null && i>0) extra.add(file);
        }
    }

    // 1.21.5-1.21.10 support single-axis element rotations. Move each remaining common orientation
    // to a composite item layer. This preserves texture orientation and the entity count.
    static void writeItem(String name,Product product,List<Object> elements,Map<String,byte[]> files,
                                  PackTarget target) {
        if(product.report().containsKey("cull")) elements=NativeGeometry.visible(elements);
        var groups=new LinkedHashMap<List<Double>,List<Map<String,Object>>>();
        for(var raw:elements) {
            Budget.poll();
            var e=new LinkedHashMap<>(obj(raw));
            var rotation=sub(e,"rotation");
            e.remove("rotation");
            double[] angles={get(rotation,"x",0),get(rotation,"y",0),get(rotation,"z",0)};
            int axis=-1;
            for(int k=0;k<3;k++) if(angles[k]!=0) {
                if(axis!=-1 || !target.allowsAngle(angles[k])) { axis=-2; break; }
                axis=k;
            }
            List<Double> key=List.of();
            if(axis>=0) e.put("rotation",map("axis","xyz".substring(axis,axis+1),"angle",angles[axis],
                    "origin",rotation.get("origin")));
            else if(axis==-2) {
                key=values(angles);
                e.put("pivot",rotation.get("origin"));
            }
            groups.computeIfAbsent(key,ignored->new ArrayList<>()).add(e);
            require(groups.size()<=256,target.client()+" Native item exceeds 256 orientation layers: "+name);
        }
        var spec=new LinkedHashMap<>(sub(product.item(),"model"));
        var transform=obj(spec.remove("transformation"));
        var layers=new ArrayList<Object>();
        for(var group:groups.entrySet()) {
            Budget.poll();
            var cubes=group.getValue();
            double[] r=IDENTITY,p=ZERO;
            if(!group.getKey().isEmpty()) {
                r=Affine.rotation(ZERO,vec(group.getKey(),3));
                p=recenter(cubes,r);
            }
            String path=name+(layers.isEmpty()?"":"/layer"+layers.size());
            var ref=new LinkedHashMap<>(spec);
            ref.put("model","modelcore:item/"+path);
            layers.add(ref);
            var layer=new LinkedHashMap<>(product.model());
            layer.remove("_unculled");
            layer.put("elements",cubes);
            layer.put("display",display(sub(product.model(),"display"),transform,r,p));
            files.put(PackBuilder.PREFIX+"models/item/"+path+".json",json(layer).getBytes(UTF_8));
        }
        require(!layers.isEmpty(),target.client()+" Native item has no geometry: "+name);
        Object item=layers.size()==1?layers.getFirst():map("type","minecraft:composite","models",layers);
        files.put(PackBuilder.PREFIX+"items/"+name+".json",json(map("model",item)).getBytes(UTF_8));
    }

    private static double[] recenter(List<Map<String,Object>> cubes,double[] r) {
        double[] low={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY};
        double[] high={Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
        for(var cube:cubes) {
            Budget.poll();
            double[] pivot=vec(cube.remove("pivot"),3);
            for(String side:List.of("from","to")) {
                double[] q=xyz(cube,side);
                for(int i=0;i<3;i++) {
                    q[i]-=pivot[i];
                    for(int j=0;j<3;j++) q[i]+=r[j*4+i]*(pivot[j]-8);
                    low[i]=Math.min(low[i],q[i]);
                    high[i]=Math.max(high[i],q[i]);
                }
                cube.put(side,q);
            }
        }
        double[] mid=new double[3];
        for(int i=0;i<3;i++) mid[i]=(low[i]+high[i])*.5;
        for(var cube:cubes) {
            Budget.poll();
            for(String side:List.of("from","to")) {
                double[] q=(double[])cube.get(side);
                for(int i=0;i<3;i++) {
                    q[i]+=8-mid[i];
                    require(q[i]>=-16 && q[i]<=32,"1.21.5-1.21.10 rotated layer exceeds vanilla element coordinates");
                }
                cube.put(side,values(q));
            }
        }
        return new double[]{Affine.dot(r,0,mid),Affine.dot(r,4,mid),Affine.dot(r,8,mid)};
    }
}

package lab.modelcore.compiler;

import java.io.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static lab.modelcore.compiler.Scene.*;
import static lab.modelcore.compiler.Data.*;

/** Optional cache section for the geometry stage, before sidecar curves and attachment binding.
 * Bounds match the source reader. No Java serialization or allocation from unchecked lengths. */
final class BedrockGeometry {
    private static final int VERSION=1, LIMIT=4<<20;
    private BedrockGeometry() {}

    static String key(String file,String digest,Map<String,Object> options,Texture texture) {
        // Skin RGB and external animation keys do not affect UV projection. Pixel dimensions do.
        var factors=map("geometry_version",VERSION,"file",file,"hash",digest,
            "width",texture.pixels().getWidth(),"height",texture.pixels().getHeight()/texture.frames(),
            "u",texture.uScale(),"v",texture.vScale());
        for(String field:List.of("backend","native_variant","lighting","geometry_mode","geometry"))
            if(options.containsKey(field)) factors.put(field,options.get(field));
        return Inputs.hash(json(factors).getBytes(UTF_8));
    }

    static void save(ModelReader.GeometryCache cache,String key,Scene s,int firstWarning,Budget budget) {
        if(s.locators.size()>5000 || s.bones.size()>5000 || s.warnings.size()>8192) return;
        long estimate=128L+412L*s.boxes.size()+64L*s.bones.size()+64L*s.locators.size();
        for(var b:s.bones) estimate+=3L*b.name().length();
        for(var l:s.locators) estimate+=3L*l.name().length();
        for(int i=firstWarning;i<s.warnings.size();i++) estimate+=2+3L*s.warnings.get(i).length();
        if(estimate>LIMIT) return;
        try(var hold=budget.tryReserve(estimate*3)) {
            if(hold==null) return;
            var buf=new ByteArrayOutputStream((int)estimate);
            var out=new DataOutputStream(buf);
            out.writeInt(VERSION);
            out.writeInt(s.bones.size());
            for(int i=0;i<s.bones.size();i++) {
                budget.check();
                var b=s.bones.get(i);
                out.writeUTF(b.name());
                out.writeInt(b.parent());
                write(out,b.pivot(),b.rotation());
                out.writeBoolean(s.neverRender.get(i));
            }
            out.writeInt(s.locators.size());
            for(var l:s.locators) {
                out.writeUTF(l.name());
                out.writeInt(l.bone());
                write(out,l.position(),l.rotation());
            }
            out.writeInt(s.boxes.size());
            for(int i=0;i<s.boxes.size();i++) {
                budget.check();
                var b=s.boxes.get(i);
                out.writeInt(b.bone());
                write(out,b.centre(),b.half(),b.transform());
                out.writeBoolean(b.glow());
                var light=s.nativeLights.get(i);
                out.writeInt(light==null?-1:light.level());
                out.writeBoolean(light!=null && light.split());
                for(Face f:b.faces()) {
                    out.writeByte(f==null?-1:f.turn());
                    if(f!=null) write(out,f.uv());
                }
            }
            out.writeInt(s.thinCubes);
            out.writeInt(s.roundedAxes);
            out.writeInt(s.reflectedAxes);
            out.writeInt(s.warnings.size()-firstWarning);
            for(int i=firstWarning;i<s.warnings.size();i++) out.writeUTF(s.warnings.get(i));
            if(buf.size()<=LIMIT) cache.saveGeometry(key,buf.toByteArray());
        } catch(IOException ignored) { budget.check(); } // a UTF field or optional cache entry could not be written
    }
    private static void write(DataOutputStream out,double[]... vectors) throws IOException {
        for(var v:vectors) for(double x:v) out.writeDouble(x);
    }
    private static int count(DataInputStream in,int max) throws IOException {
        int n=in.readInt();
        if(n<0 || n>max) throw new IOException("Invalid geometry count/index");
        return n;
    }
    private static double[] vector(DataInputStream in,int n) throws IOException {
        var v=new double[n];
        for(int i=0;i<n;i++) {
            v[i]=in.readDouble();
            if(!Double.isFinite(v[i])) throw new IOException("Non-finite cached geometry");
        }
        return v;
    }
    static boolean restore(byte[] bytes,Scene scene,Budget budget) {
        if(bytes==null || bytes.length>LIMIT) return false;
        try(var hold=budget.tryReserve(6L*bytes.length)) {
            if(hold==null) return false;
            var in=new DataInputStream(new ByteArrayInputStream(bytes));
            if(in.readInt()!=VERSION) return false;
            var s=new Scene();
            int bones=count(in,5000);
            for(int i=0;i<bones;i++) {
                budget.check();
                String name=in.readUTF();
                int parent=in.readInt();
                if(parent< -1 || parent>=i) return false;
                s.bones.add(new Bone(name,name,parent,vector(in,3),vector(in,3)));
                if(in.readBoolean()) s.neverRender.set(i);
            }
            for(int n=count(in,5000);n>0;n--)
                s.locators.add(new Locator(in.readUTF(),count(in,bones-1),vector(in,3),vector(in,3)));
            int boxes=count(in,5000);
            if(bones==0 || boxes==0) return false;
            for(int i=0;i<boxes;i++) {
                budget.check();
                int bone=count(in,bones-1);
                var centre=vector(in,3); var half=vector(in,3); var matrix=vector(in,Affine.STRIDE);
                for(double x:half) if(x<0) return false;
                boolean glow=in.readBoolean();
                int level=in.readInt();
                boolean split=in.readBoolean();
                if(level< -1 || level>15) return false;
                if(level>=0) s.nativeLights.put(i,new NativeLight(level,split));
                var faces=new Face[6];
                for(int side=0;side<6;side++) {
                    int turn=in.readByte();
                    if(turn< -1 || turn>3) return false;
                    if(turn>=0) faces[side]=new Face(0,vector(in,4),turn);
                }
                s.boxes.add(new Box(bone,centre,half,matrix,faces,glow));
            }
            s.thinCubes=count(in,boxes);
            s.roundedAxes=count(in,15000);
            s.reflectedAxes=count(in,15000);
            for(int n=count(in,8192);n>0;n--) s.warnings.add(in.readUTF());
            if(in.read()!=-1) return false;
            scene.bones.addAll(s.bones);
            scene.neverRender.or(s.neverRender);
            scene.locators.addAll(s.locators);
            scene.boxes.addAll(s.boxes);
            scene.nativeLights.putAll(s.nativeLights);
            scene.thinCubes=s.thinCubes;
            scene.roundedAxes=s.roundedAxes;
            scene.reflectedAxes=s.reflectedAxes;
            scene.warnings.addAll(s.warnings);
            return true;
        } catch(IOException e) { return false; }
    }
}

package lab.modelcore.compiler;

import java.awt.image.BufferedImage;
import java.util.*;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.compiler.Scene.*;

/** Material-only variants share source geometry. Edits never change a source texture or its alpha. */
final class MaterialOverrides {
    private record Paint(int rgb,double mix,boolean multiply) {}
    private record Image(int source,Paint paint) {}
    private final Scene scene;
    private final Inputs inputs;
    private final Map<Image,Integer> images=new HashMap<>();

    MaterialOverrides(Scene scene,Inputs inputs) {
        this.scene=scene;
        this.inputs=inputs;
    }

    void apply(List<Object> rules) {
        require(!rules.isEmpty() && rules.size()<=128,"Expected 1..128 material_overrides");
        var index=new CubeSelectors(scene);
        var changed=new BitSet();
        for(int i=0;i<rules.size();i++) {
            Budget.poll();
            var row=obj(rules.get(i));
            String at="material_overrides["+i+"]";
            require(Set.of("targets","emission","color","multiply","mix").containsAll(row.keySet()),at+" unknown option");
            int emission=row.containsKey("emission")?integer(row.get("emission")):-1;
            require(!row.containsKey("emission") || emission>=0 && emission<=15,at+" emission must be 0..15");
            Paint paint=null;
            boolean multiply=row.containsKey("multiply");
            if(multiply || row.containsKey("color")) {
                String hex=str(row,multiply?"multiply":"color","");
                double amount=get(row,"mix",1);
                require(hex.matches("#[a-fA-F0-9]{6}") && amount>0 && amount<=1 &&
                    !(multiply && row.containsKey("color")),at+" needs one #RRGGBB and mix in (0,1]");
                paint=new Paint(Integer.parseInt(hex.substring(1),16),amount,multiply);
            } else require(emission>=0 && !row.containsKey("mix"),at+" missing emission or paint");
            var targets=rows(row,"targets");
            require(!targets.isEmpty() && targets.size()<=1024,at+" needs 1..1024 target cubes");
            for(var target:targets) {
                for(int n:index.resolve(target,at)) {
                    var before=scene.boxes.get(n);
                    var source=scene.elements.get(before);
                    require(!changed.get(n),at+" overlapping target "+target);
                    changed.set(n);
                    var faces=before.faces();
                    if(paint!=null) {
                        faces=faces.clone();
                        for(int k=0;k<faces.length;k++) if(faces[k]!=null) {
                            var face=faces[k];
                            var image=new Image(face.image(),paint);
                            int slot=images.computeIfAbsent(image,this::copy);
                            faces[k]=new Face(slot,face.uv(),face.turn());
                        }
                    }
                    if(emission>=0) {
                        var light=scene.nativeLights.get(n);
                        if(light!=null && light.split()) scene.nativeLights.put(n,new NativeLight(emission,true));
                        else if(emission>0 && emission<15) scene.nativeLights.put(n,new NativeLight(emission,false));
                        else scene.nativeLights.remove(n);
                    }
                    var next=new Box(before.bone(),before.centre(),before.half(),before.transform(),faces,
                        emission<0?before.glow():emission>0);
                    scene.boxes.set(n,next);
                    scene.elements.remove(before);
                    scene.elements.put(next,source);
                }
            }
        }
    }
    private int copy(Image edit) {
        require(scene.textures.size()<64,"Material variants exceed the 64 texture limit");
        var src=scene.textures.get(edit.source);
        var ray=paint(src.pixels(),edit.paint);
        var nativePixels=src.nativePixels()==src.pixels()?ray:paint(src.nativePixels(),edit.paint);
        int id=scene.textures.size();
        scene.textures.add(new Texture(ray,src.uScale(),src.vScale(),src.frames(),src.fps(),nativePixels,src.animation()));
        return id;
    }
    private BufferedImage paint(BufferedImage source,Paint paint) {
        int width=source.getWidth(),height=source.getHeight();
        inputs.reservePixels((long)width*height);
        var out=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
        for(int y=0;y<height;y++) {
            Budget.poll();
            for(int x=0;x<width;x++) {
                int old=source.getRGB(x,y),result=old&0xff000000;
                for(int k=0;k<24;k+=8) {
                    int src=old>>k&255;
                    double to=(paint.rgb>>k&255)*(paint.multiply?src/255.:1);
                    result|=(int)Math.round(src+(to-src)*paint.mix)<<k;
                }
                out.setRGB(x,y,result);
            }
        }
        return out;
    }
}

package lab.modelcore.compiler;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static lab.modelcore.compiler.Data.*;

class ProtocolTest {
    @TempDir Path dir;
    Budget budget=new Budget(Duration.ofSeconds(20),128L<<20);
    Map<String,Object> mesh,doc;
    @BeforeEach void fixture() throws Exception {
        var image=new BufferedImage(4,4,BufferedImage.TYPE_INT_ARGB);
        for(int i=0;i<4;i++) for(int j=0;j<4;j++) image.setRGB(i,j,0xff112233);
        ImageIO.write(image,"png",dir.resolve("a.png").toFile());
        mesh=map("uuid","part","type","mesh","origin",List.of(2,0,0),
            "vertices",map("a",List.of(0,0,0),"b",List.of(2,0,0),"c",List.of(2,2,0),"d",List.of(0,2,0)),
            "faces",map("face",map("vertices",List.of("a","b","c","d"),"texture",0,
                "uv",map("a",List.of(0,0),"b",List.of(4,0),"c",List.of(4,4),"d",List.of(0,4)))));
        doc=map("meta",map("format_version","5.0"),"textures",List.of(map("path","a.png")),
            "elements",List.of(mesh),"outliner",List.of(map("uuid","root","children",List.of("part"))));
    }
    Scene read(Map<String,Object> options) throws Exception {
        Path file=Files.writeString(dir.resolve("test.bbmodel"),json(doc));
        try(var inputs=new Inputs(dir,budget)) {
            return new ModelReader(inputs,file,options).load();
        }
    }
    static int texel(BufferedImage image,int x,int y) {
        int argb=image.getRGB(x,y);
        return Integer.reverseBytes(argb)>>>8;
    }
    static int word(BufferedImage image,int at) {
        return texel(image,at%image.getWidth(),2+at/image.getWidth());
    }
    private static double fitAxis(BufferedImage image,int at,int axis) {
        int high=(word(image,at)>>(8*axis))&255,low=(word(image,at+1)>>(8*axis))&255;
        return (high*256+low-32768)/512.;
    }
    private static Scene fitScene(int count) {
        var scene=new Scene();
        var image=new BufferedImage(1,1,BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0,0,0xffffffff);
        scene.textures.add(new Scene.Texture(image,1,1,1,0));
        var faces=new Scene.Face[6];
        Arrays.fill(faces,new Scene.Face(0,new double[]{0,0,1,1},0));
        var identity=Affine.rotation(new double[3],new double[3]);
        for(int i=0;i<count;i++) {
            String id="part"+i;
            scene.bones.add(new Scene.Bone(id,id,-1,new double[]{i==1?1000:1,2,3},new double[3]));
            scene.boxes.add(new Scene.Box(i,new double[]{8*i,0,0},new double[]{1,1,1},identity,faces,false));
        }
        return scene;
    }
    @Test void viewportFitCombinesOnlyTheSameBoneAndRetainsDistantPivots() {
        var scene=fitScene(2);
        var box=scene.boxes.getFirst();
        scene.boxes.add(new Scene.Box(0,new double[]{-4,0,0},box.half(),box.transform(),box.faces(),false));
        var options=map("component_selection",true,"menu_viewports",List.of(map("id","plain")));
        var product=new RayTile(scene,options,budget).compile("fit");
        var image=product.image();
        int base=texel(image,52,0);
        assertEquals(2,word(image,base));
        assertEquals(1,product.report().get("instances"));
        double[] centre=vec(product.report().get("centre"),3);
        double unit=num(product.report().get("unit"));
        for(int i=0;i<2;i++) {
            int at=base+1+8*i,ref=word(image,at+1),shift=ref>>8;
            assertEquals(((i+1)<<11)|(1<<i),word(image,at));
            assertEquals(0,ref&255);
            assertEquals(i==1,shift>0);
            double lo=((i==0?-5:7)-centre[0])*unit,hi=((i==0?1:9)-centre[0])*unit;
            assertTrue(fitAxis(image,at+2,0)<=lo && fitAxis(image,at+4,0)>=hi);
            assertEquals(lo,fitAxis(image,at+2,0),.01);
            assertEquals(hi,fitAxis(image,at+4,0),.01);
            for(int k=0;k<3;k++) {
                double pivot=scene.bones.get(i).pivot()[k];
                assertEquals((pivot-centre[k])*unit,Math.scalb(fitAxis(image,at+6,k),shift),Math.scalb(1./1024,shift));
            }
        }
    }
    @Test void viewportFitReusesAnimatedInstanceAndItsHiddenWindows() {
        var scene=fitScene(2);
        var track=map("position",map("0",List.of(0,0,0),"1",List.of(4,0,0)));
        Animation.gecko(scene,map("animations",map("idle",map("animation_length",1,"bones",map("part1",track)))),map());
        Animation.visibility(scene,map("visibility",map("idle",map("part1",map("0",true,"0.5",false,"0.75",true)))));
        var options=map("menu_viewports",List.of(map("id","plain")));
        var image=new RayTile(scene,options,budget).compile("fit").image();
        int base=texel(image,52,0),clip=texel(image,8,0),dir=word(image,clip+2);
        assertEquals(2,word(image,base));
        assertEquals(0,word(image,base+9)); // selection is optional
        assertEquals(0,word(image,base+2)&255);
        int instance=word(image,base+10)&255;
        assertEquals(1,instance);
        int windows=word(image,clip+1)&65535;
        int info=dir+3+instance*2;
        assertEquals(1,word(image,info)>>12);
        assertEquals(15,word(image,info+6*(windows/2))>>12);
        assertEquals(1,word(image,info+6*(windows*3/4))>>12);
    }
    @Test void viewportFitLimitDoesNotAffectOrdinaryRayTiles() {
        var scene=fitScene(257);
        assertEquals(0,texel(new RayTile(scene,map(),budget).compile("large").image(),52,0));
        var options=map("menu_viewports",List.of(map("id","plain")));
        var error=assertThrows(IllegalArgumentException.class,()->new RayTile(scene,options,budget).compile("large"));
        assertTrue(error.getMessage().contains("256 geometry bones"));
    }
    @Test void missingTextureDiagnosticsKeepDirectionsPerCube() throws Exception {
        var front=map("texture",0,"uv",List.of(0,0,1,1));
        var first=map("east",map(),"up",map(),"north",front,
            "south",map("texture",null),"down",map("enabled",false));
        var second=map("west",map(),"north",front);
        doc.put("elements",List.of(
            map("uuid","part","name","strap","from",List.of(0,0,0),"to",List.of(1,1,1),"faces",first),
            map("uuid","other","name","strap","from",List.of(1,0,0),"to",List.of(2,1,1),"faces",second)));
        doc.put("outliner",List.of("part","other"));
        var scene=read(map());
        assertEquals(List.of("Missing cube face texture on strap (east, up)",
            "Missing cube face texture on strap (west)"),scene.warnings);
        assertEquals(2,scene.boxes.size());
        for(var box:scene.boxes) {
            assertNotNull(box.faces()[Scene.SIDES.indexOf("north")]);
            assertEquals(1,Arrays.stream(box.faces()).filter(Objects::nonNull).count());
        }
    }
    @Test void constantAndSubTexelUvsStayInsideTheirSourcePixel() throws Exception {
        var image=ImageIO.read(dir.resolve("a.png").toFile());
        image.setRGB(2,2,0xff3498de);
        image.setRGB(3,3,0x80112233);
        ImageIO.write(image,"png",dir.resolve("a.png").toFile());
        var faces=map("east",map("texture",0,"uv",List.of(0,0,1,1)),
            "west",map("texture",0,"uv",List.of(2,2,2,2)),
            "up",map("texture",0,"uv",List.of(2.99,2.98,2.98,2.99)));
        doc.put("elements",List.of(map("uuid","part","from",List.of(0,0,0),"to",List.of(4,4,4),"faces",faces)));
        doc.put("resolution",map("width",4,"height",4));
        for(boolean sliver:new boolean[]{true,false}) {
            if(!sliver) faces.remove("up");
            var tile=new RayTile(read(map()),map(),budget).compile("sample").image();
            int header=texel(tile,3,0),row=header&65535,shift=header>>>16;
            int at=texel(tile,5,0);
            for(int i=3;i<=(sliver?6:4);i++) {
                int uv=word(tile,at+i);
                int u=((uv&255)|((uv>>8)&3840))>>shift,v=(((uv>>8)&255)|((uv>>12)&3840))>>shift;
                assertEquals(2,u);
                assertEquals(2,v);
                assertTrue(row+v<tile.getHeight()-1);
                assertEquals(0xff3498de,tile.getRGB(u,row+v));
            }
        }
    }
    @Test void onlyCompleteOpaqueBoxesSkipFaceLookups() throws Exception {
        var faces=map();
        for(String side:Scene.SIDES) faces.put(side,map("texture",0,"uv",List.of(0,0,4,4)));
        doc.put("resolution",map("width",4,"height",4));
        doc.put("elements",List.of(map("uuid","part","from",List.of(0,0,0),"to",List.of(4,4,4),"faces",faces)));
        var image=ImageIO.read(dir.resolve("a.png").toFile());
        for(int alpha:new int[]{255,0,200,255}) {
            image.setRGB(0,0,alpha<<24);
            ImageIO.write(image,"png",dir.resolve("a.png").toFile());
            var tile=new RayTile(read(map()),map(),budget).compile("faces").image();
            assertEquals(alpha==255 && faces.size()==6,(word(tile,4)&(1<<20))!=0);
            if(alpha==200) faces.remove("down");
        }
    }
    @Test void triangleUvAtBottomAndSliverOnRightNeverReadTheNextIsland() throws Exception {
        var uv=sub(sub(sub(mesh,"faces"),"face"),"uv");
        // Both triangles span a sliver in U, regardless of the chosen diagonal.
        for(String corner:List.of("a","b","c","d"))
            uv.put(corner,List.of(corner.equals("b") || corner.equals("d")?3.98:3.99,4));
        doc.put("resolution",map("width",4,"height",4));
        var tile=new RayTile(read(map()),map(),budget).compile("edge").image();
        int header=texel(tile,3,0),row=header&65535,scale=1<<(header>>>16);
        assertEquals(0xff112233,tile.getRGB(0,row));
        for(int i:new int[]{0,7}) {
            int ref=word(tile,i+4);
            assertEquals(0,ref&(1<<20));
            int at=texel(tile,5,0)+(ref&262143);
            for(int k=1;k<=3;k++) assertEquals(Tape.rgb(scale-1,scale/2,0),word(tile,at+k));
        }
    }
    @Test void aliasedOpaqueMaterialsAndFlipbooksPreserveV5Flags() throws Exception {
        var faces=map();
        for(String side:Scene.SIDES) faces.put(side,map("texture",0,"uv",List.of(0,0,4,2)));
        doc.put("resolution",map("width",4,"height",4));
        doc.put("elements",List.of(
            map("uuid","a","from",List.of(0,0,0),"to",List.of(2,2,2),"faces",faces),
            map("uuid","b","from",List.of(4,0,0),"to",List.of(6,2,2),"faces",faces)));
        doc.put("outliner",List.of("a","b"));
        for(boolean animated:new boolean[]{false,true}) {
            if(animated) Files.writeString(dir.resolve("a.png.mcmeta"),json(map("animation",map("height",2))));
            var scene=read(map());
            assertEquals(animated?2:1,scene.textures.getFirst().frames());
            var tile=new RayTile(scene,map(),budget).compile("shared").image();
            int ref=word(tile,4);
            assertEquals(ref,word(tile,9));
            assertEquals(!animated,(ref&(1<<20))!=0);
            int header=word(tile,texel(tile,5,0)+(ref&262143));
            assertEquals(animated?1:0,(header>>19)&3);
        }
    }
    @Test void triangles() throws Exception {
        var scene=read(map());
        assertEquals(2,scene.triangles.size());
        var tile=new RayTile(scene,map(),budget).compile("quad").image();
        assertEquals(14,texel(tile,6,0));
        for(int i:new int[]{0,7}) {
            assertEquals(2,(word(tile,i+4)>>18)&3);
            int at=texel(tile,5,0)+(word(tile,i+4)&262143);
            assertNotEquals(word(tile,at+1),word(tile,at+2));
        }
        var mesh=new RayTile(scene,map("backend","mesh"),budget).compile("quad");
        var elements=rows(mesh.model(),"elements");
        assertEquals(2,elements.size());
        var image=mesh.image();
        var uv=rows(sub(sub(obj(elements.getFirst()),"faces"),"south"),"uv");
        int x=(int)(num(uv.get(0))*image.getWidth()/16),y=(int)(num(uv.get(1))*image.getHeight()/16);
        assertEquals(0xd3a5,texel(image,x,y)>>8);
        assertEquals(0xd3b507,texel(image,x+2,y));
        assertEquals(0xff8080,texel(image,x+1,y+3));
        for(int row=4;row<=5;row++) assertEquals(texel(image,x,y+row),texel(image,x+2,y+row));
        assertThrows(IllegalArgumentException.class,()->NativeModel.compile("quad",scene,map(),budget));
    }
    @Test void curvedMeshKeepsEveryTriangle() throws Exception {
        var vertices=new LinkedHashMap<String,Object>();
        var faces=new LinkedHashMap<String,Object>();
        int n=24;
        for(int y=0;y<=n;y++) for(int x=0;x<=n;x++) {
            int i=y*(n+1)+x;
            String a="v"+i,b="v"+(i+1),c="v"+(i+n+2),d="v"+(i+n+1);
            vertices.put(a,List.of(x,y,Math.sin(x*.4)*Math.cos(y*.3)));
            if(x<n && y<n) faces.put("f"+i,map("vertices",List.of(a,b,c,d),"texture",0,
                "uv",map(a,List.of(0,0),b,List.of(4,0),c,List.of(4,4),d,List.of(0,4))));
        }
        mesh.put("vertices",vertices);
        mesh.put("faces",faces);
        var scene=read(map());
        int count=2*n*n;
        assertEquals(count,scene.triangles.size());
        var product=new RayTile(scene,map(),budget).compile("surface");
        assertEquals(count,integer(product.report().get("primitives")));
        var tile=product.image();
        assertEquals(7*count,texel(tile,6,0));
        for(int i=0;i<count;i++) assertEquals(2,(word(tile,7*i+4)>>18)&3);
        assertEquals(0,budget.reserved());
    }
    @Test void uniformKeysCanUseTheNextWindowBoundaryWithoutDroppingKeys() throws Exception {
        var position=new LinkedHashMap<String,Object>();
        for(int i=0;i<=9;i++) position.put(Double.toString(i/24.),List.of(i%2,0,0));
        var clip=map("animation_length",9/24.,"bones",map("root",map("position",position)));
        Files.writeString(dir.resolve("test.animation.json"),json(map("animations",map("move",clip))));
        var options=map("animations","all");
        var product=new RayTile(read(options),options,budget).compile("uniform");
        var image=product.image();
        assertEquals(3,word(image,texel(image,8,0)+1)&65535);
        assertTrue(get(sub(product.report(),"pose"),"max_error",1)<=.05);
    }

    @Test void longDuplicateClipsShareExactEndpoints() throws Exception {
        var position=map("0",List.of(0,0,0),"120",List.of(8,0,0));
        var clip=map("animation_length",120,"bones",map("root",map("position",position)));
        Files.writeString(dir.resolve("test.animation.json"),json(map("animations",map("idle",clip,"copy",clip))));
        var options=map("animations","all");
        var result=new RayTile(read(options),options,budget).compile("long");
        var tile=result.image();
        int table=texel(tile,8,0),windows=word(tile,table+1)&65535;
        assertEquals(240,windows);
        assertEquals(windows,word(tile,table+9)&65535);
        int dir=word(tile,table+2),copy=word(tile,table+10);
        for(int w=0;w<windows;w++) {
            int entry=dir+4*w+2;
            assertEquals(0x1001,word(tile,entry+1)); // rigid, one linear interval
            assertEquals(word(tile,dir+2)+4*w,word(tile,entry));
            assertEquals(word(tile,entry),word(tile,copy+4*w+2));
            assertEquals(word(tile,entry+1),word(tile,copy+4*w+3));
        }
        var pose=sub(result.report(),"pose");
        assertEquals(windows+1,integer(pose.get("samples")));
        assertTrue(get(pose,"max_error",1)<=.05);
        assertEquals(0,budget.reserved());
    }
    @Test void armatureReferences() throws Exception {
        var bone=map("uuid","joint","type","armature_bone","origin",List.of(1,0,0),
            "vertex_weights",map("part:a",1,"part:b",1,"part:c",1,"part:d",1));
        doc.put("elements",List.of(mesh,map("uuid","rig","type","armature"),bone));
        doc.put("outliner",List.of(map("uuid","rig","children",List.of(
            map("uuid","joint","children",List.of()),"part"))));
        Scene scene=read(map());
        assertEquals(1,scene.triangles.getFirst().bone());
        assertArrayEquals(new double[]{2,0,0},Geometry.rest(scene).getFirst().vertices[0],1e-9);
        bone.put("vertex_weights",map("part:a",1));
        assertThrows(IllegalArgumentException.class,()->read(map()));
    }
    @Test void timingAndDependencies() throws Exception {
        Files.writeString(dir.resolve("a.png.mcmeta"),json(map("animation",map("height",2,
            "frames",List.of(1,map("index",0,"time",2))))));
        var options=map("texture_clock",map("mode","hold","speed",1.25,"start",.5));
        var scene=read(options);
        var image=new RayTile(scene,options,budget).compile("flip").image();
        assertEquals(3,texel(image,26,0)&255);
        assertEquals(20000,texel(image,48,0));
        assertEquals(32768,texel(image,47,0));
        assertEquals(0x0a8200,texel(image,31,0));
        Files.writeString(dir.resolve("a.png.mcmeta"),json(map("animation",map("height",2,"interpolate",true))));
        assertThrows(IllegalArgumentException.class,()->read(options));
    }
    @Test void stepsVisibilityAndGecko() throws Exception {
        var position=map("0",map("vector",List.of(0,0,0),"lerp_mode","step"),
            "0.375",List.of(2,0,0),"1",map("vector",List.of(4,0,0),"easing","easeInQuad"));
        var clip=map("loop","hold","animation_length",1,"bones",map("root",map("position",position)));
        Files.writeString(dir.resolve("test.animation.json"),json(map("animations",map("idle",clip))));
        var options=map("visibility",map("idle",map("root",map("0",true,"0.5",false,"0.75",true))));
        var scene=read(options);
        var pose=new Animation.Pose(scene);
        var animation=Animation.select(scene,options).getFirst();
        animation.pose(scene,.374999,pose); assertEquals(0,pose.matrix[3],1e-9);
        animation.pose(scene,.375,pose); assertEquals(-2,pose.matrix[3],1e-9);
        animation.pose(scene,.6875,pose); assertEquals(-2.5,pose.matrix[3],1e-9);
        assertFalse(pose.shown[0]);
        var image=new RayTile(scene,options,budget).compile("step").image();
        int clipAt=texel(image,8,0),dir=word(image,clipAt+2);
        assertEquals(8,word(image,clipAt+1)&65535);
        assertEquals(15,word(image,dir+4*4+3)>>12);
        assertEquals(0,word(image,dir+4*2+3)&4095);
    }
    @Test void decimalStepUsesExactInteriorHoldNodes() throws Exception {
        var position=map("0",List.of(0,0,0),"0.4167",map("pre",List.of(0,0,0),"post",List.of(3,0,0)));
        var clip=map("animation_length",1,"bones",map("root",map("position",position)));
        Files.writeString(dir.resolve("test.animation.json"),json(map("animations",map("idle",clip))));
        var scene=read(map());
        var product=new RayTile(scene,map(),budget).compile("decimal");
        var image=product.image();
        int table=texel(image,8,0),dir=word(image,table+2),windows=word(image,table+1)&65535;
        int window=4167*windows/10000;
        int entry=dir+window*4+2,count=word(image,entry+1)&4095;
        assertTrue(count>0);
        assertEquals(0,4167L*windows*count%10000);
        int change=(int)(4167L*windows*count/10000)-window*count;
        assertTrue(change>0 && change<count);
        assertNotEquals(0,word(image,word(image,entry)+4*change-1)&(1<<23));
        assertThrows(IllegalArgumentException.class,()->new RayTile(scene,map("sample_budget",30),budget));
    }
    @Test void staticBindDoesNotAdvertiseAnimatedContent() throws Exception {
        var options=map("animation","static");
        var caps=sub(new RayTile(read(options),options,budget).compile("still").report(),"capabilities");
        assertEquals(false,caps.get("animated"));
        assertEquals(true,caps.get("supports_animation"));
    }

    @Test void bezierExtremumAndMixedLayers() throws Exception {
        var key0=map("channel","position","time",0,"interpolation","bezier","data_points",List.of(0),
            "bezier_right_time",List.of(.1,.1,.1),"bezier_right_value",List.of(0,2,0));
        var key1=map("channel","position","time",1,"interpolation","bezier","data_points",List.of(0),
            "bezier_left_time",List.of(-.3,-.3,-.3),"bezier_left_value",List.of(0,2,0));
        doc.put("animations",List.of(map("name","curve","length",1,
            "animators",map("root",map("keyframes",List.of(key0,key1)))),
            map("name","wave","length",1,"animators",map("root",map("keyframes",List.of(
                map("channel","rotation","time",0,"data_points",List.of(map("z","3*math.sin(q.anim_time*3600)")))))))));
        var options=map("animation","curve","blend",List.of(map("animation","wave","weight",.5)));
        Scene scene=read(options);
        var clip=Animation.select(scene,options).getFirst();
        assertTrue(clip.needsDenseProbes());
        assertTrue(Arrays.stream(clip.knots()).anyMatch(t->Math.abs(t-.425)<1e-9));
        var pose=new Animation.Pose(scene);
        clip.pose(scene,.425,pose);
        assertEquals(1.5,pose.matrix[7],1e-8);
        var report=new RayTile(scene,options,budget).compile("mixed").report();
        assertTrue(get(sub(report,"pose"),"max_error",1)<=.05);
        assertEquals(0,budget.reserved());
    }
    @Test void aliasedExpressionCannotBecomeStatic() throws Exception {
        var wave=List.of(0,"math.sin(q.anim_time*276480)",0);
        var clip=map("animation_length",1,"bones",map("root",map("position",wave)));
        Files.writeString(dir.resolve("test.animation.json"),json(map("animations",map("idle",clip))));
        var scene=read(map());
        try {
            var result=new RayTile(scene,map(),budget).compile("alias");
            assertTrue(get(sub(result.report(),"pose"),"samples",0)>1);
        } catch(IllegalArgumentException failed) {
            assertTrue(failed.getMessage().contains("Cannot represent bone"),failed.getMessage());
        }
        assertEquals(0,budget.reserved());
    }
    @Test void roundingCannotCollapseAThinReflectedNode() throws Exception {
        var clip=map("animation_length",1,"bones",map("root",map("scale",List.of(1,-.000035,1))));
        Files.writeString(dir.resolve("test.animation.json"),json(map("animations",map("idle",clip))));
        var product=new RayTile(read(map()),map(),budget).compile("thin");
        var image=product.image();
        int dir=word(image,texel(image,8,0)+2);
        assertEquals(2,word(image,dir+3)>>12);
        int row=word(image,dir+2)+4;
        int yy=(word(image,row)&0xff00)|((word(image,row+1)>>8)&255);
        assertEquals(32767,yy);
        assertTrue(get(sub(product.report(),"pose"),"max_error",1)<=.05);
    }
    @Test void reflectedAndSingularAffinePoses() throws Exception {
        var clip=map("animation_length",1,"bones",map("root",map("scale",
            map("0",List.of(-1,1,1),"0.5",List.of(0,1,1),"1",List.of(1,1,1)))));
        Files.writeString(dir.resolve("test.animation.json"),json(map("animations",map("idle",clip))));
        var scene=read(map());
        var motion=Animation.select(scene,map()).getFirst();
        var pose=new Animation.Pose(scene);
        motion.pose(scene,0,pose);
        assertEquals(-1,TrackEncoder.det(pose.matrix,0),1e-9);
        motion.pose(scene,.5,pose);
        assertEquals(0,TrackEncoder.det(pose.matrix,0),1e-9);
        var result=new RayTile(scene,map(),budget).compile("reflected");
        assertTrue(get(sub(result.report(),"pose"),"max_error",1)<=.05);
    }
    @Test void attachmentAndClock() throws Exception {
        Files.writeString(dir.resolve("child.bbmodel"),json(doc));
        var options=map("attach",List.of(map("to","root","file","child.bbmodel","scale",2,
            "position",List.of(3,0,0),"rotation",List.of(0,0,90))));
        Scene scene=read(options);
        assertEquals(4,scene.triangles.size());
        assertEquals(2,scene.textures.size());
        var part=Geometry.rest(scene).get(2);
        assertArrayEquals(new double[]{3,4,0},part.vertices[0],1e-9);
        new RayTile(scene,options,budget).compile("mounted");
        assertEquals(3,Molang.compile("q.anim_time >= 0.5 && !false ? math.round(2.7) : 0",map()).at(.5));
        assertThrows(IllegalArgumentException.class,()->Molang.compile("q.unknown",map()));
    }
    @Test void globalAndQuaternion() throws Exception {
        var child=map("uuid","joint","children",List.of("part"));
        doc.put("outliner",List.of(map("uuid","root","rotation",List.of(0,0,90),"children",List.of(child))));
        var animator=map("rotation_global",true,"quaternion_interpolation",true,"keyframes",List.of(
            map("time",0,"channel","rotation","data_points",List.of(map("z",170))),
            map("time",1,"channel","rotation","data_points",List.of(map("z",-170)))));
        doc.put("animations",List.of(map("name","idle","length",1,"animators",map("joint",animator))));
        var scene=read(map());
        var pose=new Animation.Pose(scene);
        Animation.select(scene,map()).getFirst().pose(scene,.5,pose);
        assertEquals(-1,pose.matrix[12],1e-8);
        new RayTile(scene,map(),budget).compile("joint");
    }
    @Test void wardrobeLayout() throws Exception {
        var cube=map("uuid","part","type","cube","from",List.of(1,2,3),"to",List.of(3,6,9),
            "faces",map("north",map("texture",0,"uv",List.of(0,0,4,4))));
        doc.put("elements",List.of(cube));
        Files.writeString(dir.resolve("test.bbmodel"),json(doc));
        var image=Wardrobe.compile(dir,"test.bbmodel",map("version",1,"attach","head"),budget).image();
        assertEquals(0xff5dce9a,image.getRGB(0,0));
        assertEquals(0xffd3267b,image.getRGB(1,0));
        int at=16+18+28;
        assertEquals(0xff84888c,image.getRGB(at,0));
        assertEquals(0xff000000,image.getRGB(at+1,0));
        assertEquals(0xff828486,image.getRGB(at+2,0));
        assertEquals(0xff808080,image.getRGB(at+4,0));
        assertEquals(0xfffe0000,image.getRGB(at+6,0));
        assertEquals(0,image.getRGB(at+7,0));
    }
    @Test void molangBindings() {
        var shared=new HashMap<String,Molang.Binding>();
        var expr=Molang.compile("t.x=q.anim_time; v.y=t.x*2; return math.ease_in_quad(1,5,v.y);",map(),shared);
        assertEquals(2,expr.at(.25));
        assertEquals(.5,Molang.compile("variable.y",map(),shared).at(.25));
        assertThrows(IllegalArgumentException.class,()->Molang.compile("temp.x",map(),shared));
        assertThrows(IllegalArgumentException.class,()->Molang.compile("t.x=1;"+"t.x=t.x+t.x;".repeat(12)+"t.x",map()));
    }
    @Test void allocationGuard() throws Exception {
        var file=dir.resolve("a.png");
        var bytes=Files.readAllBytes(file);
        java.nio.ByteBuffer.wrap(bytes).putInt(16,1000000);
        Files.write(file,bytes);
        assertThrows(IllegalArgumentException.class,()->read(map()));
        var tape=new Tape();
        tape.alloc(4);
        assertThrows(IllegalArgumentException.class,()->tape.alloc(Integer.MAX_VALUE));
    }
}

package lab.modelcore.compiler;

import java.awt.image.*;
import java.util.*;
import static lab.modelcore.compiler.Data.*;
import static lab.modelcore.compiler.Geometry.*;
import static lab.modelcore.compiler.Tape.*;

/** Protocol v5. One tape for fixed-point data, plus an RGBA image containing the final artwork. */
public final class RayTile {
    private final Tape tape=new Tape();
    private final Scene scene;
    private final Map<String,Object> options;
    private final String backend;
    private final List<Geometry> geometry;
    private final MotionTable motion;
    private final VisualComponents visual;
    private final Artwork art;
    private final int[] head=new int[64];
    private final List<Object> componentNodes=new ArrayList<>();
    private final int lighting;
    private int depth,stride,uvShift,width,height,artY,meshStart,faceCount;
    private final double[] bounds=empty();
    private record FitBox(int instance,double[] range) {}
    public RayTile(Scene scene,Map<String,Object> options,Budget budget) {
        this.scene=scene; this.options=options;
        backend=str(options,"backend","ray");
        require(List.of("ray","mesh","native").contains(backend),"Unknown backend "+backend);
        if(backend.equals("ray")) require(scene.textures.stream().noneMatch(t->!t.animation().isEmpty() && t.fps()==0),
            "Load animated sprites with Ray options before compiling a Ray tile");
        if(backend.equals("native")) {
            NativeModel.validate(scene,options);
            require(scene.textures.stream().noneMatch(t->!t.animation().isEmpty()),
                "Native animated sprites require NativeModel.compile");
        }
        lighting=List.of("directional","ambient","emissive").indexOf(str(options,"lighting","directional").replace("flat","directional"));
        require(lighting>=0,"Invalid lighting");
        if(backend.equals("mesh")) require(!flag(sub(options,"world"),"stretch",false),"Mesh cannot stretch");
        long records=scene.triangles.size()+6L*scene.boxes.size();
        budget.check((8L<<20)+records*(backend.equals("mesh")?4000:480));
        if(backend.equals("ray")) warnSlabs(scene);
        geometry=rest(scene,backend.equals("ray")); motion=new MotionTable(scene,geometry,options,budget);
        require(!options.containsKey("visual_components") || backend.equals("ray") && flag(options,"component_selection",false),
            "visual_components requires a Ray model with component_selection");
        visual=new VisualComponents(scene,geometry,sub(options,"visual_components"));
        if(!backend.equals("ray")) require(motion.clips.stream().allMatch(a->a.length==0)
            && motion.groups.stream().allMatch(g->g.bone<0),"Static backend requires a static bind pose");
        art=new Artwork(scene,backend.equals("native")?2:0);
    }
    private void buildGeometry() {
        int first=0;
        stride=geometry.stream().anyMatch(g->g.triangle() || turned(g))?7:5;
        head[4]=tape.alloc(geometry.size()*stride);
        head[6]=tape.size;
        var ordered=new ArrayList<Geometry>();
        // Only a viewport-enabled tile pays for the extra bounds or pivot transforms.
        var fit=backend.equals("ray") && !rows(options,"menu_viewports").isEmpty()
            ?new LinkedHashMap<Integer,FitBox>():null;
        int[] roots=new int[motion.groups.size()];
        int index=0;
        for(var group:motion.groups) {
            motion.budget.check();
            int instance=index;
            double[][] snapped=snap(group);
            double[][] boxes=new double[group.parts.size()][6];
            for(int j=0;j<boxes.length;j++) {
                var g=group.parts.get(j);
                // Match the reference's quantization margin. Include the minimum encoded
                // thickness of rotated faces before projecting the padded box onto each axis.
                double pad=.006;
                if(!g.triangle() && snapped[j]==null)
                    pad+=.0002*motion.unit*Math.sqrt(g.half[0]*g.half[0]+g.half[1]*g.half[1]+g.half[2]*g.half[2]);
                for(int k=0;k<3;k++) {
                    double lo=(g.bounds[k]-group.origin[k])*motion.unit;
                    double hi=(g.bounds[k+3]-group.origin[k])*motion.unit;
                    if(snapped[j]!=null) { lo=snapped[j][k]; hi=snapped[j][k+3]; }
                    else if(!g.triangle()) for(int r=0;r<3;r++) {
                        double extra=Math.abs(g.axes[4*k+r])*Math.max(0,.012-motion.unit*g.half[r]);
                        lo-=extra; hi+=extra;
                    }
                    boxes[j][k]=lo-pad;
                    boxes[j][k+3]=hi+pad;
                }
                union(group.local,boxes[j]);
                if(fit!=null) {
                    var entry=fit.computeIfAbsent(visual.owner(g),k->new FitBox(instance,empty()));
                    require(fit.size()<=256,"menu_viewports supports up to 256 geometry bones");
                    union(entry.range(),boxes[j]);
                }
            }
            for(int k=0;k<3;k++) {
                group.local[k]=Math.floor(group.local[k]*512)/512;
                group.local[k+3]=Math.ceil(group.local[k+3]*512)/512;
            }
            int topDepth=32-Integer.numberOfLeadingZeros(motion.groups.size()-1);
            var tree=new Index(tape,head[6],boxes,false,Math.min(18,28-topDepth));
            int root=tree.build(group.local,first);
            depth=Math.max(depth,tree.depth);
            roots[index++]=root;
            for(int j:tree.order) {
                Geometry g=group.parts.get(j);
                ordered.add(g);
                int at=stride*first++;
                if(g.triangle()) {
                    double[][] p=new double[3][3];
                    for(int a=0;a<3;a++) for(int b=0;b<3;b++)
                        p[a][b]=Math.rint((g.vertices[a][b]-group.origin[b])*motion.unit*256)/256;
                    vector(tape.data,at,p[0][0],p[0][1],p[0][2],512);
                    for(int a=1;a<=2;a++) vector(tape.data,at+(a==1?2:5),
                        p[a][0]-p[0][0],p[a][1]-p[0][1],p[a][2]-p[0][2],256);
                    require(normal(p,null)>0,"Triangle collapses on v5 fixed-point grid");
                    tape.data[at+4]=2<<18;
                    faceCount++;
                    continue;
                }
                if(snapped[j]!=null) {
                    double[] a=snapped[j];
                    vector(tape.data,at,a[0]+a[3],a[1]+a[4],a[2]+a[5],256);
                    vector(tape.data,at+2,a[3]-a[0],a[4]-a[1],a[5]-a[2],256);
                    for(var f:g.faces) if(f!=null) faceCount++;
                    continue;
                }
                vector(tape.data,at,(g.centre[0]-group.origin[0])*motion.unit,(g.centre[1]-group.origin[1])*motion.unit,
                    (g.centre[2]-group.origin[2])*motion.unit,512);
                vector(tape.data,at+2,Math.max(.012,g.half[0]*motion.unit),Math.max(.012,g.half[1]*motion.unit),
                    Math.max(.012,g.half[2]*motion.unit),512);
                if(turned(g)) {
                    tape.data[at+4]=1<<18;
                    tape.quaternion(at+5,g.axes);
                }
                for(var f:g.box.faces()) if(f!=null) faceCount++;
            }
        }
        head[7]=tape.alloc(roots.length*6);
        for(int i=0;i<roots.length;i++) {
            int at=head[7]+6*i;
            tape.bounds(at,motion.groups.get(i).local);
            tape.data[at+4]=roots[i];
        }
        // Preserve source identity through material deduplication and BVH reordering.
        int[] masks=null;
        if(backend.equals("ray") && flag(options,"component_selection",false)) {
            var keys=ModelPose.nodes(scene);
            var dense=new TreeSet<Integer>();
            for(var part:ordered) dense.add(visual.owner(part));
            require(dense.size()<=2047,"component_selection supports up to 2047 geometry bones");
            masks=new int[visual.size()];
            int serial=0;
            for(int i:dense) masks[i]=(++serial)<<11;
            var sets=rows(options,"component_groups");
            require(sets.size()<=11,"component_groups supports 11 disjoint groups");
            int bit=1;
            if(sets.isEmpty()) {
                for(int i:dense) {
                    masks[i]|=bit;
                    if(bit<1024) bit<<=1;
                }
            } else {
                var cuts=new HashMap<Integer,Integer>();
                for(Object group:sets) {
                    for(Object name:list(group)) {
                        int idx=visual.resolve(String.valueOf(name));
                        require(cuts.put(idx,bit)==null,"Duplicate component root "+name);
                    }
                    bit<<=1;
                }
                for(int i:dense) {
                    int j=i;
                    while(j>=0 && !cuts.containsKey(j)) j=visual.parent(j);
                    require(j>=0,"Missing component group for "+(visual.visual(i)?visual.leaf(i).key():keys.get(i)));
                    masks[i]|=cuts.get(j);
                }
            }
            for(int i=0;i<scene.bones.size();i++) {
                var bone=scene.bones.get(i);
                componentNodes.add(List.of(keys.get(i),bone.id(),bone.name(),bone.parent(),masks[i]));
            }
            for(int i=scene.bones.size();i<visual.size();i++) {
                var node=visual.leaf(i);
                componentNodes.add(List.of("visual:"+node.key().substring(1),node.key(),node.key(),node.parent(),masks[i]));
            }
            // Header 51 references a primitive table. Low 11 bits name a partition,
            // the next 11 bits identify one individual geometry bone.
            head[51]=tape.alloc(ordered.size());
            for(int i=0;i<ordered.size();i++) tape.data[head[51]+i]=masks[visual.owner(ordered.get(i))];
        }
        if(fit!=null) writeFitBoxes(fit,masks);
        head[5]=tape.size;
        var seen=new HashMap<List<Object>,Integer>();
        for(int i=0;i<ordered.size();i++) {
            Budget.poll();
            var g=ordered.get(i);
            var key=new ArrayList<Object>();
            key.add(g.glow);
            int size=1;
            for(var f:g.faces) {
                if(f==null) { key.add(null); continue; }
                size+=f.uv().length/2;
                key.add(art.canonical[f.image()]); key.add(f.turn());
                for(double v:f.uv()) key.add(v);
            }
            Integer at=seen.get(key);
            if(at==null) {
                at=tape.alloc(size);
                seen.put(key,at); materialOrder.put(at,g);
            }
            require(at-head[5]<262144,"Face table exceeds 18 bits");
            tape.data[stride*i+4]|=at-head[5];
        }
    }
    // Header 52 points to a count and eight texels per geometry bone. Keep a
    // motion instance's rows together so each vertex evaluates its pose once.
    private void writeFitBoxes(Map<Integer,FitBox> boxes,int[] masks) {
        var rest=new Animation.Pose(scene);
        Animation.bind().pose(scene,0,rest);
        int at=head[52]=tape.alloc(1+8*boxes.size());
        tape.data[at++]=boxes.size();
        double[] point=new double[3];
        for(var entry:boxes.entrySet()) {
            int owner=entry.getKey();
            int bone=visual.visual(owner)?visual.parent(owner):owner;
            var box=entry.getValue();
            var origin=motion.groups.get(box.instance()).origin;
            var pivot=scene.bones.get(bone).pivot();
            int shift=0;
            for(int axis=0;axis<3;axis++) {
                var range=box.range();
                range[axis]=Math.floor(range[axis]*512)/512;
                range[axis+3]=Math.ceil(range[axis+3]*512)/512;
                point[axis]=visual.visual(owner)?.5*(range[axis]+range[axis+3]):
                    (Affine.dot(rest.matrix,12*bone+4*axis,pivot)-origin[axis])*motion.unit;
                // A pivot can lie well outside the geometry's fixed-point range.
                while(Math.abs(point[axis])>=63.99*Math.scalb(1.,shift))
                    require(++shift<=31,"menu_viewports pivot outside encodable range");
            }
            tape.data[at]=masks==null?0:masks[owner];
            tape.data[at+1]=box.instance()|shift<<8;
            tape.bounds(at+2,box.range());
            vector(tape.data,at+6,point[0],point[1],point[2],Math.scalb(512.,-shift));
            at+=8;
        }
    }
    // Snap planes together, then separate overlapping coplanar surfaces in author order.
    // Two 1/512 steps exceed LAB_TIE, so BVH leaf ordering cannot change the winner.
    private double[][] snap(MotionTable.Group group) {
        double[][] boxes=new double[group.parts.size()][];
        var ids=new ArrayList<Integer>();
        for(int i=0;i<boxes.length;i++) {
            var g=group.parts.get(i);
            if(g.triangle() || turned(g)) continue;
            double[] b=boxes[i]=new double[6];
            for(int j=0;j<3;j++) {
                double x=(g.centre[j]-group.origin[j])*motion.unit,h=Math.max(.012,g.half[j]*motion.unit);
                b[j]=Math.rint((x-h)*256)/256;
                b[j+3]=Math.max(b[j]+6./256,Math.rint((x+h)*256)/256);
            }
            ids.add(i);
        }
        double[][] original=boxes.clone();
        for(int i:ids) original[i]=boxes[i].clone();
        for(int side=0;side<6;side++) {
            int axis=side/2,u=(axis+1)%3,v=(axis+2)%3,sign=1-2*(side%2),p=axis+(sign>0?3:0);
            var order=new ArrayList<Integer>();
            for(int i:ids) if(group.parts.get(i).faces[side]!=null) order.add(i);
            order.sort(Comparator.comparingDouble(i->original[i][p]*sign));
            for(int j=1;j<order.size();j++) {
                motion.budget.check();
                int i=order.get(j);
                var a=original[i];
                double plane=a[p]*sign;
                for(int k=j-1;k>=0;k--) {
                    int earlier=order.get(k);
                    var b=original[earlier];
                    if((a[p]-b[p])*sign>13./256) break;
                    if(Math.min(a[u+3],b[u+3])-Math.max(a[u],b[u])>.02 &&
                       Math.min(a[v+3],b[v+3])-Math.max(a[v],b[v])>.02)
                        plane=Math.max(plane,boxes[earlier][p]*sign+1./256);
                }
                require(plane-a[p]*sign<=12./256,"Too many overlapping coplanar surfaces");
                boxes[i][p]=plane*sign;
            }
        }
        return boxes;
    }
    private static boolean turned(Geometry g) {
        return Math.abs(g.axes[0]+g.axes[5]+g.axes[10]-3)>1e-10;
    }
    static double normal(double[][] p,int[] out) {
        double[] n=new double[3];
        double length=0;
        for(int i=0;i<3;i++) {
            int a=(i+1)%3,b=(i+2)%3;
            n[i]=(p[1][a]-p[0][a])*(p[2][b]-p[0][b])-(p[1][b]-p[0][b])*(p[2][a]-p[0][a]);
            length+=n[i]*n[i];
        }
        length=Math.sqrt(length);
        if(out!=null) for(int i=0;i<3;i++) out[i]=128+round(n[i]*127/length);
        return length;
    }
    private final Map<Integer,Geometry> materialOrder=new LinkedHashMap<>();
    private void coordinates(Scene.Face face,int[] codes) {
        int count=face.uv().length,scale=1<<uvShift;
        for(int k=0;k<count;k++) codes[k]=round(art.uv(face,k)*scale);
        for(int axis=0;axis<2;axis++) {
            // A thin UV range rounded to one integer boundary must not
            // sample the next texel (possibly another material or frame).
            if((codes[axis]&(scale-1))!=0 || codes[axis]!=codes[axis+2]
                || (count==6 && codes[axis]!=codes[axis+4])) continue;
            double low=art.uv(face,axis),high=low;
            for(int k=axis+2;k<count;k+=2) {
                double value=art.uv(face,k);
                low=Math.min(low,value);
                high=Math.max(high,value);
            }
            if((low+high)*.5*scale<codes[axis])
                for(int k=axis;k<count;k+=2) codes[k]--;
        }
    }
    private void materials() {
        uvShift=Math.min(4,Integer.numberOfTrailingZeros(Integer.highestOneBit(4095/Math.max(width,art.height))));
        int[] codes=new int[6];
        for(var entry:materialOrder.entrySet()) {
            var g=entry.getValue();
            int at=entry.getKey(),page=-1,flags=g.glow?1<<18:0;
            boolean soft=false,opaque=true;
            for(int side=0;side<g.faces.length;side++) {
                var f=g.faces[side];
                if(f==null) continue;
                int book=art.book[f.image()];
                require(page<0 || page==book,"Cannot mix flipbook clocks on a single cube");
                page=book;
                flags|=1<<side | f.turn()<<(6+side*2) | book<<19;
                int alpha=art.alpha(f);
                soft|=(alpha&1)!=0; opaque&=(alpha&2)!=0;
                coordinates(f,codes);
                for(int coord=0;coord<f.uv().length;coord+=2) {
                    int u=codes[coord],v=codes[coord+1];
                    require((u|v)>>>12==0,"UV overflow");
                    tape.data[++at]=rgb(u&255,v&255,(u>>8)|(v>>8)<<4);
                }
            }
            tape.data[entry.getKey()]=flags|(soft?1<<21:0)|(opaque?1<<22:0);
        }
        // V5 bit 20 skips the material read during traversal. Only closed
        // boxes with six fully opaque faces can do this, including aliases.
        for(int i=head[4]+4;i<head[6];i+=stride) {
            if((i&1023)==0) Budget.poll();
            int material=tape.data[head[5]+(tape.data[i]&0x3ffff)];
            if((material&((1<<22)|(3<<19)|63))==((1<<22)|63)) tape.data[i]|=1<<20;
        }
    }
    private void layout() {
        int limit=integer(options.getOrDefault("max_size",1024));
        require(limit>=64 && limit<=1024 && Integer.bitCount(limit)==1,"Invalid max_size");
        long score=Long.MAX_VALUE;
        for(int w=64;w<=limit;w*=2) {
            if(w<art.width) continue;
            int rows=(tape.size+w-1)/w;
            int raster=backend.equals("mesh")?6*((faceCount*4+w-1)/w):0;
            int h=3+rows+raster+art.heightAt(w,false);
            if(h>limit || (long)w*h>=score) continue;
            score=(long)w*h; width=w; height=h; artY=2+rows+raster; meshStart=2+rows;
        }
        require(width>0,"No tile layout within max_size "+limit);
        art.heightAt(width,true);
        motion.budget.check(score*20);
    }
    private static int colour(Object value) {
        int n=Integer.parseInt(value.toString().replace("#",""),16);
        return rgb(n>>16,(n>>8)&255,n&255);
    }
    private void style() {
        double spinSeconds=get(options,"spin",12);
        require(spinSeconds==0 || spinSeconds>=1 && spinSeconds<=25,"GUI spin must be 0 or 1..25 seconds");
        int pitch=round(get(options,"pitch",16)),spin=round(spinSeconds*10);
        require(pitch>=-70 && pitch<=70,"GUI pitch out of range");
        int yaw=round((get(options,"yaw",24)%360+360)%360*255/360);
        Object bg=options.getOrDefault("background","default");
        boolean def=bg.equals("default"),transparent=bg.equals("transparent");
        int flags=(flag(options,"border",def)?1:0)|(flag(options,"pedestal",def)?2:0);
        if(!def && !transparent) {
            flags|=4;
            var colors=bg instanceof List?list(bg):List.of(bg,bg);
            head[11]=colour(colors.get(0)); head[12]=colour(colors.get(1));
        }
        head[10]=colour(str(options,"accent","71dcc8"));
        head[13]=rgb(flags,round(get(options,"opacity",transparent?0:1)*255),90+pitch);
        head[14]=rgb(yaw,spin,round(get(options,"fov",0)));
        for(int i=0;i<2;i++) {
            var view=sub(sub(options,"views"),i==0?"chest":"dialog");
            var offset=vec(view.getOrDefault("offset",options.getOrDefault("offset",List.of(0,0))),2);
            head[15+i]=rgb(round(get(view,"scale",get(options,"scale",1))*100),128+round(offset[0]),128+round(offset[1]));
        }
        var light=sub(options,"light");
        head[30]=rgb(round(get(light,"ambient",1)*100),round(get(light,"diffuse",1)*100),round(get(light,"rim",1)*100));
        if(light.containsKey("direction")) {
            var v=xyz(light,"direction"); double s=127/Math.hypot(Math.hypot(v[0],v[1]),v[2]);
            require(Double.isFinite(s),"Light direction");
            head[29]=rgb(128+round(s*v[0]),128+round(s*v[1]),128+round(s*v[2]));
        }
        double[] frame=motion.frame(Math.toRadians(pitch),Math.PI*2*yaw/255,spin!=0);
        vector(head,17,frame[0],frame[1],frame[2],512);
        head[19]=Math.min(0xffffff,round(65536*frame[3]));
        head[20]=rgb(Math.min(255,(int)Math.ceil(4*(frame[4]+.125))),
                Math.min(255,(int)Math.ceil(4*(frame[5]+.125))),0);
        var clock=sub(options,"texture_clock");
        int mode=List.of("loop","once","hold").indexOf(str(clock,"mode","loop"));
        double speed=get(clock,"speed",1),phase=get(clock,"start",0);
        require(Set.of("mode","speed","start").containsAll(clock.keySet()),"Unknown texture clock setting");
        require(mode>=0 && speed>=0 && speed<=31.875 && phase>=0 && phase<=1 && speed*8==Math.rint(speed*8),"Texture clock");
        head[31]=rgb(lighting,128|mode,round(speed*8)); head[47]=round(phase*65535);
        for(int i=0;i<art.w.length;i++) if(art.book[i]>0) {
            int b=art.book[i]-1;
            var t=scene.textures.get(i);
            head[26+b]=rgb(t.frames(),art.columns(i),Math.clamp(round(t.fps()*4),1,255));
            head[44+b]=rgb(art.w[i]&255,art.h[i]&255,(art.w[i]>>8)|(art.h[i]>>8)<<4);
            head[48+b]=round(t.fps()*1000);
        }
    }

    static void put(BufferedImage image,int x,int y,int word) {
        image.setRGB(x,y,0xff000000|(word&255)<<16|(word&65280)|(word>>>16&255));
    }
    private List<Object> proxy(BufferedImage image,double fit) {
        int[][] corners={{1,0,4,5},{2,3,7,6},{6,4,0,2},{3,1,5,7},{2,0,1,3},{7,5,4,6}};
        var faces=map();
        for(int f=0;f<6;f++) {
            double x=32.5+2*f;
            faces.put(List.of("down","up","north","south","west","east").get(f),Mesh.uv(x,.5,width,height));
            for(int i=0;i<4;i++) {
                int u=i/2,v=(i==1 || i==2)?1:0;
                put(image,32+2*f+u,v,rgb(183,72|(corners[f][i]^2),4*f+u+2*v));
            }
        }
        double[] a=new double[3],b=new double[3];
        for(int i=0;i<3;i++) {
            double half=(bounds[i+3]-bounds[i])*.5*fit*(i==1?-1:1);
            a[i]=Math.clamp(8-half,-16,32); b[i]=Math.clamp(8+half,-16,32);
        }
        return List.of(map("from",values(a),"to",values(b),"faces",faces,"shade",false));
    }
    public Product compile(String id) {
        buildGeometry();
        head[8]=tape.alloc(motion.clips.size()*8);
        var animations=motion.write(tape,head[8]);
        var viewports=MenuViewports.write(options,tape,head);
        if(options.containsKey("menu_orbit")) {
            var orbit=sub(options,"menu_orbit");
            double from=get(orbit,"from",0),to=get(orbit,"to",1);
            int degrees=round(get(orbit,"degrees",360));
            require(flag(options,"menu_clock",false) && Set.of("from","to","degrees").containsAll(orbit.keySet())
                && from>=0 && to<=1 && round(from*65535)<round(to*65535) && degrees>=-1440 && degrees<=1440,
                "menu_orbit needs menu_clock, a nonempty phase range in 0..1 and degrees in -1440..1440");
            head[54]=round(from*65535);
            head[55]=round(to*65535);
            head[56]=degrees+1440;
        }
        require(depth+motion.depth<=28,"Shader stack overflow");
        for(Object raw:animations) {
            var clip=obj(raw);
            double[] box=(double[])clip.remove("box");
            union(bounds,box); clip.put("world_bounds",Product.worldBounds(box,options));
        }
        if(backend.equals("native")) NativeModel.expand(geometry,motion.centre,bounds);
        layout();
        try(var output=motion.budget.reserve(4L*width*height)) {
            var image=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
            Arrays.fill(((DataBufferInt)image.getRaster().getDataBuffer()).getData(),0xff000000);
            art.draw(image,artY);
            materials();
            style();
            head[2]=rgb(5,(art.partial?2:0)|(stride==7?1:0),animations.size());
            head[3]=rgb(artY&255,artY>>8,uvShift);
            head[9]=motion.groups.size()|(stride|motion.shift<<4)<<16;
            for(int i=0;i<2;i++) vector(head,21+2*i,(bounds[3*i]-motion.centre[0])*motion.unit,
                (bounds[3*i+1]-motion.centre[1])*motion.unit,(bounds[3*i+2]-motion.centre[2])*motion.unit,512);
            for(int i=0;i<62;i++) put(image,i,0,head[i]);
            for(int i=0;i<tape.size;i++) {
                if((i&8191)==0) motion.budget.check();
                put(image,i%width,2+i/width,tape.data[i]);
            }
            int[] magic={rgb(25,183,157),rgb(240,72,119),rgb(118,41,201),rgb(62,219,34)};
            for(int i=0;i<4;i++) {
                int x=(i%2)*(width-1),y=i/2*(height-1);
                put(image,x,y,magic[i]);
                put(image,x==0?1:x-1,y,Integer.numberOfTrailingZeros(width)|(height<<8));
            }
            double fit=24/extent(bounds);
            List<Object> elements=proxy(image,fit);
            if(backend.equals("native")) elements=NativeModel.elements(geometry,art,motion.centre,fit,width,height,artY,
                flag(options,"native_double_sided_planes",false),lighting==2);
            if(backend.equals("mesh")) elements=Mesh.write(geometry,art,image,meshStart,lighting,motion.centre,fit);
            if(motion.worst>motion.tolerance) scene.warnings.add("Measured pose error exceeds tolerance");
            var caps=map("world",true,"gui",backend.equals("ray"),"supports_animation",backend.equals("ray"),
                "animated",backend.equals("ray") && motion.clips.stream().anyMatch(a->!a.name.equals("static")),
                "animated_textures",scene.textures.stream().anyMatch(t->t.frames()>1),
                "needs_core_shader_for_world",!backend.equals("native"),"experimental",backend.equals("mesh"),
                "requires_subgroup",backend.equals("mesh"),"emissive_faces",
                !backend.equals("native") || lighting==2 || geometry.stream().anyMatch(g->g.glow));
            var report=map("format",scene.format,"backend",backend,"capabilities",caps,"animations",animations,
                "tile_version",5,"size",List.of(width,height),"input_cubes",scene.boxes.size(),"input_triangles",scene.triangles.size(),"primitives",geometry.size(),
                "instances",motion.groups.size(),"bones",scene.bones.size(),
                "motion_groups",motion.groups.stream().map(g->map("driver",g.bone,
                    "bone",g.bone<0?"":scene.bones.get(g.bone).name(),"origin",values(g.origin))).toList(),"index_depth",List.of(motion.depth,depth),
                "pose",map("samples",motion.stored,"evaluations",motion.samples,"max_error",motion.worst,"tolerance",motion.tolerance),
                "unit",motion.unit,"centre",values(motion.centre),"warnings",scene.warnings,
                "native_elements",backend.equals("native")?elements.size():0,"raster_faces",backend.equals("mesh")?elements.size():0);
            if(!componentNodes.isEmpty()) report.put("component_nodes",componentNodes);
            if(!visual.leaves.isEmpty()) report.put("visual_components",visual.report());
            if(!viewports.isEmpty()) {
                report.put("menu_viewports",viewports);
                report.put("menu_regions",MenuViewports.regions(tape,head));
                if(MenuViewports.effects(tape,head)) report.put("menu_effects",1);
            }
            if(flag(options,"menu_clock",false)) report.put("menu_clock",1);
            if(options.containsKey("menu_orbit")) report.put("menu_orbit",1);
            return Product.create(id,options,image,bounds,elements,report);
        }
    }
}

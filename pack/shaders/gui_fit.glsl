// Vertex only, after labOpen and labCamera. Boxes and pivots share the
// component table's selectors and the ray tracer's instance-local coordinates.
// Output is in projected data units about labCentre, positive Y up.
bool labFitBounds(int mask,out vec4 rect,out vec2 anchor){
    rect=vec4(0.);
    anchor=vec2(0.);
    int base=labHeadInt(52);
    if(base==0)return false;
    int count=labInt(base);
    if(count<1 || count>256)return false;
    vec3 s=labSwing.xyz;
    float level=sqrt(max(0.,1.-s.z*s.z));
    vec3 eye=vec3(s.x*level,s.z,s.y*level),right=vec3(s.y,0.,-s.x);
    mat3 camera=transpose(mat3(right,cross(eye,right),eye));
    float lens=labSwing.w>0.?45.*65536./tan(radians(labSwing.w)*.5)/float(labHeadInt(19)):0.;
    int current=-1,first=2048;
    bool shown=false;
    mat3 basis=mat3(1.);
    vec3 offset=vec3(0.);
    vec2 lo=vec2(1.e20),hi=-lo;
    for(int i=0;i<count;i++){
        int at=base+1+i*8;
        int descriptor=labInt(at),bone=descriptor>>11;
        if(mask!=0 && (mask>=2048?bone!=(mask&2047):(descriptor&mask)==0))continue;
        int ref=labInt(at+1),instance=ref&255;
        if(instance!=current){
            current=instance;
            int track=labClip.x+2*instance;
            mat3 turn,frame;
            vec3 move;
            float scale;
            shown=labPose(labInt(track),labBytes(track+1),turn,frame,move,scale);
            basis=camera*turn;
            offset=camera*(move-labCentre);
        }
        if(!shown)continue;
        vec3 a=labVec(at+2),b=labVec(at+4);
        if(lens==0.){
            vec2 c=(basis*((a+b)*.5)+offset).xy;
            vec3 h=(b-a)*.5;
            vec2 radius=abs(basis[0].xy)*h.x+abs(basis[1].xy)*h.y+abs(basis[2].xy)*h.z;
            lo=min(lo,c-radius);
            hi=max(hi,c+radius);
        }else{
            // Perspective extrema lie at corners if the whole box is in front.
            for(int k=0;k<8;k++){
                vec3 v=vec3((k&1)!=0?b.x:a.x,(k&2)!=0?b.y:a.y,(k&4)!=0?b.z:a.z);
                vec3 p=basis*v+offset;
                if(p.z>=lens-.001)return false;
                vec2 q=p.xy*(lens/(lens-p.z));
                lo=min(lo,q);
                hi=max(hi,q);
            }
        }
        if(bone<first){
            first=bone;
            vec3 p=basis*(labVec(at+6)*exp2(float(ref>>8)))+offset;
            anchor=lens==0.?p.xy:p.xy*(lens/max(.001,lens-p.z));
        }
    }
    if(first==2048)return false;
    rect=vec4(lo,hi);
    return true;
}

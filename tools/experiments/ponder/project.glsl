// 26.3 QA. One oversized item, one Ray quad, optional box and live ink quads.
layout(location=13) flat out ivec4 qaGlyph;     // sheet origin, layer, glyph ID or box size
layout(location=14) flat out vec4 qaTarget;     // primary anchor xy, panel top left xy
layout(location=15) flat out ivec4 qaInfo;       // mode, card, playback, visibility mask
layout(location=16) flat out vec4 qaClock;       // scene tick, duration, fade, camera interpolation
layout(location=17) flat out ivec4 qaFace;       // independent surface witness, keys, style and step
layout(location=18) flat out ivec2 qaStamp;      // RGB word and variant ID
layout(location=19) flat out vec4 qaSecond;      // optional second anchor and panel
bool qaIsGlyph=false;
ivec3 qaRead(ivec2 origin,int row){
    return labRound(texelFetch(LAB_ATLAS,origin+ivec2(0,row),0));
}
ivec3 qaStyleRead(ivec2 at,int field){
    return qaRead(at+ivec2(field,0),0);
}
void qaPlace(vec2 point,vec2 extent,ivec2 corner){
    vec2 pos=point+vec2(corner)*extent;
    vec2 dir=sign(gl_Position.xy)*(vec2(corner)*2.-1.);
    gl_Position.xy=(pos/vec2(81.,45.)-1.)*dir*gl_Position.w;
}
void qaLive(ivec2 corner,int word,int style,int layer){
    qaIsGlyph=true;
    if(word==0){gl_Position=vec4(2.,2.,2.,1.);return;}
    ivec2 at=qaGlyph.xy+ivec2(style*32,432);
    vec2 panel=vec2(qaStyleRead(at,2).xy);
    if(layer==2){
        qaPlace(vec2(panel.x,12.),vec2(162.-panel.x,67.),corner);
        return;
    }
    int unique=labJoin(qaStyleRead(at,15));
    int radix=unique+100;
    int code=word%radix,coord=word/radix;
    int x=coord%80,row=coord/80;
    if(code==0 || row>5){gl_Position=vec4(2.,2.,2.,1.);return;}
    ivec3 size=qaStyleRead(at,0),metrics=qaStyleRead(at,1);
    int height=row==0?size.x:size.y;
    int y=metrics.x+(row==0?0:size.x+3+(row-1)*(size.y+size.z));
    int gap=(qaStyleRead(at,14).y*height+4)/8+metrics.z;
    int width=height+(code>=unique?gap:0);
    qaInfo.y=row;
    qaGlyph.w=code;
    qaPlace(panel+vec2(x,y),vec2(width+1,height+1),corner);
}

// Header 52 is in motion-instance space. labPose uses the exact precomposed parent track.
vec2 qaProject(int row,vec3 offset,out int descriptor,out bool inside){
    int fit=labHeadInt(52)+1+8*row;
    descriptor=labInt(fit);
    int ref=labInt(fit+1);
    int track=labClip.x+2*(ref&255);
    vec3 local=labVec(fit+6)*exp2(float(ref>>8))+offset;
    mat3 turn3,frame;
    vec3 move;
    float scale;
    bool shown=labPose(labInt(track),labBytes(track+1),turn3,frame,move,scale);
    vec3 point=turn3*local+move-labCentre;
    vec3 s=labSwing.xyz;
    float level=sqrt(max(0.,1.-s.z*s.z));
    vec3 eye=vec3(s.x*level,s.z,s.y*level),right=vec3(s.y,0.,-s.x);
    vec2 xy=vec2(dot(point,right),dot(point,cross(eye,right)));
    vec2 anchor=vec2(81.,45.)+(labFrame.xy+labFrame.z*xy)*vec2(1.,-1.);
    inside=shown && dot(point,eye)<199.99 && anchor.x>=4. && anchor.x<80. && anchor.y>=16. && anchor.y<77.;
    return anchor;
}
void qaLesson(){
    qaGlyph=ivec4(-1);
    qaTarget=qaClock=qaSecond=vec4(0.);
    qaFace=qaInfo=ivec4(0);
    qaStamp=ivec2(0);
    labTile=ivec4(0);
    labLens=0.;
    labFree=-1;
    ivec2 atlas=textureSize(LAB_ATLAS,0);
    ivec2 uv=ivec2(floor(labUv*vec2(atlas)));
    if(any(lessThan(uv,ivec2(0)))||any(greaterThanEqual(uv,atlas)))return;
    ivec3 mark=qaRead(uv,0);
    if(mark.r<211 || mark.r>222 || mark.g<176 || mark.g>=180)return;
    ivec2 corner=ivec2(mark.g&1,(mark.g>>1)&1);
    int layer=(mark.r-211)/2;
    int variant=mark.b+(((mark.r-211)&1)<<8);
    int language=max(0,layer-2);
    ivec2 first=uv-corner-ivec2(0,layer<3?layer*2:26+2*(language-1));
    if(language>0)layer=0;
    ivec2 base=first-ivec2(variant*2,0);
    if(variant==0 || any(lessThan(base,ivec2(0))) || any(greaterThan(base+ivec2(1024,512),atlas)))return;
    if(any(notEqual(qaRead(base,0),ivec3(211,138,193))))return;
    int height=labJoin(qaRead(base,1));
    if(height<513 || base.y+height>atlas.y)return;
    int word=labJoin(ivec3(round(labColor.bgr*255.)));
    if(layer==0 && word==16777215){
        qaIsGlyph=true;
        gl_Position=vec4(2.,2.,2.,1.);
        return;
    }
    ivec3 card=qaRead(first,13);
    card.x+=qaRead(base,3).x*language;
    labCoord=vec2(corner)-.5;
    qaGlyph=ivec4(base,layer,word);
    qaFace.w=card.z*256+card.y;
    qaStamp=ivec2(word,variant);
    if(layer>0){
        qaLive(corner,word,card.z,layer);
        return;
    }
    ivec3 options=qaRead(first,16);
    ivec2 origin=base+ivec2(options.x*512,32);
    if(options.x>1 || any(notEqual(qaRead(origin,0),ivec3(25,183,157))))return;
    ivec3 size=qaRead(origin+ivec2(1,0),0);
    if(size.x<6 || size.x>9)return;
    ivec3 role=qaRead(first,6),span=qaRead(first,7),interval=qaRead(first,8);
    ivec3 camera=qaRead(first,9),placement=qaRead(first,10);
    ivec3 witness=qaRead(first,14),keys=qaRead(first,15);
    int kind=role.z,action=word>>22;
    float start=float(word&255),turn=float((word>>8)&63);
    float raw=mod(labTime*24000.-float((word>>17)&31)+32.,32.);
    float age=raw>25.?0.:min(raw,10.);
    float elapsed=action==1?age:action==2?-age:0.;
    float t=clamp(start+elapsed,float(interval.y),min(float(interval.x),float(interval.z)-.001));
    if(start<float(placement.z) && action==1)t=min(t,float(placement.z));
    if(start>float(placement.z) && action==2)t=max(t,float(placement.z));
    float sweep=action==3?age*.1:0.;
    float a=6.283185307*((turn+16.*sweep)/64.+float(camera.x)/256.);
    float zoom=1.+.12*float(((word>>14)&7)-3);
    float progress=t/float(interval.x);
    float phase=mix(float(span.x),float(span.y),progress)/float(span.z);
    labTime=phase*float(span.z)/24000.;
    labOpen(origin,size.x,LAB_BARE,role.x,0,0.,phase);
    labCamera(LAB_BARE,ivec3(0),0.);
    labSwing=vec4(sin(a),cos(a),sin(radians(float(camera.y-90))),0.);
    labFrame.xy=vec2(-40.,-4.)+vec2(placement.xy-128)*vec2(1.,-1.);
    if(kind==9)labFrame.xy+=vec2(7.,-5.);
    if(kind==10)labFrame.xy+=vec2(-84.,0.);
    labFrame.z*=zoom*float(camera.z)*.01;

    vec2 panel=vec2(qaRead(first,17).xy),anchor=vec2(0.);
    bool inside=false;
    int descriptor=0;
    if(kind!=0 && kind!=4 && kind!=7)
        anchor=qaProject(role.y,labFixed(qaRead(first,11),qaRead(first,12)),descriptor,inside);
    int until=qaRead(first,25).x;
    bool activeCue=t<float(until);
    bool linked=inside && activeCue && kind!=8;
    if(kind==3 && linked){
        int table=qaRead(base+ivec2(card.x,433),0).z;
        int row=labJoin(qaRead(base,2));
        ivec2 q=base+ivec2(82*(table%12),row+table/12);
        ivec2 xAt=q+ivec2(int(anchor.x),0),yAt=q+ivec2(int(anchor.y)-12,0);
        ivec2 pos=ivec2(qaRead(xAt,0).x,qaRead(yAt,0).y);
        if(pos.x!=255){
            ivec2 after=ivec2(qaRead(xAt+ivec2(1,0),0).x,qaRead(yAt+ivec2(1,0),0).y);
            vec2 delta=vec2(after.x==255?0:after.x-pos.x,after.y-pos.y);
            vec2 shift=fract(anchor)*clamp(delta,vec2(0.),vec2(1.));
            bool snap=qaRead(base+ivec2(32*card.z+2,432),0).z!=0;
            panel=vec2(pos)+(snap && action==0?round(shift):shift);
        }
    }
    int visible=linked?1:0;
    if(kind==13){
        bool shown;
        int secondId;
        vec2 secondary=qaProject(qaRead(first,19).x,labFixed(qaRead(first,20),qaRead(first,21)),secondId,shown);
        qaSecond=vec4(secondary,qaRead(first,22).xy);
        if(shown && activeCue)visible|=2;
    }
    uint selectId=uint(2048|(descriptor>>11));
    int effect=options.z==3?4:options.z;
    if(linked && kind!=1 && effect!=0)labSelection=selectId|(uint(effect)<<12)|(1u<<15);
    if(kind==8)labSelection=selectId|(1u<<12);
    float ramp=float(options.y);
    bool hold=action==0 || action==3 || ramp==0. || kind==6;
    float fadeIn=hold || interval.y==0?1.:smoothstep(0.,ramp,t-float(interval.y));
    float fadeOut=hold || until>interval.x?1.:smoothstep(0.,ramp,float(until)-t);
    qaClock=vec4(t,float(interval.x),min(fadeIn,fadeOut),sweep);
    qaTarget=vec4(anchor,panel);
    qaInfo=ivec4(kind==4 && !activeCue?7:kind,card.x,action==3?0:action,visible);
    qaFace.xyz=ivec3(witness.x+256*witness.y,witness.z,labJoin(keys));
}

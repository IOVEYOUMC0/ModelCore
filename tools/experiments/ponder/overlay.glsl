// Overlay coordinates are logical GUI pixels, positive y down. Text stays horizontal.
float qaSegment(vec2 p,vec2 a,vec2 b){
    vec2 v=b-a;
    return length(p-a-v*clamp(dot(p-a,v)/max(.001,dot(v,v)),0.,1.));
}
bool qaInside(vec2 p,vec2 extent){
    return all(greaterThanEqual(p,vec2(0.))) && all(lessThan(p,extent));
}
vec3 qaPointer(vec3 bg,vec2 p,vec2 anchor,vec2 box,vec2 size,vec3 ink,int step,float footprint){
    ivec3 spec=qaBytes(11);
    float width=float(spec.x)/32.;
    float radius=float(spec.z)/32.;
    if(qaInfo.x==13 && qaInfo.w==3)
        radius=min(radius,max(.6,length(qaTarget.xy-qaSecond.xy)*.5-width-.25));
    float aa=max(.18,.55*footprint);
    vec2 end=vec2(box.x,clamp(anchor.y,box.y+5.,box.y+size.y-5.));
    // A content-sized live card may be shorter than the precompiled text.
    if(qaInfo.x==6)end.y=box.y+float(qaBytes(1).x)+float(qaBytes(0).x)*.5;
    vec2 bend=vec2(max(anchor.x+.5,end.x-5.),end.y);
    float d=qaBytes(4).z==1?qaSegment(p,anchor,end):
            min(qaSegment(p,anchor,bend),qaSegment(p,bend,end));
    vec2 local=p-anchor;
    float r=length(local);
    if(qaInfo.x==5){
        float disk=max(5.,radius+1.);
        if(r<=disk){
            int glyph=labJoin(qaBytes(16))+step;
            float dx=float(qaBytes(14).y)*.5;
            return qaLetter(ink,qaPaper,glyph,local+vec2(dx,4.),8.,footprint,false);
        }
    }else if(spec.y!=3){
        float dist=spec.y==1?dot(abs(local),vec2(1.)):r;
        float shape=spec.y==2?dist-radius:abs(dist-radius);
        d=min(max(d,radius-r),shape);
        if(qaInfo.x!=11 && r<min(1.05,radius*.4))d=0.;
    }
    float halfWidth=width*.5;
    vec3 shadow=mix(bg,vec3(.015,.045,.08),1.-smoothstep(halfWidth+.5-aa,halfWidth+.5+aa,d));
    return mix(shadow,ink,1.-smoothstep(halfWidth-aa,halfWidth+aa,d));
}
vec4 labDraw(){
    if(qaGlyph.z>0)return qaLiveInk();
    labReceive();
    vec2 p=(labCoord+.5)*vec2(162.,90.);
    float footprint=max(.001,abs(dFdx(p.x)));
    int mode=qaInfo.x;
    bool linked=(qaInfo.w&1)!=0,second=(qaInfo.w&2)!=0;
    bool captions=mode>=2 && mode!=7 && mode!=8 && mode!=10;
    bool card=captions && (linked || mode==4);
    vec2 box=qaTarget.zw,other=qaSecond.zw;
    int secondary=second?qaMeta(19).y+qaInfo.y-qaMeta(13).x:0;
    vec2 size=vec2(labRound(qaFetch(ivec2(qaInfo.y,433))).xy);
    vec2 extent=second?vec2(labRound(qaFetch(ivec2(secondary,433))).xy):vec2(0.);
    vec3 mint=vec3(.36,.89,.81),rgb=qaPaper;
    float fade=qaClock.z;
    if(p.y>=12. && p.y<79.){
        if(p.x<83.){
            rgb=mix(vec3(.070,.137,.204),qaPaper,clamp(length((p-vec2(40.,47.))/vec2(55.,40.)),0.,1.));
            vec2 sampleAt=(labCoord*vec2(162.,-90.)-labFrame.xy)/labFrame.z;
            vec4 model=labModel(sampleAt);
            rgb=model.rgb+rgb*model.a;
        }else if(mode==6 && linked && p.x>=box.x){
            // Live glyphs are behind this front quad. Only expose them for a visible target.
            discard;
        }
    }
    if(captions && (card || second)){
        if(p.y<12.){
            int status=qaClock.x>=qaClock.y && qaInfo.z==0?3:qaInfo.z;
            bool label=p.x<76.;
            rgb=qaRow(rgb,label?vec3(.92,.97,1.):mint,qaInfo.y,status,p-vec2(0.,2.),8,footprint,false);
        }
        if(p.y>=79. && p.y<88.)
            rgb=qaRow(rgb,vec3(.81,.9,.95),qaInfo.y,4,p-vec2(0.,79.),8,footprint,false);
    }
    if(p.y>=12. && p.y<79.){
        if(linked)rgb=mix(rgb,qaPointer(rgb,p,qaTarget.xy,box,size,qaStyle(10),qaFace.w&255,footprint),fade);
        if(second)rgb=mix(rgb,qaPointer(rgb,p,qaSecond.xy,other,extent,qaStyle(5),qaMeta(19).z,footprint),fade);
        if(card && mode!=6 && qaInside(p-box,size)){
            vec3 text=mode==12?qaBackground(rgb,p-box,size):qaCaption(rgb,p-box,qaInfo.y,size,footprint);
            rgb=mix(rgb,text,fade);
        }
        if(second && qaInside(p-other,extent))
            rgb=mix(rgb,qaCaption(rgb,p-other,secondary,extent,footprint),fade);
    }
    if(p.y>=88.){
        float t=p.x*qaClock.y/162.;
        rgb=t<=qaClock.x?mint:vec3(.16,.252,.32);
        for(int i=0;i<3;i++){
            float key=float((qaFace.z>>(8*i))&255);
            if(abs(key-t)<.84*qaClock.y/162.)rgb=vec3(1.,.83,.45);
        }
    }
    // QA meter v2. The top edge is clear of button tooltips.
    if(mode==11 && p.y<1.){
        int k=int(p.x/2.);
        int value=k<24?qaStamp.x:k<33?qaStamp.y:k<49?int(round(qaClock.x*128.)):
                  k<65?int(round(qaClock.w*65535.)):44117;
        int bit=k<24?k:k<33?k-24:k<49?k-33:k<65?k-49:k-65;
        rgb=vec3((value&(1<<bit))!=0?.97:.025);
    }
    return vec4(rgb,1.);
}

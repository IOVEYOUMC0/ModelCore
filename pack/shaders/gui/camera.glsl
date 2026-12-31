// Fixed large studio carriers use tag 44. Ordinary player objects and text never share it.
bool labCameraTag(ivec3 tag){
    return tag.r==44 && tag.g>=128 && tag.g<152
        && (tag.b&96)!=96 && (tag.b&31)<=16;
}
bool labCameraAnchor(ivec3 tag,ivec2 corner,bool player,out float yaw){
    float mid=1./abs(labProjection[0][0]);
    if(tag.r!=44)return false;
    float height=2./abs(labProjection[1][1]);
    yaw=fract(float(tag.g&31)/24.);
    labLens=.6+.1*float(tag.b&31);
    labCoord=vec2(corner)-.5;
    vec2 span=vec2(player?106.:100.,100.)*1.44;
    float y=min(height*.5,height-148.);
    gl_Position=labProjection*labModelview*vec4(vec2(mid,y)+labCoord*span,labPosition.z,1.);
    return true;
}

// Instance tag, red 64 to 127: a bare model whose clip, turn and size the server chooses.
// clip 4 | yaw 6 in 64ths of a turn | pitch 4, 0 the model's own, else (n-8) times 10 degrees |
// zoom 4, 2^((n-8)/4) | speed 3 as in the world tag | spin 1. See docs/protocol.md.
bool labInstanceTag(ivec3 tag){return (tag.r&192)==64;}
// The model spins continuously. Card flags: 1 border, 2 pedestal, 4 own background,
// 8 portrait, 16 selected.
void labCamera(int kind,ivec3 tag,float manualYaw){
    const float tau=6.283185307;
    float sec=labTime*1200.;
    ivec3 style=labRound(labHead(13)),view=labRound(labHead(14));
    float yaw=(view.y==0?0.:tau*sec*10./float(view.y))+tau*float(view.x)/255.;
    if(labLens>0.)yaw=tau*manualYaw;
    float pitch=radians(float(style.z-90));
    if(labFree>=0){
        int tilt=(labFree>>10)&15;
        yaw=tau*float((labFree>>4)&63)/64.+(labFree>>21==0?0.:tau*sec*(view.y==0?.125:10./float(view.y)));
        if(tilt!=0)pitch=radians(float(tilt-8)*10.);
    }
    labSwing=vec4(sin(yaw),cos(yaw),sin(pitch),view.z);
    labStyle=kind==LAB_BARE?ivec2(0):style.xy;
    labCentre=labFixed(labRound(labHead(17)),labRound(labHead(18)));
    if(kind==LAB_GRID || kind==LAB_PEEK){
        bool portrait=kind==LAB_GRID && (tag.g&1)!=0;
        labStyle.x=(labStyle.x&7)|(portrait?8:0)|(kind==LAB_GRID && (tag.g&2)!=0?16:0);
        vec2 half_=max(vec2(1.),vec2(labRound(labHead(20)).xy)*.25);
        vec2 zoom=(portrait?vec2(24.,31.):vec2(15.))/half_;
        labFrame=vec3(0.,portrait?1.:0.,min(zoom.x,zoom.y));
        labTile.w=LAB_GRID;
        if(kind==LAB_GRID && (tag.g&8)!=0)labClip=ivec4(0,0,255<<16,0);
    }else{
        ivec3 framing=labRound(labHead(kind==LAB_CHEST?15:16));
        labFrame=vec3(framing.y-128,130-framing.z,float(framing.x)*.01);
        if(labLens>0.)labFrame.z*=labLens;
    }
    labFrame.z*=float(labJoin(labRound(labHead(19))))/65536.;
    if(labFree>=0)labFrame.z*=exp2(float((labFree>>14)&15)*.25-2.);
}

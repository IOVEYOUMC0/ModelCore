// Entry to existing GUI scene/trace path in an isolated 26.3 QA pack.
layout(location=13) flat out ivec3 qaMessage;
void qaFindTile(){
    qaMessage=ivec3(-1,0,0);
    labTile=ivec4(0);
    labLens=0.;
    labFree=-1;
    ivec2 atlas=textureSize(LAB_ATLAS,0);
    ivec2 at=ivec2(floor(labUv*vec2(atlas)));
    if(any(lessThan(at,ivec2(0)))||any(greaterThanEqual(at,atlas)))return;
    ivec3 token=labRound(texelFetch(LAB_ATLAS,at,0));
    if(token.r!=211 || token.g<176 || token.g>=180)return;
    ivec2 corner=ivec2(token.g&1,(token.g>>1)&1);
    ivec2 origin=at-corner-ivec2(token.b*2,-2);
    if(any(lessThan(origin,ivec2(0)))||any(greaterThanEqual(origin+ivec2(2,0),atlas)))return;
    if(any(notEqual(labRound(texelFetch(LAB_ATLAS,origin,0)),ivec3(25,183,157))))return;
    ivec3 size=labRound(texelFetch(LAB_ATLAS,origin+ivec2(1,0),0));
    if(size.x<6 || size.x>10 || any(greaterThan(origin+ivec2(1<<size.x,size.y+size.z*256),atlas)))return;
    int mode=token.b;
    int data=labJoin(ivec3(round(labColor.bgr*255.)));
    labCoord=vec2(corner)-.5;
    int clip=mode==4?1:mode==5?1:4;
    float yaw=float(data&1023)*(6.283185307/1024.);
    float zoom=.5+float((data>>10)&127)*.01;
    float phase=float(data>>17)/127.;
    if(mode==6 || mode==7){
        float age=mod(labTime*24000.-float(data>>17),128.);
        if(age>120.)age=0.;
        float move=fract(age/40.);
        phase=mode==6?move:1.-move;
    }
    // QA_INTERPOLATION
    qaMessage=ivec3(mode,data,int(round(fract(labTime*1200.)*255.)));
    labOpen(origin,size.x,LAB_BARE,clip,0,0.,phase);
    labCamera(LAB_BARE,ivec3(0),0.);
    labSwing=vec4(sin(yaw),cos(yaw),sin(radians(20.)),0.);
    labFrame.z*=zoom;
#ifdef LAB_COMPONENTS
    if(mode==2 || mode==3)labSelection=2u|(mode==2?4u:3u)<<12;
#endif
}

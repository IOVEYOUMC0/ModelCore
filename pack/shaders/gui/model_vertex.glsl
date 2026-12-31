void labModelVertex(ivec2 origin,int bits,ivec2 corner){
    ivec3 tag=ivec3(round(labColor.rgb*255.));
    int kind=tag.r>=LAB_CHEST && tag.r<=LAB_BARE?tag.r:LAB_DIALOG;
    int clip=kind==LAB_GRID || labCameraTag(tag)?0:tag.g&15;
    if(kind!=tag.r && !labCameraTag(tag))clip=0;
    float speed=1.;
    // Only a verified Ray sprite can be a tooltip. A fractional space advance stores
    // the size and sub-line offset without sacrificing a single GuiTag camera bit.
    int tooltipSide=0,offset=0;
    int units=int(round(fract(labPosition.x)*2048.));
    // A frozen chest portrait uses 11xxxxxx, spin=0 and speed=7. Odd
    // subpixel codes encode 1024 phases, including both clip endpoints.
    bool menuPose=(tag.r&252)==220 && (units&1)!=0;
    if((tag.r&192)==128 && (units&3)!=0 && units<=1906){
        int code=units-1-units/4;
        tooltipSide=16+code/10;
        offset=code%10;
    }
    if(menuPose || tooltipSide>0 || labInstanceTag(tag)){
        labFree=labJoin(tag.bgr)&4194303;
        kind=LAB_BARE;
        clip=labFree&15;
        speed=labSpeed(labFree>>18);
    }
    bool viewport=false,selected=false;
    int pose=0,descriptor=0;
#ifdef LAB_MENU_CLOCK
    bool clocked=(tag.r>=192 && tag.r<220 && units!=0);
    bool finitePass=clocked && (units&1)==0;
    int anchorCode=0;
    bool compactClock=(tag.r&240)==16;
    int compactBits=((labJoin(tag.bgr)&1048575)<<10)|(units>>1);
    if(clocked){
        labFree=labJoin(tag.bgr)&262143;
        kind=LAB_BARE;
        clip=labFree&15;
        if(finitePass){
            int width=int(ceil(2./abs(labProjection[0][0])-.001));
            anchorCode=int(floor(labPosition.x))-8*corner.x-((width-176)/2+7);
        }
    }
#endif
#ifdef LAB_VIEWPORTS
    viewport=(tag.r&224)==32 && (units&1)!=0 &&
        labJoin(labRound(texelFetch(LAB_ATLAS,origin+ivec2(53,0),0)))!=0;
#endif
#ifdef LAB_COMPONENTS
    selected=tag.r>=224 && (units&1)!=0 &&
        labJoin(labRound(texelFetch(LAB_ATLAS,origin+ivec2(51,0),0)))!=0;
#endif
#ifdef LAB_MENU_CLOCK
    if(compactClock){
#ifdef LAB_VIEWPORTS
        viewport=(units&1)==0 && labJoin(labRound(texelFetch(LAB_ATLAS,origin+ivec2(53,0),0)))!=0;
#endif
#ifdef LAB_COMPONENTS
        selected=(units&1)!=0 && labJoin(labRound(texelFetch(LAB_ATLAS,origin+ivec2(51,0),0)))!=0;
#endif
        compactClock=viewport || selected;
    }
#endif
    if(selected || viewport){
        descriptor=((labJoin(tag.bgr)&2097151)<<10)|(units>>1);
#ifdef LAB_MENU_CLOCK
        if(compactClock){
            int groupIndex=compactBits&15;
            descriptor=((compactBits&2097136)<<8)|(groupIndex==0?0:1<<(groupIndex-1));
        }
#endif
#ifdef LAB_COMPONENTS
        labSelection=uint(descriptor&(viewport?32767:65535));
#endif
        kind=LAB_BARE;
        clip=(descriptor>>16)&15;
        pose=descriptor>>29;
        speed=pose==0?1.:0.;
        labFree=clip|(((descriptor>>20)&31)<<5)|((6+2*((descriptor>>25)&3))<<10)|((6+2*((descriptor>>27)&3))<<14);
        if(viewport)labFree|=((descriptor>>15)&1)<<21;
    }
    float manualYaw=0.;
    labCoord=vec2(corner)-.5;
    if(!viewport && labCameraTag(tag)){
        if(!labCameraAnchor(tag,corner,false,manualYaw))return;
    }else{
        // Top left offset and size relative to the 8px carrier
        vec4 area=vec4(0.,1.,90.,90.);
#ifdef LAB_MENU_CLOCK
        if(clocked)area.x-=float(units)/2048.;
        if(finitePass)area.x+=float(((anchorCode&32)!=0?72:0)-anchorCode);
#endif
        if(menuPose)area.x-=float(units)/2048.;
#ifdef LAB_COMPONENTS
        if(selected)area.x-=float(units)/2048.;
#endif
        if(tooltipSide>0){
            // The sprite is placed on the middle row, not at the top of the tooltip.
            int anchor=max(1,(tooltipSide+2)/20);
            area=vec4(-float(units)/2048.,1.+float(offset-anchor*10),vec2(float(tooltipSide)));
        }
        if(kind==LAB_CHEST)area=vec4(-36.,12.,162.,90.);
        if(kind==LAB_GRID)area=(tag.g&1)!=0?vec4(0.,12.,54.,72.):vec4(0.,(tag.g&4)!=0?48.:12.,36.,36.);
        if(kind==LAB_PEEK)area=vec4(0.,19.,54.,54.);
        vec2 place=labPosition.xy-vec2(corner)*8.+area.xy+vec2(corner)*area.zw;
        gl_Position=labProjection*labModelview*vec4(place,labPosition.z,1.);
    }
    // A paused tooltip freezes flipbooks too. World carriers keep their independent clocks.
    if((tooltipSide>0 || menuPose) && speed==0.)labTime=0.;
    float phase=menuPose?float(units>>1)/1023.:0.;
    float clockTime=labTime;
    if(pose!=0){ phase=float(pose-1)*.5; labTime=0.; }
    int playback=1;   // no server start time on a GUI glyph
#ifdef LAB_VIEWPORTS
    int record=0,code=0;
    ivec3 options=ivec3(0);
    if(viewport){
        labTile=ivec4(origin.x,origin.y+2,bits,kind);
        record=labViewportRecord(corner,units,code);
        if(record!=0){
            options=labBytes(record+2);
            if((options.z&16)!=0)playback=4;
        }
    }
#endif
#ifdef LAB_MENU_CLOCK
    if(clocked || compactClock){
        const float rates[8]=float[8](1.,.25,.5,2.,-.5,-1.,-2.,0.);
        int rate=compactClock?(compactBits>>21)&7:tag.r>>2&7;
        speed=rates[rate];
        phase=compactClock?float(compactBits>>24)/(rate==7?63.:64.):float(units>>1)/1024.;
        playback=-1;
        if(finitePass){
            phase=float((anchorCode&31)*1023+(units>>1)-1)/24000.;
            playback=-2;
        }
        if(rate==7)labTime=0.;
    }
#endif
    labOpen(origin,bits,kind,clip,playback,speed,phase);
    if(viewport)labTime=clockTime;
    labCamera(kind,tag,manualYaw);
#ifdef LAB_MENU_CLOCK
    if(finitePass && (anchorCode&64)!=0){
        float a=float(labHeadInt(54)),b=float(labHeadInt(55));
        float progress=clamp((labMenuPhase*65535.-a)/max(1.,b-a),0.,1.);
        float angle=radians(float(labHeadInt(56)-1440))*progress;
        labSwing.xy=mat2(cos(angle),-sin(angle),sin(angle),cos(angle))*labSwing.xy;
    }
#endif
#ifdef LAB_VIEWPORTS
    if(record!=0)labViewport(corner,descriptor,record,code,options);
#endif
}

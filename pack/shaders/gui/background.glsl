vec4 labCard(vec2 pt,vec2 halfSize,vec3 accent,bool portrait){
    vec2 edge=halfSize-abs(pt);
    float d=min(edge.x,edge.y);
    vec3 ink=vec3(.045,.073,.115);
    if((labClip.z>>16)==255)return vec4(d<.65?ink:vec3(.080,.111,.145),1.);
    bool selected=(labStyle.x&16)!=0;
    vec3 gold=vec3(1.,.753,.426);
    vec3 glow=selected?gold:accent;
    vec3 bg=mix(ink,.22*accent+vec3(.052,.072,.094),max(0.,1.-length(pt/halfSize)*.82));
    // Grid cards always cover the inventory slots, including transparent detail views.
    if((labStyle.x&4)!=0)bg=mix(labHead(11).rgb,labHead(12).rgb,.5+labCoord.y);
    if(selected)bg=mix(bg,gold,.15);
    if(d<.67)bg=ink;
    else if(d<1.45 && (portrait||selected))bg=selected?gold:accent*.75;
    else if(d<1.1)bg=mix(ink,glow,.20);
    if((portrait||selected) && d>2. && d<2.7 && max(edge.x,edge.y)<6.)bg=glow;
    if(portrait){
        float r=length(vec2(pt.x,(pt.y+29.)*4.8));
        if(r<18.)bg*=.65;
        if(abs(r-18.)<.8||abs(r-15.)<.55)bg=accent*.85;
    }
    return vec4(bg,1.);
}
vec4 labBackdrop(vec2 pt,float hw,vec3 accent,bool chest){
    vec2 ap=abs(pt);
    vec3 bg=mix(vec3(.032,.060,.101),.245*accent+vec3(.022,.045,.063),max(0.,1.-length(pt)/59.));
    if((labStyle.x&4)!=0)bg=mix(labHead(11).rgb,labHead(12).rgb,.5-pt.y/90.);
    if((labStyle.x&1)!=0){
        float edge=min(hw-ap.x,45.-ap.y);
        if(edge<1.1)bg=vec3(.36,.245,.17);
        if(edge>=1.1 && edge<1.9)bg=vec3(.87,.58,.31);
        vec2 corner=vec2(hw-3.,42.)-ap;
        if(min(corner.x,corner.y)>=0. && min(corner.x,corner.y)<1. && max(corner.x,corner.y)<8.)
            bg=vec3(1.,.78,.45);
        vec2 pixel=floor(pt)+.5;
        if(chest){
            vec2 q=abs(pixel)-vec2(61.,0.);
            float d=abs(q.x)+q.y;
            if(abs(d-7.)<.6 || d<3.1)bg=mix(accent,vec3(.92,.63,.31),step(4.,d));
            if(abs(q.x)<.55 && q.y>10. && q.y<29.)bg=vec3(.29,.41,.4);
            if(abs(q.x)+abs(q.y-32.)<1.6)bg=vec3(.92,.63,.31);
        }
    }
    if((labStyle.x&2)!=0){
        vec2 ground=vec2(pt.x,(pt.y+33.)*4.5);
        float radius=length(ground);
        if(radius<26.) bg*=.68;
        if(abs(radius-26.)<.96||abs(radius-22.)<.7){
            // The mark turns with the model, from the yaw it starts at
            float turn=atan(labSwing.x,labSwing.y)-(labTurned?0.:labHead(14).r*6.283185307);
            bg=accent*(.76+.32*cos(atan(ground.y,ground.x)*3.+turn*3.));
        }
    }
    return vec4(bg,float(labStyle.y)/255.);
}

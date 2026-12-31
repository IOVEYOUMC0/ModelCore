// The model alone. pt is in data units from the centre of the view. rgb is its light, a the share of the backdrop.
// The backdrop is painted afterwards, which keeps its values out of the walk.
vec4 labModel(vec2 pt){
    vec3 eye,right,up;
    labLook(eye,right,up);
    vec3 offset=right*pt.x+up*pt.y,start=labCentre+offset+eye*200.,ray=-eye;
    if(labView>0){
        float distance_=45.*65536./tan(radians(float(labView))*.5)/float(labJoin(labRound(labHead(19))));
        start=labCentre+eye*distance_;
        ray=normalize(offset-eye*distance_);
    }
#ifdef LAB_COMPONENTS
    int effect=int((labWire[1].w>>28)&7u);
#ifdef LAB_MENU_EFFECTS
    if(labViewportActive){
        labSection=labInt(labProfileAt()+7);
        if(effect!=0 && effect!=3 && effect!=6)labSurfaceMode=(labSection>>1)&15;
        labCycle=float((labMore>>6)&15)/16.;
        labSurfaceAlpha=float((labSection>>8)&255)/255.;
        if(labSurfaceMode==6)labSurfaceAlpha=mix(labSurfaceAlpha,1.,.5-.5*cos(6.2831853*labCycle));
        if(labSurfaceMode==8)effect=4;
    }
#endif
    // Only the outline needs neighbours. The effect is flat across the primitive.
    // Take derivatives before the per-fragment box test or any trace can diverge.
    vec3 slope=ray,dx=vec3(0.),dy=vec3(0.);
    if(effect==4 || effect==5){
        if(labView>0)slope=offset-eye*length(start-labCentre);
        dx=right*dFdx(pt.x);
        dy=up*dFdy(pt.y);
    }
#endif
    // Most pixels of a card miss the model
    vec3 inv=labSafeInv(ray),a=(labLow.xyz-start)*inv,b=(labHigh-start)*inv;
    bool miss=max(.01,labMax(min(a,b)))>labMin(max(a,b));
#ifdef LAB_COMPONENTS
    if(effect==6)miss=false;
#ifdef LAB_MENU_EFFECTS
    if(labSurfaceMode==8)miss=false;
#endif
#endif
    if(miss)return vec4(0.,0.,0.,1.);
#ifdef LAB_COMPONENTS
    // A miss needs neither the member table nor the viewport's highlight colour.
    vec3 accent=(labWire[1].w>>31)==0u?vec3(1.,.835,.29):vec3(.1,.95,1.);
    int width=1,flags=0;
#ifdef LAB_VIEWPORTS
    if(effect!=0 && effect!=3 && effect!=6 && labViewportActive){
        width=1+(labMore&3);
        flags=(labMore>>2)&15;
        accent=labTexel(labProfileAt()+3).rgb;
    }
#endif
    if(effect!=0){
        labMask=int((labWire[0].w>>28)|((labWire[1].x>>28)<<4)|((labWire[1].y>>28)<<8));
        labTable=labHeadInt(51);
        labFilter=effect==3?1:0;
    }
#endif
    bool layered=labGlass;
#ifdef LAB_MENU_EFFECTS
    if(labSurfaceMode==3)labFilter=2;
    if(labSurfaceMode==6 || labSurfaceMode==7)layered=true;
#endif
    vec3 sum=vec3(0.);
    float through=1.,near=.01;
    for(int layer=0;layer<(layered?5:1);layer++){
        LabHit hit;
        hit.t=1000.;
#ifdef LAB_COMPONENTS
        if(effect==6){
            // A transient camera-right exploded view, clipped at the portrait edge.
            labFilter=2;
            bool background=labVisible(start,ray,near,hit);
            LabHit foreground;
            foreground.t=hit.t;
            labFilter=1;
            if(labVisible(start-right*12./labFrame.z,ray,near,foreground))hit=foreground;
            else if(!background)break;
        }else
#endif
        {
            bool found=labVisible(start,ray,near,hit);
#ifdef LAB_MENU_EFFECTS
            if(labSurfaceMode==8 && layer==0 && (!found || !labMember(hit.prim))
                && labEdge(start,slope,dx,dy,width,4,found?hit.t:1000.))return vec4(accent,0.);
#endif
            if(!found)break;
        }
        int ref,head;
        vec4 paint=labSurface(hit,ref,head);
        vec3 color=labStudioLight(paint,hit,ref,head,ray,eye,up,right);
#ifdef LAB_COMPONENTS
        if(effect!=0)color=labHighlight(color,hit.prim,layer,effect,flags,width,accent,start,slope,dx,dy);
#endif
        float cover=layered?paint.a:1.;
#ifdef LAB_MENU_EFFECTS
        if((labSurfaceMode==6 || labSurfaceMode==7) && labMember(hit.prim))cover*=labSurfaceAlpha;
#endif
        sum+=through*cover*min(color,vec3(1.));
        through*=1.-cover;
        near=hit.t+.0015;   // less than the step between stacked faces, see _stack in encode.py
        if(through<.02)break;
    }
    return vec4(sum,through);
}

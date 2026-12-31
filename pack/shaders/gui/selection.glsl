#ifdef LAB_MENU_EFFECTS
int labSurfaceMode=0,labSection=0;
float labSurfaceAlpha=1.,labCycle=0.;
// Single model-space plane. Clip the original ray interval so the nearest surviving
// back face or another object remains visible. No artificial cap is drawn.
bool labVisible(vec3 start,vec3 ray,float near,inout LabHit hit){
    int plane=(labSection>>5)&7;
    float far=hit.t;
    if(plane!=0){
        int axis=(plane-1)%3;
        float level=mix(labLow[axis],labHigh[axis],float(labSection>>16)/255.);
        float sign_=plane>3?-1.:1.;
        float distance_=(level-start[axis])*sign_,direction=ray[axis]*sign_;
        if(abs(direction)<.000001){
            if(distance_<0.)return false;
        }else if(direction>0.)far=min(far,distance_/direction);
        else near=max(near,distance_/direction);
        if(far<near)return false;
        hit.t=far;
    }
    return labTrace(start,ray,near,hit) && hit.t<=far;
}
#else
#define labVisible labTrace
#endif
#ifdef LAB_COMPONENTS
// Compare nearest alpha-tested members, never the faster any-hit outline pass.
bool labBoundary(vec3 origin,vec3 direction,vec3 delta,bool perspective,float depth){
    LabHit sampleHit;
    sampleHit.t=1000.;
    if(perspective) direction=normalize(direction+delta);
    else origin+=delta;
    bool found=labVisible(origin,direction,.01,sampleHit);
#ifdef LAB_MENU_EFFECTS
    if(labSurfaceMode==8)return found && sampleHit.t<=depth && labMember(sampleHit.prim);
#endif
    return !found || !labMember(sampleHit.prim);
}
bool labEdge(vec3 start,vec3 slope,vec3 dx,vec3 dy,int width,int directions,float depth){
    for(int i=0;i<width*directions;i++){
        vec3 delta=(i&1)==0?dx:dy;
        if(i%directions>=2)delta=-delta;
        if(labBoundary(start,slope,delta*float(1+i/directions),labView>0,depth))return true;
    }
    return false;
}
// Only the nearest surface contributes the outline. Glass layers still receive material tint.
vec3 labHighlight(vec3 color,int prim,int layer,int effect,int flags,int width,vec3 accent,
                  vec3 start,vec3 slope,vec3 dx,vec3 dy){
    if(effect!=0 && effect!=3 && effect!=6){
        bool member=labMember(prim);
        if(!member && (effect==2 || (flags&4)!=0))color*=.45;
#ifdef LAB_MENU_EFFECTS
        if(labSurfaceMode==8)return color;
        if(member && labSurfaceMode!=0){
            if(labSurfaceMode==1)return mix(color,accent,.45-.35*cos(6.2831853*labCycle));
            if(labSurfaceMode==2){
                float band=fract((labCoord.x-.45*abs(labCoord.y))*.1-labCycle);
                return mix(color,accent,.2+.65*(1.-smoothstep(.02,.24,abs(band-.5))));
            }
            if(labSurfaceMode==4)return max(color,accent*.92);
            if(labSurfaceMode==5)return labCycle<.5?max(color,accent):color;
            if(labSurfaceMode>=6)return color;
        }
#endif
        if(member && (effect==1 || effect==2 || (flags&2)!=0))color=mix(color,accent,.45);
        if(member && layer==0 && (effect==4 || effect==5)){
            int directions=effect==4?4:2;
            if(labEdge(start,slope,dx,dy,width,directions,1000.))color=accent;
        }
    }
    return color;
}
#endif

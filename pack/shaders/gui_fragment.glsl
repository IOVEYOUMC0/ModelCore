layout(location=LAB_LOC_WIRE) flat in uvec4 labWire[5];
#define labTurned ((labWire[3].y&2097152u)!=0u)
#define labAlpha (float((labWire[3].y>>22)&255u)*(1./255.))
#define labStyle ivec2((labWire[3].y>>16)&31u,labMore&255)
#define labView (labExtra&255)
#define labCentre (vec3(labWire[3].x&65535u,labWire[3].x>>16,labWire[3].y&65535u)*(1./512.)-64.)
#define labSwing uintBitsToFloat(uvec3(labWire[3].zw,labWire[4].x))
#define labFrame uintBitsToFloat(labWire[4].yzw)
#include <modelcore:wire.glsl>
#include <modelcore:tile.glsl>
#include <modelcore:pose.glsl>
#include <modelcore:trace.glsl>
#ifdef LAB_VIEWPORTS
#define labViewportActive ((labWire[3].y&(1u<<30))!=0u)
int labProfileAt(){return labHeadInt(53)+1+int(labWire[1].z>>28)*8;}
#endif
// The camera looks along -eye. It never rolls, so right stays level.
void labLook(out vec3 eye,out vec3 right,out vec3 up){
    vec3 s=labSwing;
    float level=sqrt(max(0.,1.-s.z*s.z));
    eye=vec3(s.x*level,s.z,s.y*level);
    right=vec3(s.y,0.,-s.x);
    up=cross(eye,right);
}
#include <modelcore:player.glsl>
#include <modelcore:gui/background.glsl>
vec3 labAccent(){return labHead(10).rgb;}
#include <modelcore:gui/lighting.glsl>
#include <modelcore:gui/selection.glsl>
#include <modelcore:gui/model_fragment.glsl>
vec4 labDraw(){
    labReceive();
    bool person=labTile.w==LAB_SKIN || labTile.w==LAB_OUTFIT;
    if(person)return labPlayer();
    bool grid=labTile.w==LAB_GRID,portrait=grid && (labStyle.x&8)!=0,chest=labTile.w==LAB_CHEST;
    vec2 halfSize=grid?(portrait?vec2(27.,36.):vec2(18.)):vec2(chest?81.:45.,45.);
    vec2 pt=labCoord*halfSize*vec2(2.,-2.);
    bool bare=grid?(labClip.z>>16)==255:labTurned && (labStyle.x&1)!=0 && max(abs(pt.x),abs(pt.y))>43.1;
    vec2 sampleAt=(pt-labFrame.xy)/labFrame.z;
#ifdef LAB_VIEWPORTS
    if(labViewportActive)sampleAt=labCoord;
#endif
    vec4 model=bare?vec4(0.,0.,0.,1.):labModel(sampleAt);
#ifdef LAB_VIEWPORTS
    if((labWire[3].y>>31)!=0u){
        // Draw after tracing, never before derivatives. Tip at the animated bone pivot.
        vec2 p=(sampleAt-labFrame.xy)*labFrame.z;
        float tip=max(abs(p.x)-p.y*.72,p.y-5.);
        float stem=max(abs(p.x)-1.1,abs(p.y-7.)-2.7);
        float d=min(tip,stem);
        if(d<.65)return vec4(d<0.?labTexel(labProfileAt()+3).rgb:vec3(.035),1.);
    }
#endif
    if(model.a<=0.)return vec4(model.rgb,1.);
    vec4 backdrop=vec4(0.);
#ifdef LAB_VIEWPORTS
    if(labViewportActive && (labStyle.x&1)!=0){
        int at=labProfileAt();
        backdrop=vec4(labTexel(at+4).rgb,labTexel(at+5).b);
    }
#endif
    if(grid)backdrop=labCard(pt,halfSize,labAccent(),portrait);
    else if(labTile.w!=LAB_BARE)backdrop=labBackdrop(pt,halfSize.x,labAccent(),chest);
    if(bare)return backdrop;
    float alpha=1.-model.a*(1.-backdrop.a);
    return alpha<=0.?vec4(0.):vec4((model.rgb+model.a*backdrop.a*backdrop.rgb)/alpha,alpha);
}

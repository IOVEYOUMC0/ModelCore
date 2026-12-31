// Carrier for GUI text. Speaks the bindings of entry_text_vertex.glsl, never names of the game.
// 0-2 as in wire.glsl with extra = field of view 8, dial slot+1 4 and more = opacity 8, dial 6
// 3  centre x 16, y 16 | centre z 16, style 5, turned by hand 1, text alpha 8 | sine and cosine of the yaw
// 4  sine of the pitch | offset x, y | GUI pixels per data unit, or the zoom of a player
layout(location=LAB_LOC_WIRE) flat out uvec4 labWire[5];
#define LAB_SEND
#include <modelcore:wire.glsl>
#include <modelcore:tile.glsl>
vec4 labSwing;                  // sine and cosine of the yaw, sine of the pitch, field of view
vec3 labFrame,labCentre;
#ifdef LAB_COMPONENTS
uint labSelection=0u;
#endif
int labFree;                    // the 22 bits of an instance tag, -1 without one
ivec2 labStyle;
float labLens;
#include <modelcore:scene.glsl>
#ifdef LAB_VIEWPORTS
#include <modelcore:pose.glsl>
#include <modelcore:gui_fit.glsl>
int labProfile=-1;
bool labMarker=false,labBackground=false;

#include <modelcore:gui/viewport.glsl>
#endif

#include <modelcore:gui/camera.glsl>
#include <modelcore:gui/player_vertex.glsl>
#include <modelcore:gui/model_vertex.glsl>
void labFindTile(){
    labClip=ivec4(0,0,0,5);
    labData=ivec4(0);
    labArt=ivec2(0);
    labPages=ivec3(0);
    labLow=labSwing=vec4(0.);
    labHigh=labFrame=labCentre=vec3(0.);
    labStyle=ivec2(0);
    labLens=0.;
    labFree=-1;
    labGlass=false;
    ivec2 size = textureSize(LAB_ATLAS, 0);
    if(all(equal(size,ivec2(64)))){
        ivec3 tag = ivec3(round(labColor.rgb*255.));
        // Wardrobe.Look uses 41, PreviewCamera uses 44. labPlayerVertex checks the payload.
        if(tag.r!=41 && tag.r!=44)return;
        // Only the exact face UVs of a player object. The vanilla hat stays untouched.
        vec2 face = labUv*8.-1.;
        ivec2 corner = ivec2(round(face));
        if(any(notEqual(vec2(corner),face)) || any(lessThan(corner,ivec2(0))) ||
           any(greaterThan(corner,ivec2(1)))) return;
        labPlayerVertex(corner,tag,false);
        return;
    }
    // A sprite or a full font tile touches texel boundaries. No reads on ordinary glyphs.
    vec2 edge = labUv*vec2(size);
    ivec2 at = ivec2(round(edge));
    if(any(greaterThan(abs(edge-vec2(at)),vec2(.02))))return;
    if(all(equal(size,ivec2(256)))){
        if((at.x==0 || at.x==256) && (at.y==0 || at.y==256)){
            labTile=ivec4(0,0,8,0);
            bool outfit=all(equal(labBytes(0),ivec3(93,206,154))) && all(equal(labBytes(1),ivec3(211,38,123)));
            labTile=ivec4(0);
            if(outfit)labPlayerVertex(at/256,ivec3(round(labColor.rgb*255.)),true);
        }
        return;
    }
    ivec2 origin,corner;
    int bits;
    if(labCorner(at,origin,bits,corner))labModelVertex(origin,bits,corner);
}
void labCheckTile(){
    labTile=ivec4(0);
    labFindTile();
    for(int i=0;i<5;i++)labWire[i]=uvec4(0u);
    if(labTile.w==0)return;
    labSend(int(labSwing.w),labStyle.y);
#ifdef LAB_COMPONENTS
    // Unused high bits of the atlas/page words. Preserve all vertex locations.
    labWire[0].w|=(labSelection&15u)<<28;
    labWire[1].x|=((labSelection>>4)&15u)<<28;
    labWire[1].y|=((labSelection>>8)&15u)<<28;
    labWire[1].w|=(labSelection>>12)<<28;
#endif
    uvec3 centre=labHalves(labCentre);
    labWire[3]=uvec4(centre.x|centre.y<<16,centre.z|uint(labStyle.x)<<16|(labLens>0.?1u<<21:0u)|uint(labColor.a*255.+.5)<<22,floatBitsToUint(labSwing.xy));
    labWire[4]=uvec4(floatBitsToUint(labSwing.z),floatBitsToUint(labFrame));
#ifdef LAB_VIEWPORTS
    if(labProfile>=0){
        labWire[1].z|=uint(labProfile)<<28;
        labWire[3].y|=1u<<30|(labMarker?1u<<31:0u)|(labBackground?1u<<16:0u);
    }
#endif
}

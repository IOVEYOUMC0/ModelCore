layout(location=13) flat in ivec4 qaGlyph;
layout(location=14) flat in vec4 qaTarget;
layout(location=15) flat in ivec4 qaInfo;
layout(location=16) flat in vec4 qaClock;
layout(location=17) flat in ivec4 qaFace;
layout(location=18) flat in ivec2 qaStamp;
layout(location=19) flat in vec4 qaSecond;
ivec3 labRound(vec3 v){return ivec3(v*255.+.5);}
vec3 qaFetch(ivec2 offset){return texelFetch(LAB_ATLAS,qaGlyph.xy+offset,0).rgb;}
ivec3 qaMeta(int row){return labRound(qaFetch(ivec2(qaStamp.y*2,row)));}
vec3 qaStyle(int n){return qaFetch(ivec2((qaFace.w>>8)*32+n,432));}
ivec3 qaBytes(int n){return labRound(qaStyle(n));}
vec3 qaAccent(){return qaFetch(ivec2(qaStamp.y*2,24));}
float qaStrength(){return float(qaMeta(18).z)/255.;}
// Measurement only. hit.st is an independent face coordinate, not a projected dot.
void qaMarkSurface(LabHit hit,inout vec3 color){
    if(qaInfo.x!=11 || hit.prim!=qaFace.x || (hit.place>>16)!=qaFace.y)return;
    if(length(hit.st)<.70)color=vec3(1.,.015,.77);
}

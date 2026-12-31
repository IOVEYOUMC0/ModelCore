#ifndef LAB_SHARED
layout(location=LAB_LOC_FIRST) in vec4 labFirst[2];
#define LAB_SHARED labFirst[0],labFirst[1]
#endif
layout(location=LAB_LOC_ANCHOR) in vec4 labAnchor[2];
layout(location=LAB_LOC_WIRE) flat in uvec4 labWire[3];
layout(location=LAB_LOC_CAMERA) flat in vec4 labCamera;
#include <modelcore:wire.glsl>
#include <modelcore:tile.glsl>
#include <modelcore:pose.glsl>
#include <modelcore:trace.glsl>
#include <modelcore:world/placement.glsl>
// The cutout pass stores one depth, but can composite surfaces of the same model.
bool labWorld(out vec3 point,out vec4 color){
    point=vec3(0.);color=vec4(0.);
    labReceive();
    mat3 turn;
    vec3 size;
    float hand;
    labBoxLow=labFixed(labRound(labHead(21)),labRound(labHead(22)));
    labBoxHigh=labFixed(labRound(labHead(23)),labRound(labHead(24)));
    vec4 anchor[4]=vec4[4](LAB_SHARED,labAnchor[0],labAnchor[1]);
    labPlacement(anchor,turn,size,hand);
    // The pixel on the wall is exact in both spaces. Distances count from there, so neither a
    // far camera nor a small rounding of the axes moves the picture.
    vec3 place=anchor[0].xyz+anchor[1].xyz+anchor[2].xyz+anchor[3].xyz,spot=vec3(0.);
    for(int i=0;i<4;i++)spot+=anchor[i].w*labBoxCorner(labWall(i));
    bool flat_=(int(labCamera.w)&1)!=0;
    vec3 view=flat_?labCamera.xyz:place-labCamera.xyz;
    float reach=length(view),span=1.5*length(labBoxHigh-labBoxLow);
    view/=reach;
    vec3 ray=(view*turn)/size;
    float unit=length(ray);               // data units per block along this ray
    ray/=unit;
    float back=flat_?span:min(span,reach*unit);
    vec3 start=spot-ray*back;
    float near=flat_?0.:max(0.,back-reach*unit*(1.-.05*gl_FragCoord.w));   // near plane
    LabHit hit;
#ifdef LAB_OUTLINE
    hit.t=back+(hand<0.?span:.5);
    return labTrace(start,ray,near,hit);
#else
    bool layered=labGlass;
    // Preserve ordered coverage against the world and the exact depth of the
    // first layer that crosses it. Never select a model's colour by this test.
    const int bayer[16]=int[16](0,8,2,10,12,4,14,6,3,11,1,9,15,7,13,5);
    ivec2 cell=ivec2(gl_FragCoord.xy)&3;
    float cut=layered?(float(bayer[cell.x+4*cell.y])+.5)/16.:.5;
    float coverage=0.;
    vec3 sum=vec3(0.);
    for(int layer=0;layer<(layered?6:1);layer++){
        hit.t=back+(hand<0.?span:.5);       // a mirrored display shows the near walls
        if(!labTrace(start,ray,near,hit))break;
        int ref,head;
        color=labSurface(hit,ref,head);
#ifndef LAB_DEPTH_ONLY
        // All contributing layers affect RGB, even when a different layer
        // supplies the depth. Only directional light needs the pose again.
        int mode=labSurfaceLighting(head);
        if(mode!=2){
            vec3 normal=vec3(0.);
            if(mode!=1)normal=normalize(turn*(labSurfaceNormal(hit,ray,ref,head)/size));
            color.rgb=labLayerLight(color,normal,mode);
        }
#endif
        if(!layered || (layer==0 && color.a==1.)){
            point=place+view*((hit.t-back)/unit);
            color.a=1.;
            return true;
        }
        float weight=(1.-coverage)*color.a;
        sum+=weight*color.rgb;
        if(coverage<cut && coverage+weight>=cut){
            point=place+view*((hit.t-back)/unit);
#ifdef LAB_DEPTH_ONLY
            return true;
#endif
        }
        coverage+=weight;
        if(coverage>=1.)break;
        near=hit.t+.0015;   // less than the step between stacked faces, see _stack in encode.py
    }
    if(coverage<cut)return false;
    color=vec4(sum/coverage,1.);
    return true;
#endif
}
float labDepth(vec3 point){
    vec4 clip=labProjection*labModelview*vec4(point,1.);
    float z=clip.z/clip.w;
#ifndef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    z=z*.5+.5;
#endif
    return clamp(z,0.,1.);
}

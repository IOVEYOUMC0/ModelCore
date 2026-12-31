    // Native GUI title experiment only. Four tagged runs, normal font baking and fragment sampling.
    // Each run is displaced from its measured advance in the single chest title.
    ivec3 qaTag=ivec3(round(labColor.rgb*255.));
    if(labTile.w==0 && qaTag.r==29 && qaTag.g==101 && qaTag.b>=161 && qaTag.b<=164){
        int row=qaTag.b-161;
        const int advances[4]=int[4](0,27,81,126);
        vec2 offset=vec2(89-advances[row],34+12*row);
        gl_Position=labProjection*labModelview*vec4(labPosition+vec3(offset,0.),1.);
        vertexColor.rgb=row==0?vec3(.45,.96,.88):vec3(.97,.98,1.);
    }

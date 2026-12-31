// Ray material lighting. Emissive faces bypass both ambient and studio lighting.
vec3 labStudioLight(vec4 paint,LabHit hit,int ref,int head,vec3 ray,vec3 eye,vec3 up,vec3 right){
    vec3 color=paint.rgb;
    int lighting=labSurfaceLighting(head);
    if(lighting==1){
        float ambient=float(labRound(labHead(30)).x)*.01;
        color*=vec3(.64,.66,.71)*ambient;
    }else if(lighting!=2){
        vec3 normal=labSurfaceNormal(hit,ray,ref,head);
        ivec3 lamp=labRound(labHead(29));
        vec3 strength=vec3(labRound(labHead(30)))*.01;
        vec3 light=up*1.15-right*.62+eye*.78;
        if(lamp!=ivec3(0)){
            vec3 v=vec3(lamp-128);
            light=right*v.x+up*v.y+eye*v.z;
        }
        float lit=max(0.,dot(normalize(light),normal)),rim=pow(clamp(1.+dot(normal,ray),0.,1.),3.);
        color=color*(vec3(.64,.66,.71)*strength.x+vec3(.55,.53,.49)*lit*strength.y)+labAccent()*.14*rim*strength.z;
    }
    return color;
}

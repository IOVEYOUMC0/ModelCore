// Adventure head and wardrobe glyphs share the same 8px anchor. The RGB tag is
// set only on these two components, never on a whole message or player's name.
void labPlayerVertex(ivec2 corner, ivec3 tag, bool outfit){
    int flags=tag.b;
    float manualYaw=0.;
    if(labCameraTag(tag)){
        if(!labCameraAnchor(tag,corner,true,manualYaw))return;
        flags=((tag.b>>5)&3)|((tag.b&128)>>2);
    }else if(tag.r!=41 || tag.g!=212 || tag.b<128)return;
    float sec = labTime * 1200.;
    bool chest = (flags & 64) != 0;
    int view = (flags >> 2) & 7;
    float yaw = view==0 ? .38 : (view==1 ? 0. : (view==2 ? 1.57079633 :
                (view==3 ? 3.14159265 : sec*.62831853)));
    if(labLens>0.)yaw=manualYaw*6.283185307;
    float pitch = .12;
    labSwing = vec4(sin(yaw), cos(yaw), sin(pitch), 0.);
    labStyle = ivec2(flags & 3, ((flags >> 5) & 1) | (chest ? 2 : 0));
    labFrame = vec3(sin(sec*2.0943951), sin(sec*6.2831853), labLens);
    // Outfit tiles are plain 256px font textures without the two header rows.
    labTile = ivec4(0,0,8,LAB_SKIN);
    if(outfit){
        ivec3 data = labBytes(2), clockData = labBytes(3);
        float duration = max(.01, float(clockData.y+256*clockData.z)*.01);
        int frame = min(clockData.x-1, int(fract(sec/duration)*float(clockData.x)));
        int first = 16+18*data.y, stride = 28+7*data.y;
        if(data.x!=1 || data.y<1 || data.y>96 || clockData.x<1 || clockData.x>120 ||
           first+stride*clockData.x>=256*data.z){
            labTile = ivec4(0);
            return;
        }
        labTile.w = LAB_OUTFIT;
        labData = ivec4(first+stride*frame, data.z, data.y, 0);
    }
    if(labLens>0.)return;
    labCoord = vec2(corner)-.5;
    vec2 span = chest ? vec2(162.,90.) : vec2(124.,116.);
    vec2 offset = labCoord*(span-8.) + vec2(0.,chest ? 53. : 55.);
    gl_Position = labProjection*labModelview*vec4(labPosition+vec3(offset,0.),1.);
}

// One title glyph, no extra varyings. For a viewport, interpolate model coordinates
// directly and reuse the old offsets for the animated pivot in the same space.
int labViewportRecord(ivec2 corner,int units,out int code){
    int width=int(ceil(2./abs(labProjection[0][0])-.001));
    int left=(width-176)/2+7;
    code=int(round(labPosition.x-float(units)/2048.))-8*corner.x-left;
    int table=labHeadInt(53);
    if(code<0 || code>127 || table==0 || (code&15)>=labInt(table))return 0;
    labProfile=code&15;
    return table+1+labProfile*8;
}
void labViewport(ivec2 corner,int descriptor,int at,int code,ivec3 options){
    ivec3 layout_=labBytes(at),extent=labBytes(at+1);
    ivec3 crop=labBytes(at+5);
    vec2 size=vec2(extent.xy-crop.xy-labBytes(at+6).xy);
    vec2 top=labPosition.xy-vec2(corner)*8.+vec2(layout_.xy-128+crop.xy);
    top+=vec2(-fract(labPosition.x)-float(code),12.);
    gl_Position=labProjection*labModelview*vec4(top+vec2(corner)*size,labPosition.z,1.);
    labBackground=crop.z>0;
    labStyle.y=(extent.z-1)|(options.z<<2);
#ifdef LAB_MENU_EFFECTS
    // Ping-pong has been decoded by the vertex stage. Bits 6..9 are available here.
    int speed=labBytes(at+6).z;
    labStyle.y=(labStyle.y&63)|(int(fract(labTime*float(speed*20))*16.)<<6);
#endif
    float weight=smoothstep(0.,7.,float(code>>4));
    int mask=descriptor&4095;
    vec4 bounds,target;
    vec2 pivot,unused;
    bool mark=(options.z&8)!=0;
    bool focused=mask!=0 && (weight>0. || mark) && labFitBounds(mask,target,pivot);
    vec2 available=size-2.*float(layout_.z);
    float zoom=exp2(.5*float(((descriptor>>27)&3)-1));
    bool follow=(labInt(at+7)&1)!=0;
    if(!follow && (options.z&1)!=0 && (weight<1. || !focused) && labFitBounds(0,bounds,unused)){
        vec2 scale=available/max(bounds.zw-bounds.xy,vec2(.001));
        labFrame.z=min(scale.x,scale.y)*zoom;
        labFrame.xy=-.5*(bounds.xy+bounds.zw)*labFrame.z;
    }
    if(focused){
        vec2 scale=available/max(target.zw-target.xy,vec2(.001));
        float fit=min(scale.x,scale.y)*zoom;
        if(follow)fit=labFrame.z;
        labFrame=mix(labFrame,vec3(-(follow?pivot:.5*(target.xy+target.zw))*fit,fit),weight);
        labMarker=mark;
    }
    labFrame.xy+=vec2(options.xy-128)*vec2(1.,-1.);
    labCoord=(labCoord*size*vec2(1.,-1.)-labFrame.xy)/labFrame.z;
    labFrame.xy=labMarker?pivot:vec2(0.);
    if(((descriptor>>12)&7)==6)labFrame.x+=12./labFrame.z;
}

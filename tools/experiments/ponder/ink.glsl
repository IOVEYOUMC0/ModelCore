// Shared mask decoder. The lookup is local to the item sprite. No client font texture is sampled.
const vec3 qaPaper=vec3(.055,.106,.161);
float qaMask(int id,ivec2 p,ivec3 info,int bits){
    int cell=info.z;
    if(id==0 || any(lessThan(p,ivec2(0))) || any(greaterThanEqual(p,ivec2(cell))))return 0.;
    int bit=((id-1)*cell*cell+p.y*cell+p.x)*bits;
    int pixel=bit/24;
    int limit=(1<<bits)-1;
    int word=labJoin(labRound(qaFetch(ivec2(pixel%1024,(info.x+256*info.y)+pixel/1024))));
    return float((word>>(bit%24))&limit)/float(limit);
}
float qaCoverage(int code,vec2 uv,float size,float footprint){
    ivec3 info=qaBytes(13);
    int bits=qaBytes(14).x;
    vec2 q=uv*float(info.z)/size;
    float footprintInTexels=footprint*float(info.z)/size;
    if(bits==1 && footprintInTexels<=1.001 && abs(round(1./footprintInTexels)*footprintInTexels-1.)<.006)
        return qaMask(code,ivec2(floor(q)),info,bits);
    // Area samples prevent 16-row CJK strokes falling through the gaps at GUI scale 1.
    vec2 d=vec2(.25*footprintInTexels);
    return .25*(qaMask(code,ivec2(floor(q-d)),info,bits)+qaMask(code,ivec2(floor(q+d)),info,bits)
               +qaMask(code,ivec2(floor(q+vec2(d.x,-d.y))),info,bits)+qaMask(code,ivec2(floor(q+vec2(-d.x,d.y))),info,bits));
}
vec3 qaLetter(vec3 bg,vec3 fg,int id,vec2 at,float size,float footprint,bool styled){
    if(id<=0)return bg;
    float alpha=styled?qaStyle(4).y:1.;
    if(styled && qaBytes(3).z!=0){
        float shadow=qaCoverage(id,at-vec2(.67),size,footprint);
        bg=mix(bg,qaStyle(7),alpha*shadow);
    }
    return mix(bg,fg,alpha*qaCoverage(id,at,size,footprint));
}
vec3 qaRow(vec3 bg,vec3 fg,int card,int row,vec2 at,int size,float footprint,bool styled){
    if(at.y<0. || at.y>=float(size+1) || at.x<0. || at.x>=162.)return bg;
    ivec2 lut=ivec2((card%6)*162+int(floor(at.x)),512+(card/6)*11+row);
    ivec3 ref=labRound(qaFetch(lut));
    return qaLetter(bg,fg,ref.x+256*ref.y,at-vec2(ref.z,0),float(size),footprint,styled);
}
vec2 qaSlice(vec2 p,vec2 size,vec2 tex,float border){
    vec2 mid=vec2(border)+(p-border)*(tex-2.*border)/(size-2.*border);
    vec2 coord=mix(mid,p,lessThan(p,vec2(border)));
    return mix(coord,tex-(size-p),greaterThanEqual(p,size-border));
}
vec3 qaBackground(vec3 bg,vec2 p,vec2 size){
    float edge=min(min(p.x,p.y),min(size.x-p.x,size.y-p.y));
    ivec3 metrics=qaBytes(1);
    vec3 card=qaStyle(8);
    ivec3 tex=qaBytes(12);
    if(tex.x>0){
        vec2 at=qaSlice(p,size,vec2(tex.xy),float(tex.z));
        ivec2 loc=ivec2((qaFace.w>>8)*32,448)+ivec2(clamp(floor(at),vec2(0.),vec2(tex.xy-1)));
        card=mix(card,qaFetch(loc),qaFetch(loc+ivec2(0,32)).r);
    }
    vec3 rgb=mix(bg,card,qaStyle(4).x);
    if(edge<float(metrics.y))return qaStyle(9);
    float divider=float(metrics.x+qaBytes(0).x)+1.;
    if(min(p.x,size.x-p.x)>float(metrics.x) && p.y>=divider-.5 && p.y<divider+.5)
        return mix(rgb,qaStyle(9),.86);
    return rgb;
}
vec3 qaCaption(vec3 under,vec2 p,int card,vec2 size,float footprint){
    vec3 bg=qaBackground(under,p,size);
    ivec3 text=qaBytes(0);
    float dy=p.y-float(qaBytes(1).x);
    if(dy<float(text.x+2))
        return qaRow(bg,qaStyle(5),card,5,vec2(p.x,dy),text.x,footprint,true);
    dy-=float(text.x+3);
    if(dy<0.)return bg;
    int row=int(dy)/(text.y+text.z);
    if(row>=5)return bg;
    return qaRow(bg,qaStyle(6),card,6+row,vec2(p.x,dy-float(row*(text.y+text.z))),text.y,footprint,true);
}
vec4 qaLiveInk(){
    vec2 uv=labCoord+.5;
    if(qaGlyph.z==2){
        vec2 size=vec2(qaGlyph.w&255,(qaGlyph.w>>8)&255);
        vec2 panel=vec2(qaBytes(2).xy);
        vec2 p=uv*vec2(162.-panel.x,67.)+vec2(0.,12.-panel.y);
        if(any(lessThan(p,vec2(0.))) || any(greaterThanEqual(p,size)))return vec4(qaPaper,1.);
        return vec4(qaBackground(qaPaper,p,size),1.);
    }
    int row=qaInfo.y;
    int code=qaGlyph.w;
    int unique=labJoin(qaBytes(15));
    ivec3 text=qaBytes(0),metrics=qaBytes(1);
    int size=row==0?text.x:text.y;
    int gap=(qaBytes(14).y*size+4)/8+metrics.z;
    bool pair=code>=unique;
    vec2 pos=uv*vec2(size+1+(pair?gap:0),size+1);
    float footprint=max(.001,abs(dFdx(pos.x)));
    int packedCoord=qaStamp.x/(unique+100);
    int y=metrics.x+(row==0?0:text.x+3+(row-1)*(text.y+text.z));
    vec2 q=pos+vec2(packedCoord%80,y);
    if(pair){
        int number=code-unique;
        bool second=pos.x>=float(gap);
        code=labJoin(qaBytes(16))+(second?number%10:number/10);
        if(second)pos.x-=float(gap);
    }
    vec3 bg=qaBytes(12).x!=0?qaBackground(qaPaper,q,vec2(qaBytes(3).xy)):mix(qaPaper,qaStyle(8),qaStyle(4).x);
    vec3 ink=qaLetter(bg,qaStyle(row==0?5:6),code,pos,float(size),footprint,true);
    if(all(equal(ink,bg)))discard;
    return vec4(ink,1.);
}

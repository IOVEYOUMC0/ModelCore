layout(location=13) flat in ivec3 qaMessage;
vec4 qaPaint(){
    int mode=qaMessage.x,word=qaMessage.y;
    vec2 p=labCoord+.5;
    if(mode>=8&&mode<=11){
        int i=word&3;
        vec3 colors[4]=vec3[4](vec3(.9,.15,.1),vec3(.08,.79,.22),vec3(.1,.34,.93),vec3(.95,.73,.15));
        float light=mode==9||mode==10?.25+.75*float(qaMessage.z)/255.:1.;
        if(p.x<.5)return vec4(colors[i]*light,1.);
        return vec4((p.y<.25*float(i+1)?vec3(.98):vec3(.09))*light,1.);
    }
    vec4 sampleColor=labDraw();
    // Machine-readable output of the current draw, not a substitute for the model in the centre.
    if(p.y<2./90.){
        int bitIndex=clamp(int(p.x*30.),0,29);
        int packedWord=word|((mode&31)<<24)|(1<<29);
        return vec4(vec3(((packedWord>>bitIndex)&1)!=0?.98:.04),1.);
    }
    return vec4(mix(vec3(.064,.09,.12),sampleColor.rgb,sampleColor.a),1.);
}

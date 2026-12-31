// Experimental mode 12..75 uses the marker index as game tick modulo 64.
// 24-bit colour carries two 10-bit ordinates, two duration bits and two operation bits.
// The 64-tick wrap fits exactly into the vanilla 24000-tick GameTime period.
if(mode>=12 && mode<76){
    int kind=data>>22;
    int duration=(data>>20)&3;
    float seconds[4]=float[4](1.,2.,4.,10.);
    float rawAge=mod(labTime*24000.-float(mode-12)+64.,64.);
    float age=rawAge>48.?rawAge-64.:rawAge;
    float progress=clamp(age/seconds[duration],0.,1.);
    float start=float(data&1023),end=float((data>>10)&1023);
    float current=start+progress*(mod(end-start+512.,1024.)-512.);
    if(kind==1){
        yaw=radians(270.);
        zoom=mix(start,end,progress)/512.;
    }else{
        yaw=current*(6.283185307/1024.);
        zoom=1.;
    }
    clip=4;
    phase=0.;
    int turn=int(round(fract(yaw/6.283185307)*1024.))&1023;
    int sizeCode=clamp(int(round((zoom-.5)*100.)),0,127);
    data=turn|(sizeCode<<10)|(int(round(progress*127.))<<17);
    mode=12+kind;
}

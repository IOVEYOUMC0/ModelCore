// world.py turns a stretchable proxy by the same matrix.
const mat3 LAB_TILT=mat3(.99013559,.09882867,-.09931975, -.08901303,.99111532,.09882867, .10820443,-.08901303,.99013559);
vec3 labBoxLow,labBoxHigh;      // read by labWorld
int labWall(int slot){return ((labExtra|(labMore<<12))>>(4*slot))&15;}
vec3 labBoxCorner(int bits){
    vec3 side=vec3((bits>>2)&1,(bits>>1)&1,bits&1);
    if((bits&8)==0)return mix(labBoxLow,labBoxHigh,side);
    vec3 half_=.5*(labBoxHigh-labBoxLow);
    return .5*(labBoxLow+labBoxHigh)+LAB_TILT*((2.*side-1.)*(half_*mat3(abs(LAB_TILT[0]),abs(LAB_TILT[1]),abs(LAB_TILT[2]))));
}
mat3 labFrame(vec3 u,vec3 v,float hand){
    vec3 x=normalize(u),y=normalize(v-x*dot(v,x));
    return mat3(x,y,cross(x,y)*hand);
}
// Linear map from data space to the world as turn*diag(size), found from one wall of the proxy.
void labPlacement(vec4 anchor[4],out mat3 turn,out vec3 size,out float hand){
    // Each triangle carries three of the four corners, the fourth keeps weight zero. On an edge
    // one more weight vanishes. There the change towards the next pixel still tells the corner.
    vec3 p[4];
    int missing=0;
    float least=1e9;
    for(int i=0;i<4;i++){
        vec4 a=anchor[i],h=dFdx(a),v=dFdy(a);
        float share=abs(a.w)+abs(h.w)+abs(v.w);
        if(share<least){least=share;missing=i;}
        if(abs(h.w)<abs(v.w))h=v;
        if(abs(a.w)<.5*abs(h.w))a=h;
        p[i]=a.xyz/(a.w==0.?1.:a.w);
    }
    p[missing]=p[missing^1]+p[missing^2]-p[missing^3];
    vec3 u=p[1]-p[0],v=p[2]-p[0],a=labBoxCorner(labWall(0));
    vec3 eu=labBoxCorner(labWall(1))-a,ev=labBoxCorner(labWall(2))-a;
    if((labWall(0)&8)!=0){
        // Three points fix a rotation and three sizes, as long as no box axis is normal to them.
        size=sqrt(max(inverse(transpose(mat3(eu*eu,ev*ev,eu*ev)))*vec3(dot(u,u),dot(v,v),dot(u,v)),1e-12));
        float mean=(size.x+size.y+size.z)/3.;
        if(labMax(abs(size-mean))<.01*mean)size=vec3(sqrt(dot(u,u)/dot(eu,eu)));
    }else{
        // The size across the wall is not visible here, so the display has to scale evenly.
        vec2 s=vec2(length(u)/length(eu),length(v)/length(ev));
        size=vec3(.5*(s.x+s.y));
        size=mix(mix(size,s.xxx,greaterThan(abs(eu),vec3(1e-4))),s.yyy,greaterThan(abs(ev),vec3(1e-4)));
    }
    int facing=int(labCamera.w)>>1;
    vec3 inward=facing==0?vec3(0.):vec3(facing&127,(facing>>7)&127,facing>>14)-64.;
    hand=dot(cross(u,v),inward)*dot(cross(eu,ev),.5*(labBoxLow+labBoxHigh)-a)<0.?-1.:1.;
    turn=labFrame(u,v,hand)*transpose(labFrame(eu*size,ev*size,1.));
}

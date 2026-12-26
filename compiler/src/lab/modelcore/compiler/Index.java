package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** Stable surface-area splits for primitives. Instances and deep nodes use a bounded median split. */
final class Index {
    final double[][] boxes;
    final int[] order;
    final int base,leaf;
    final Tape tape;
    private final int[] sorted,tmp,best;
    private final double[] right;
    private final boolean top;
    private final int limit;
    int depth;
    Index(Tape tape,int base,double[][] boxes,boolean top,int limit) {
        this.tape=tape; this.base=base; this.boxes=boxes;
        this.top=top; this.limit=limit;
        int n=top?0:boxes.length;
        sorted=new int[n]; tmp=new int[n]; best=new int[n]; right=new double[n];
        order=new int[boxes.length]; leaf=top?1:3;
        for(int i=0;i<order.length;i++) order[i]=i;
    }
    int build(double[] bounds,int first) { return split(0,order.length,bounds,first,0); }
    private double key(int id,int axis) { return boxes[id][axis]+boxes[id][axis+3]; }
    private void sort(int lo,int hi,int axis) {
        if(hi-lo<2) return;
        int mid=(lo+hi)>>>1;
        sort(lo,mid,axis);
        sort(mid,hi,axis);
        if(key(sorted[mid-1],axis)<=key(sorted[mid],axis)) return;
        if(hi-lo>1024) Budget.poll();
        int a=lo,b=mid;
        for(int i=lo;i<hi;i++)
            tmp[i]=b==hi || a<mid && key(sorted[a],axis)<=key(sorted[b],axis)?sorted[a++]:sorted[b++];
        System.arraycopy(tmp,lo,sorted,lo,hi-lo);
    }
    private static double area(double[] b) {
        double x=b[3]-b[0],y=b[4]-b[1],z=b[5]-b[2];
        return x*y+y*z+z*x;
    }
    // The shader resolves equal-depth hits by primitive index. Preserve the reference's
    // stable axis ordering, including ties within a leaf. Actual BVH boxes stay conservative.
    private int sweep(int begin,int end) {
        int n=end-begin,cut=0;
        double minimum=Double.POSITIVE_INFINITY,whole=0;
        for(int axis=0;axis<3;axis++) {
            System.arraycopy(order,begin,sorted,0,n);
            sort(0,n,axis);
            double[] suffix=Geometry.empty(),prefix=Geometry.empty();
            for(int i=n-1;i>0;i--) {
                Geometry.union(suffix,boxes[sorted[i]]);
                right[i]=area(suffix)*(n-i);
            }
            boolean improved=false;
            for(int i=1;i<n;i++) {
                Geometry.union(prefix,boxes[sorted[i-1]]);
                double value=area(prefix)*i+right[i];
                if(value<minimum) { minimum=value; cut=i; improved=true; }
            }
            Geometry.union(prefix,boxes[sorted[n-1]]);
            whole=area(prefix);
            if(improved) System.arraycopy(sorted,0,best,0,n);
        }
        if(n<=leaf && whole*n<=minimum+1.2*whole) return -1;
        System.arraycopy(best,0,order,begin,n);
        return begin+cut;
    }
    private void select(int l,int h,int m,int axis) {
        while(l<h) {
            Budget.poll();
            int a=l,b=h;
            double pivot=key(order[(l+h)>>>1],axis);
            while(a<=b) {
                while(key(order[a],axis)<pivot) a++;
                while(key(order[b],axis)>pivot) b--;
                if(a<=b) { int tmp=order[a]; order[a++]=order[b]; order[b--]=tmp; }
            }
            if(m<=b) h=b;
            else if(m>=a) l=a; else break;
        }
    }
    private int split(int begin,int end,double[] root,int first,int level) {
        Budget.poll();
        depth=Math.max(depth,level);
        int length=end-begin;
        int remaining=32-Integer.numberOfLeadingZeros((length-1)/leaf);
        boolean sweep=!top && length>1 && level+remaining<limit;
        int mid=sweep?sweep(begin,end):(begin+end)>>>1;
        if(mid<0 || !sweep && length<=leaf) return length<<16 | (leaf==1?order[begin]:first+begin);
        if(!sweep) {
            double widest=-1; int axis=0;
            for(int k=0;k<3;k++) {
                double lo=Double.POSITIVE_INFINITY,hi=-lo;
                for(int i=begin;i<end;i++) { double v=key(order[i],k); lo=Math.min(lo,v); hi=Math.max(hi,v); }
                if(hi-lo>widest) { widest=hi-lo; axis=k; }
            }
            select(begin,end-1,mid,axis);
        }
        int node=tape.alloc(6);
        for(int j=0;j<2;j++) {
            int a=j==0?begin:mid,b=j==0?mid:end,at=node+3*j;
            double[] range=Geometry.empty();
            for(int i=a;i<b;i++) Geometry.union(range,boxes[order[i]]);
            int ref=split(a,b,root,first,level+1);
            for(int i=0;i<3;i++) {
                double step=255/(root[i+3]-root[i]);
                int low=(int)Math.floor((range[i]-root[i])*step-1e-4);
                int high=(int)Math.ceil((range[i+3]-root[i])*step+1e-4);
                tape.data[at]|=Math.clamp(low,0,255)<<(8*i);
                tape.data[at+1]|=Math.clamp(high,0,255)<<(8*i);
            }
            tape.data[at+2]=ref;
        }
        require((node-base)%6==0 && (node-base)/6<65536,"Invalid BVH address");
        return (node-base)/6;
    }
}

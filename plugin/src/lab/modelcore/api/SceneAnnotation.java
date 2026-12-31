package lab.modelcore.api;

import java.util.Objects;
import java.util.Optional;
import java.util.List;

/** Owner-thread annotation data for read-only views. Local offsets are in scene blocks. */
public record SceneAnnotation(String label,Shape shape,Anchor anchor,double x,double y,double z,
                              double width,double height,boolean foreground) {
    public enum Shape { TEXT, ARROW, BOX }
    public enum Anchor { LOCATOR, MODEL, VIEWPORT }
    public record Region(double left,double top,double right,double bottom,double depth) {}
    /** Logical pixels in the supplied viewport. The screen-space projection is approximate. */
    public record Label(Region box,double anchorX,double anchorY,double lineX,double lineY,boolean clamped) {}
    /**
     * Try the four corners around a projected anchor. Clamp the label to the viewport and omit
     * it if every placement overlaps a reserved region. The caller supplies depth occlusion.
     */
    public Optional<Label> layout(ModelScene.Camera camera,ModelScene.Pose root,BonePoint point,
            double pixelsPerBlock,int viewportWidth,int viewportHeight,boolean occluded,List<Region> reserved) {
        if(!(pixelsPerBlock>0 && Double.isFinite(pixelsPerBlock)) || viewportWidth<=0 || viewportHeight<=0)
            throw new IllegalArgumentException("Viewport");
        if((!foreground && occluded) || width>viewportWidth || height>viewportHeight) return Optional.empty();
        var anchorPoint=projected(camera,root,point,pixelsPerBlock,viewportWidth,viewportHeight);
        if(anchorPoint==null) return Optional.empty();
        double u=Math.clamp(anchorPoint.left,0,viewportWidth),v=Math.clamp(anchorPoint.top,0,viewportHeight);
        for(int corner=0;corner<4;corner++) {
            double x0=u+((corner&1)==0?4:-width-4),y0=v+((corner&2)==0?-height-4:4);
            double left=Math.clamp(x0,0,viewportWidth-width),top=Math.clamp(y0,0,viewportHeight-height);
            var box=new Region(left,top,left+width,top+height,anchorPoint.depth);
            if(reserved.stream().anyMatch(r->r.right>box.left && r.bottom>box.top && r.left<box.right && r.top<box.bottom)) continue;
            return Optional.of(new Label(box,u,v,Math.clamp(u,box.left,box.right),Math.clamp(v,box.top,box.bottom),
                left!=x0 || top!=y0 || u!=anchorPoint.left || v!=anchorPoint.top));
        }
        return Optional.empty();
    }
    public SceneAnnotation {
        Objects.requireNonNull(label); Objects.requireNonNull(anchor); Objects.requireNonNull(shape);
        if(!(width>0 && height>0) || !Double.isFinite(x+y+z+width+height)) throw new IllegalArgumentException("Annotation extent");
    }

    /** Coordinates and extents in final viewport pixels. Pass actual occlusion from the caller if known. */
    public Optional<Region> project(ModelScene.Camera camera,ModelScene.Pose root,BonePoint point,
                                    double pixelsPerBlock,int viewportWidth,int viewportHeight,boolean occluded) {
        if(!(pixelsPerBlock>0 && Double.isFinite(pixelsPerBlock)) || viewportWidth<=0 || viewportHeight<=0)
            throw new IllegalArgumentException("Viewport");
        if(!foreground && occluded) return Optional.empty();
        var anchorPoint=projected(camera,root,point,pixelsPerBlock,viewportWidth,viewportHeight);
        if(anchorPoint==null) return Optional.empty();
        double u=anchorPoint.left,v=anchorPoint.top;
        double l=Math.max(0,u-width*.5),r=Math.min(viewportWidth,u+width*.5);
        double t=Math.max(0,v-height*.5),b=Math.min(viewportHeight,v+height*.5);
        return l<r && t<b?Optional.of(new Region(l,t,r,b,anchorPoint.depth)):Optional.empty();
    }

    private Region projected(ModelScene.Camera camera,ModelScene.Pose root,BonePoint point,
                             double pixelsPerBlock,int viewportWidth,int viewportHeight) {
        double u=x,v=y,depth=z;
        if(anchor!=Anchor.VIEWPORT) {
            if(anchor==Anchor.LOCATOR) {
                if(point==null || !point.valid() || !point.visible()) return null;
                root=root.compose(ModelScene.Pose.anchor(point,1));
            }
            var p=camera.project(root.compose(ModelScene.Pose.at((float)x,(float)y,(float)z,0,1)));
            u=viewportWidth*.5+p.x*pixelsPerBlock;
            v=viewportHeight*.5-p.y*pixelsPerBlock;
            depth=p.z;
        }
        return new Region(u,v,u,v,depth);
    }
}

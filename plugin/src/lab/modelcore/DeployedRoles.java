package lab.modelcore;

import java.io.IOException;
import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.pack.RoleMappings;
import lab.modelcore.pack.TemplateConfig;
import org.joml.Quaterniond;

/** Adapt validated catalog data only. No filesystem access or Bukkit state in role queries. */
final class DeployedRoles {
    private DeployedRoles() {}
    static Optional<ModelRole> resolve(ModelCoreServiceImpl.Snapshot s,String id,TemplateConfig config,
                                        Map<String,?> supplied,boolean points) {
        int index=s.index(id);
        if(index<0) return Optional.empty();
        String model=s.models().get(index).id();
        if(model.endsWith(".native")) {
            var parent=model.substring(0,model.length()-7);
            if(!parent.isEmpty() && s.index(parent)>=0 && s.nativeIndex(parent)==index) model=parent;
        }
        int nativeIndex=s.nativeIndex(model);
        String physical=nativeIndex<0?model:s.models().get(nativeIndex).id();
        var asset=s.build().analyses().get(model);
        var rig=s.build().rigs().get(physical);
        boolean runtime=rig!=null && rig.runtimeAnimation()!=null;
        var mapping=supplied;
        if(mapping==null) {
            if(config==null) return Optional.empty();
            try {
                mapping=config.role(model,asset==null?"":asset.sourceFile());
                if(mapping.isEmpty() && !model.equals(physical))
                    mapping=config.role(physical,asset==null?"":asset.sourceFile());
            } catch(IOException invalid) {
                return Optional.of(new ModelRole(model,physical,"",false,runtime,Map.of(),Map.of(),List.of(),
                    Map.of(),List.of(invalid.getMessage())));
            }
            if(mapping.isEmpty()) return Optional.empty();
        }
        var nodes=new ArrayList<RoleMappings.Node>();
        if(points && rig!=null && rig.controls()!=null)
            for(var n:rig.controls().nodes()) nodes.add(new RoleMappings.Node(n.key(),n.id(),n.name(),n.parent()));
        var clips=new ArrayList<RoleMappings.Clip>();
        var pages=s.build().libraries().getOrDefault(physical,List.of(physical));
        for(var page:pages) {
            var pageRig=s.build().rigs().get(page);
            var source=pageRig==null?null:pageRig.runtimeAnimation();
            for(var clip:s.models().get(s.index(page)).animationInfo()) {
                var markers=new HashMap<String,Double>();
                if(source!=null && clip.index()<source.clips()) {
                    for(var e:source.events(clip.index())) if(e.kind().equals("marker"))
                        markers.merge(e.id(),e.seconds(),Math::min);
                    for(var e:source.controller().markers(clip.name())) if(e.kind().equals("marker"))
                        markers.merge(e.id(),e.seconds(),Math::min);
                }
                clips.add(new RoleMappings.Clip(clip.name(),physical.equals(page)?clip.index():-1,clip.seconds(),markers));
            }
        }
        var result=RoleMappings.resolve(mapping,nodes,clips);
        var slots=new HashMap<String,ModelRole.Slot>();
        result.slots().forEach((name,point)->{
            var r=point.rotation();
            var q=new Quaterniond().rotationXYZ(Math.toRadians(r.get(0)),Math.toRadians(r.get(1)),Math.toRadians(r.get(2)));
            var t=point.offset();
            var placement=new ModelAttachment.Placement(t.get(0),t.get(1),t.get(2),
                new BoneOverride.Rotation(q.x,q.y,q.z,q.w),point.scale(),true,true);
            slots.put(name,new ModelRole.Slot(point.node(),placement));
        });
        var actions=new HashMap<String,ModelRole.Action>();
        result.actions().forEach((name,a)->actions.put(name,new ModelRole.Action(a.clip().name(),a.clip().index(),
            a.clip().seconds(),a.marker(),a.seconds()==null?OptionalDouble.empty():OptionalDouble.of(a.seconds()),a.fallback())));
        var regions=new ArrayList<PartRegion>();
        for(var r:result.regions()) {
            var b=r.bounds();
            regions.add(b.size()==4?PartRegion.sphere(r.id(),r.node(),b.get(0),b.get(1),b.get(2),b.get(3))
                :PartRegion.box(r.id(),r.node(),new BoneBox(b.get(0),b.get(1),b.get(2),b.get(3),b.get(4),b.get(5))));
        }
        var params=new HashMap<String,ModelRole.Parameter>();
        result.parameters().forEach((name,p)->params.put(name,new ModelRole.Parameter(
            ModelRole.Type.valueOf(p.type().toUpperCase(Locale.ROOT)),p.target(),p.layer(),p.priority(),p.menu())));
        return Optional.of(new ModelRole(model,physical,result.role(),result.ready(),runtime,slots,actions,
            regions,params,result.issues()));
    }
}

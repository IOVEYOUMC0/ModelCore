package lab.modelcore.api;

import java.util.*;
import java.util.function.Function;
import lab.modelcore.composer.SceneDocument;
import lab.modelcore.composer.SceneDocument.Event;
import org.joml.Quaternionf;

/**
 * A validated, immutable scene. Own one timeline session and one instance per independent viewer.
 * All generated state is presentational. The caller owns the sink, menus and display handles.
 */
public final class SceneProgram {
    private final SceneDocument document;
    private final SceneTimeline timeline;
    private final ModelScene scene;
    private final Map<String,ModelScene.Asset> assets=new LinkedHashMap<>();
    private final List<Event> prompts;

    /** Compile an offline scene. Call validate against the live catalog before use. */
    public SceneProgram(SceneDocument document) { this(document,id->"offline"); }

    private SceneProgram(SceneDocument document,Function<String,String> revision) {
        this.document=Objects.requireNonNull(document);
        timeline=SceneTimeline.compile(document);
        var nodes=new ArrayList<ModelScene.Node>();
        for(var node:document.nodes().values()) {
            var asset=assets.computeIfAbsent(node.model(),id->new ModelScene.Asset(
                document.id()+"/asset/"+assets.size(),revision.apply(id),ModelScene.Kind.MODEL,id));
            nodes.add(new ModelScene.Node(key(node.key()),node.parent().isEmpty()?"":key(node.parent()),
                asset,ModelScene.Pose.ZERO));
        }
        scene=new ModelScene(nodes);
        prompts=document.events().stream().filter(e->e.action().equals("hint"))
            .sorted(Comparator.comparingInt(Event::tick)).toList();
    }

    /** Owner thread. Resolve all references before replacing a previously published program. */
    public static SceneProgram resolve(ModelCoreService api,SceneDocument document) {
        var versions=new HashMap<String,String>();
        document.validate(id->{
            var model=api.model(id).orElse(null);
            var d=api.details(id).orElse(null);
            if(model==null || d==null) return null;
            versions.put(id,d.resourceVersion());
            var anchors=new HashSet<>(d.components().paths());
            var nodes=new ArrayList<>(d.components().nodes());
            if(d.backend().equals("native")) api.nativeSampler(id).ifPresent(s->nodes.addAll(s.boneNodes()));
            for(var node:nodes) {
                anchors.add(node.key());
                anchors.add(node.name());
                anchors.add(node.id());
            }
            return new SceneDocument.Resource(d.backend(),Set.copyOf(model.animations()),anchors,Set.copyOf(d.menuViewports()));
        });
        return new SceneProgram(document,versions::get);
    }

    /**
     * Resolve and check the chest representation before swapping an active file.
     * Only changes to visibility, selection or focus can change panel validity.
     * An author can use a separate world sink for larger assemblies.
     */
    public static SceneProgram resolveMenu(ModelCoreService api,SceneDocument document) {
        var program=resolve(api,document);
        var details=new HashMap<String,ModelDetails>();
        for(var node:document.nodes().values()) {
            var info=details.computeIfAbsent(node.model(),k->api.details(k).orElseThrow());
            if(!info.supportsGui() || !info.supportsRay() || !info.capabilities().contains("text_image"))
                throw new IllegalArgumentException(document.source()+" $.models."+node.key()+" ("+node.model()
                    +") needs a Ray GUI export, or use a world view");
        }
        program.validatePanels(details::get);
        return program;
    }

    void validatePanels(Function<String,ModelDetails> catalog) {
        var cuts=new TreeSet<Double>();
        cuts.add(0.);
        for(var e:document.events()) switch(e.action()) {
            case "play","style","highlight","show","hide","focus","overview","annotate" -> {
                cuts.add((double)e.tick());
                if(e.action().equals("focus") && e.tick()<document.duration()) cuts.add(e.tick()+.5);
            }
        }
        for(double t:cuts) {
            var s=timeline.sample(t);
            try {
                var first=menu(s,camera(s));
                var pages=new ArrayList<>(first.panels());
                pages.add(first);
                var used=new ArrayList<ModelDetails.MenuRegion>();
                for(var page:pages) {
                    var d=catalog.apply(page.modelId());
                    if(page.phase()>=0 && !d.capabilities().contains("menu_phase"))
                        throw new IllegalArgumentException("rebuild "+page.modelId()+" with menu pose support");
                    int mask=0;
                    if(page.highlight()!=null) {
                        mask=d.components().mask(page.highlight().query());
                        if(mask==0) throw new IllegalArgumentException("empty selection on "+page.modelId());
                    }
                    if(page.viewport()==null) continue;
                    var target=page.viewport().target();
                    if(target!=null) {
                        int selected=d.components().mask(target);
                        if(selected==0 || mask!=0 && selected!=mask)
                            throw new IllegalArgumentException("use one exported group for the arrow, focus and style of "+page.modelId());
                    }
                    if(pages.size()==1) continue;
                    var region=d.menuRegions().get(page.viewport().id());
                    if(region==null || !region.insidePreview() || used.stream().anyMatch(region::overlaps))
                        throw new IllegalArgumentException("choose non-overlapping menu_viewports for "+page.modelId());
                    used.add(region);
                }
            } catch(IllegalArgumentException | IllegalStateException | UnsupportedOperationException bad) {
                throw new IllegalArgumentException(document.source()+" $.timeline tick "+t+" "+bad.getMessage(),bad);
            }
        }
    }
    public boolean current(ModelCoreService api) {
        for(var asset:assets.values()) {
            var d=api.details(asset.resource()).orElse(null);
            if(d==null || !d.resourceVersion().equals(asset.revision())) return false;
        }
        return true;
    }
    public SceneTimeline timeline() { return timeline; }
    public SceneDocument document() { return document; }
    public ModelScene scene() { return scene; }
    public String key(String node) { return document.id()+"/"+node; }

    /** Opt-in one-shot prompts for natural forward advancement only. Never call on seek or replay. */
    public List<Event> prompts(double previous,double current) {
        if(previous>=current || prompts.isEmpty()) return List.of();
        return prompts.stream().filter(p->p.tick()>previous && p.tick()<=current).toList();
    }

    private Event event(SceneTimeline.State state,String channel) {
        int index=(int)state.get(channel,-1);
        return index<0?null:document.events().get(index);
    }

    public String caption(SceneTimeline.State state,Locale locale) {
        var pause=state.waiting()?event(state,"view:wait"):null;
        var title=pause!=null && !pause.fallback().isEmpty()?pause:event(state,"view:caption");
        return title==null?"":title.text(locale);
    }
    public ModelScene.Camera camera(SceneTimeline.State state) {
        var c=document.camera();
        return new ModelScene.Camera(state.get("view:camera0",c.yaw()),state.get("view:camera1",c.pitch()),
            state.get("view:camera2",c.zoom()),0,0);
    }
    public double parameter(SceneTimeline.State state,String node,String key) {
        var spec=document.parameters().get(key);
        if(spec==null || !node.isEmpty() && !document.nodes().containsKey(node))
            throw new IllegalArgumentException("Unknown parameter "+key+" on "+node);
        var global=state.get(SceneDocument.parameterKey("",key),spec.initial());
        return state.get(SceneDocument.parameterKey(node,key),global);
    }
    public record NodeState(ModelScene.Pose local,boolean visible,String clip,double phase,Event style,
                            Event annotation,String item,double focus,String anchor) {
        public Optional<SceneAnnotation> arrow(Locale locale) {
            if(annotation==null) return Optional.empty();
            return Optional.of(new SceneAnnotation(annotation.text(locale),SceneAnnotation.Shape.ARROW,
                annotation.anchor().isEmpty()?SceneAnnotation.Anchor.MODEL:SceneAnnotation.Anchor.LOCATOR,
                0,0,0,48,10,false));
        }
    }

    public NodeState node(SceneTimeline.State s,String id) {
        var node=document.nodes().get(id);
        if(node==null) throw new IllegalArgumentException("Unknown scene node "+id);
        String prefix="scene:"+id+"/";
        var play=event(s,prefix+"play");
        var item=event(s,prefix+"item");
        var focus=event(s,"view:target");
        boolean active=focus!=null && id.equals(focus.target());
        var q=new Quaternionf().rotationXYZ((float)Math.toRadians(s.get(prefix+"rotate0",0)),
            (float)Math.toRadians(s.get(prefix+"rotate1",0)),(float)Math.toRadians(s.get(prefix+"rotate2",0)));
        var pose=new ModelScene.Pose((float)s.get(prefix+"move0",0),(float)s.get(prefix+"move1",0),
            (float)s.get(prefix+"move2",0),q.x,q.y,q.z,q.w,(float)s.get(prefix+"scale",1));
        return new NodeState(pose,s.get(prefix+"visible",node.visible()?1:0)>0,
            play==null?"":play.value(),s.get(prefix+"phase",0),event(s,prefix+"style"),
            event(s,prefix+"annotation"),item==null?"":item.value(),active?s.get("view:focus",0):0,
            active?focus.anchor():"");
    }

    /** Fill an instance from absolute time. Calling flush once delivers changes to all attached views. */
    public void apply(ModelScene.Instance instance,SceneTimeline.State state) {
        for(var n:document.nodes().values()) {
            String id=key(n.key());
            var s=node(state,n.key());
            instance.move(id,s.local());
            instance.visible(id,s.visible());
            var inputs=new LinkedHashMap<String,Double>();
            for(var p:document.parameters().keySet()) inputs.put(p,parameter(state,n.key(),p));
            instance.pose(id,new ModelScene.Sample(assets.get(n.model()),s.clip(),s.phase(),inputs));
            instance.material(id,s.style()==null?"":s.style().value()+"/"+s.style().anchor()+"/"+s.style().color());
        }
    }
    private static Components.Query query(String anchor) {
        return anchor.startsWith("@")?Components.Query.visual(anchor.substring(1)):Components.Query.tree(anchor);
    }

    /** Project one node into a Ray portrait. A compiled viewport supplies the fixed crop and palette. */
    public MenuPreview.Page portrait(SceneTimeline.State s,String id,ModelScene.Camera camera) {
        var n=node(s,id);
        if(!n.visible()) throw new IllegalArgumentException("Hidden portrait "+id);
        var model=document.nodes().get(id);
        String prefix="scene:"+id+"/rotate";
        var view=camera.menu();
        var page=new MenuPreview.Page(model.model()).camera(new MenuPreview.Camera(
            view.yaw()+s.get(prefix+"1",0),Math.clamp(view.pitch()+s.get(prefix+"0",0),-70,70),
            Math.clamp(view.scale()*n.local().scale(),.25,Math.pow(2,1.75)),false));
        if(!n.clip().isEmpty()) page=page.play(n.clip()).pose(n.phase());
        if(!model.viewport().isEmpty()) page=page.viewport(model.viewport());
        var style=n.style();
        if(style!=null && !style.value().equals("none")) {
            int rgb=Integer.parseInt(style.color().substring(1),16);
            var color=(rgb>>16)>(rgb&255)?Components.Color.GOLD:Components.Color.CYAN;
            page=page.highlight(new Components.Highlight(query(style.anchor()),
                Components.Style.valueOf(style.value().toUpperCase(Locale.ROOT)),color,true));
        }
        String arrow=n.annotation()==null?"":n.annotation().anchor();
        if(!n.anchor().isEmpty() && n.focus()>0) {
            if(!arrow.isEmpty() && !query(arrow).equals(query(n.anchor())))
                throw new IllegalArgumentException("Use the same anchor for focus and annotation on "+id);
            page=page.focus(query(n.anchor()),n.focus());
        } else if(!arrow.isEmpty() && page.viewport()!=null) {
            // 'locator: true' in this profile renders an arrow at the animated selection pivot.
            page=page.focus(query(arrow),0);
        }
        if(!n.clip().isEmpty() && (page.viewport()!=null || page.highlight()!=null))
            page=page.clock(new MenuClock(timeline.duration(),0,n.phase(),MenuClock.Rate.PAUSED,0,1,true));
        return page;
    }

    /** Up to four disjoint portraits. For shared depth, compile intersecting nodes in a single asset. */
    public MenuPreview.Page menu(SceneTimeline.State state,ModelScene.Camera camera) {
        var pages=new ArrayList<MenuPreview.Page>();
        for(var n:document.nodes().values()) {
            String id=n.key();
            boolean visible=true;
            for(String k=id;!k.isEmpty();k=document.nodes().get(k).parent()) {
                if(state.get("scene:"+k+"/visible",document.nodes().get(k).visible()?1:0)==0) {
                    visible=false;
                    break;
                }
            }
            if(visible) pages.add(portrait(state,id,camera));
        }
        if(pages.isEmpty()) throw new IllegalStateException("No visible portraits at "+state.tick());
        var first=pages.removeFirst();
        return pages.isEmpty()?first:first.panels(pages.toArray(MenuPreview.Page[]::new));
    }
}

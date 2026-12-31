package lab.modelcore;

import java.util.*;
import lab.modelcore.api.*;
import lab.modelcore.api.MenuPreview.*;
import lab.modelcore.render.menu.MenuCarrier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;

/** Title composition using the existing Ray and grid carriers and optional static bitmap fonts. */
final class MenuRenderer {
    private final ModelCoreServiceImpl.Snapshot snapshot;
    private final Page page;
    private final RenderPlan.Mode mode;
    private Components.Style actualStyle=Components.Style.NONE;
    private ModelDetails.MenuRegion region;
    private final List<String> problems;
    private final Set<String> required=new LinkedHashSet<>();
    private final net.kyori.adventure.text.TextComponent.Builder title=Component.text();

    MenuRenderer(ModelCoreServiceImpl.Snapshot snapshot,Page page) {
        this(snapshot,page,RenderPlan.Mode.QUALITY);
    }
    MenuRenderer(ModelCoreServiceImpl.Snapshot snapshot,Page page,RenderPlan.Mode mode) {
        this.snapshot=snapshot;
        this.page=page;
        this.mode=mode;
        problems=new ArrayList<>(page.limitations());
    }
    Set<String> required() { return Set.copyOf(required); }

    Render render() {
        var appearance=page.appearance();
        if(appearance.constraints()!=null) problems.add("no_native_constraints");
        if(!appearance.nodes().isEmpty()) problems.add("no_node_overrides");
        if(appearance.representation()!=null) problems.add("menu_selects_renderer");
        int left=page.layout()==Layout.LEFT?0:72;
        String selection=appearance.model().isEmpty()?page.modelId():appearance.model();
        String action=appearance.animation().isEmpty()?page.animation():appearance.animation();
        boolean compatible=mode==RenderPlan.Mode.COMPATIBILITY;
        if(compatible) problems.add("manual_compatibility_static_only");
        Mode portrait=draw(selection,action,left-1,0,!compatible && page.strategy()!=Strategy.THUMBNAILS);
        var cards=new ArrayList<Mode>();
        if(!page.panels().isEmpty()) {
            var visible=new ArrayList<ModelDetails.MenuRegion>();
            reserve(visible);
            for(var panel:page.panels()) {
                var nested=new MenuRenderer(snapshot,panel,mode);
                var rendered=nested.render();
                nested.reserve(visible);
                title.append(rendered.title());
                required.addAll(nested.required);
                cards.add(rendered.portrait());
                for(var issue:rendered.limitations()) problems.add("panel"+cards.size()+":"+issue);
            }
        }
        for(int i=0;i<page.choices().size();i++)
            cards.add(draw(page.choices().get(i),"",(left==0?90:0)+36*(i%2)-1,1+i/2,
                page.strategy()==Strategy.ALL_DYNAMIC && mode==RenderPlan.Mode.QUALITY));
        var icons=new LinkedHashMap<String,Integer>();
        for(String name:page.items().keySet()) if(appearance.attachments().getOrDefault(name,true)) {
            if(icons.size()==9) { problems.add("too_many_item_icons"); break; }
            icons.put(name,45+icons.size());
        }
        if(!icons.isEmpty()) problems.add("item_icons_only");
        return new Render(title.build(),portrait,cards,icons,problems,actualStyle);
    }

    private void reserve(List<ModelDetails.MenuRegion> visible) {
        if(region==null) throw new UnsupportedOperationException("Rebuild portraits with menu region metadata");
        if(!region.insidePreview() || visible.stream().anyMatch(region::overlaps))
            throw new IllegalArgumentException("Panels must fit the top five rows without overlap: "+region);
        visible.add(region);
    }

    private Mode draw(String id,String action,int x,int row,boolean dynamic) {
        int index=snapshot.index(id);
        if(index<0) { problems.add("unknown_model:"+id); return Mode.UNAVAILABLE; }
        ModelInfo base=snapshot.models().get(index);
        required.add(base.id());
        var details=snapshot.build().details();
        if(dynamic) {
            var selected=snapshot.clip(base,action);
            boolean frozen=row==0 && page.phase()>=0;
            var info=selected.index()<0?null:details.get(selected.model().id());
            if(selected.index()<0) problems.add("unknown_or_ambiguous_clip:"+action);
            else if(info==null || !info.supportsRay() || !info.supportsGui()
                    || !info.capabilities().contains("text_image") || !ModelImage.supported())
                problems.add("ray_unavailable:"+base.id());
            else if(frozen && !info.capabilities().contains("menu_phase"))
                problems.add("phase_requires_rebuild:"+base.id());
            else {
                required.add(selected.model().id());
                var clock=page.clock();
                Page value=page;
                if(row==0 && clock!=null && !frozen) {
                    double seconds=selected.model().animationInfo(selected.index()).map(AnimationInfo::seconds).orElse(0.);
                    if(!info.capabilities().contains("menu_clock") || !clock.continuous(seconds)
                            || !clock.loop() && (page.viewport()!=null || page.highlight()!=null)) {
                        if(!info.capabilities().contains("menu_phase"))
                            throw new UnsupportedOperationException("Clock needs a rebuilt Ray portrait");
                        problems.add("clock_manual_sample");
                        value=page.pose(clock.phase());
                    }
                }
                var carrier=new MenuCarrier.Encoder(value,problems).encode(selected.model().id(),info,selected.index(),x,row);
                if(row==0 && page.viewport()!=null) region=info.menuRegions().get(page.viewport().id());
                if(row==0) actualStyle=carrier.style();
                x=carrier.x();
                int fraction=carrier.fraction();
                title.append(TooltipRenderer.space(x));
                if(fraction!=0) title.append(TooltipRenderer.fraction(fraction));
                title.append(snapshot.sprites().sprite(selected.model()).color(TextColor.color(carrier.rgb())));
                if(fraction!=0) title.append(TooltipRenderer.fraction(-fraction));
                title.append(TooltipRenderer.space(-x-8));
                return Mode.RAY;
            }
        }
        if(row==0 && page.viewport()!=null && mode!=RenderPlan.Mode.COMPATIBILITY)
            throw new UnsupportedOperationException("Viewport requires dynamic Ray portrait: "+problems);
        if(row==0 && page.highlight()!=null && page.highlight().style()!=Components.Style.NONE && mode!=RenderPlan.Mode.COMPATIBILITY)
            new MenuCarrier.Encoder(page,problems).selectionFailure("selection_requires_dynamic_ray");
        var info=details.get(base.id());
        if(info==null || !info.capabilities().contains("menu_thumbnail")) {
            problems.add("thumbnail_unavailable:"+base.id());
            return Mode.UNAVAILABLE;
        }
        if(row==0) problems.add("fixed_bind_pose:"+base.id());
        var glyph=snapshot.sprites().thumbnail(base,row);
        title.append(TooltipRenderer.space(x).font(glyph.font()))
            .append(glyph)
            .append(TooltipRenderer.space(-x).font(glyph.font()));
        return Mode.THUMBNAIL;
    }
}

package lab.modelcore.api;

import java.util.*;
import net.kyori.adventure.text.Component;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * One private chest page, owned and populated by the caller. Use the Paper primary thread.
 * Redrawing returns a new handle. The previous handle cannot update or close its replacement.
 * Dispatch button actions after the inventory event, capturing the handle for that exact page.
 */
public interface MenuPreview extends AutoCloseable {
    /** A 90px portrait at columns 0..4 or 4..8 with up to four 36px cards opposite. */
    enum Layout { LEFT, RIGHT }
    enum Strategy { ALL_DYNAMIC, THUMBNAILS, SELECTED_DYNAMIC }
    enum Mode { RAY, THUMBNAIL, UNAVAILABLE }

    record Camera(double yaw,double pitch,double scale,boolean spin) {
        public static final Camera FRONT=new Camera(0,10,1,false);
        public static final Camera PRODUCT=new Camera(22.5,30,.84,false);
        public Camera transition(Camera target,double progress) {
            var start=new ModelScene.Camera(yaw,pitch,scale,0,0);
            var end=new ModelScene.Camera(target.yaw,target.pitch,target.scale,0,0);
            return progress==1?target:progress==0?this:start.transition(end,progress).menu();
        }
        public Camera {
            if(!Double.isFinite(yaw) || !(pitch>=-70 && pitch<=70) || !(scale>=.25 && scale<=Math.pow(2,1.75)))
                throw new IllegalArgumentException("Invalid preview camera");
        }
    }

    /**
     * A named layout from the active model's menu_viewports table. Zero focus frames the full model,
     * one frames the target. Intermediate steps blend the two without mutating the base camera.
     * A null target follows the current highlight. A target alone never paints a highlight.
     */
    record Viewport(String id,Components.Query target,double focus) {
        public Viewport(String id) { this(id,null,0); }
        public Viewport {
            if(!Objects.requireNonNull(id).matches("[a-z0-9_.-]{1,48}") || !(focus>=0 && focus<=1))
                throw new IllegalArgumentException("Expected a viewport id and focus between 0 and 1");
        }
    }

    /**
     * Negative one selects client playback. A phase in [0,1] freezes the named action.
     * Item values are snapshots. The first nine visible entries in key order occupy slots 45..53.
     * ViewerAppearance model, clip and equipment visibility are local to this page.
     */
    record Page(String modelId,String animation,double phase,Camera camera,Layout layout,Strategy strategy,
                List<String> choices,ViewerAppearance appearance,Map<String,ItemStack> items,List<String> limitations,
                Components.Highlight highlight,Viewport viewport,MenuClock clock,List<Page> panels) {
        /** Binary-compatible constructor for revision 5. */
        public Page(String modelId,String animation,double phase,Camera camera,Layout layout,Strategy strategy,
                    List<String> choices,ViewerAppearance appearance,Map<String,ItemStack> items,List<String> limitations,
                    Components.Highlight highlight,Viewport viewport) {
            this(modelId,animation,phase,camera,layout,strategy,choices,appearance,items,limitations,highlight,viewport,null,List.of());
        }
        /** Use an immutable clock. A paused clock holds the requested pose. */
        public Page clock(MenuClock value) {
            Objects.requireNonNull(value);
            return new Page(modelId,animation,value.rate()==MenuClock.Rate.PAUSED?value.phase():-1,
                camera,layout,strategy,choices,appearance,items,limitations,highlight,viewport,value,panels);
        }
        /** Explicit phase in [0,1], including both ends of a non-looping motion. */
        public Page pose(double value) {
            if(!(value>=0 && value<=1)) throw new IllegalArgumentException("Phase must be in [0,1]");
            return new Page(modelId,animation,value,camera,layout,strategy,choices,appearance,items,limitations,
                highlight,viewport,null,panels);
        }
        public Page sample(long now) { return clock==null?this:pose(clock.at(now)); }
        /**
         * Extra independent, non-overlapping Ray portraits in title order. Each page
         * needs a named viewport. These do not share a 3D depth buffer.
         */
        public Page panels(Page... extra) {
            return new Page(modelId,animation,phase,camera,layout,strategy,choices,appearance,items,limitations,
                highlight,viewport,clock,List.of(extra));
        }
        /** Replace a single additional panel. The primary portrait and other clocks are unchanged. */
        public Page panel(int index,Page value) {
            var copy=new ArrayList<>(panels);
            copy.set(index,value);
            return panels(copy.toArray(Page[]::new));
        }
        /** Keep the original selection constructor for existing consumers. */
        public Page(String modelId,String animation,double phase,Camera camera,Layout layout,Strategy strategy,
                    List<String> choices,ViewerAppearance appearance,Map<String,ItemStack> items,List<String> limitations,
                    Components.Highlight highlight) {
            this(modelId,animation,phase,camera,layout,strategy,choices,appearance,items,limitations,highlight,null);
        }
        public Page viewport(String id) { return viewport(new Viewport(id)); }
        public Page viewport(Viewport value) {
            return new Page(modelId,animation,phase,camera,layout,strategy,choices,appearance,items,limitations,highlight,value,clock,panels);
        }
        public Page focus(Components.Query target,double amount) {
            if(viewport==null) throw new IllegalStateException("Choose a compiled viewport before focusing");
            return viewport(new Viewport(viewport.id(),target,amount));
        }
        public Page unfocus() { return viewport==null?this:viewport(new Viewport(viewport.id())); }
        /** Binary-compatible constructor for revision 4. */
        public Page(String modelId,String animation,double phase,Camera camera,Layout layout,Strategy strategy,
                    List<String> choices,ViewerAppearance appearance,Map<String,ItemStack> items,List<String> limitations) {
            this(modelId,animation,phase,camera,layout,strategy,choices,appearance,items,limitations,null);
        }
        public Page highlight(Components.Query query,Components.Style style) {
            return highlight(new Components.Highlight(query,style,Components.Color.GOLD,false));
        }
        public Page highlight(Components.Highlight value) {
            return new Page(modelId,animation,phase,camera,layout,strategy,choices,appearance,items,limitations,value,viewport,clock,panels);
        }
        public Page(String modelId) {
            this(modelId,"",-1,Camera.FRONT,Layout.LEFT,Strategy.SELECTED_DYNAMIC,
                List.of(),ViewerAppearance.action(""),Map.of(),List.of());
        }
        public Page {
            modelId=Objects.requireNonNull(modelId).strip();
            animation=Objects.requireNonNull(animation).strip();
            Objects.requireNonNull(camera);
            Objects.requireNonNull(layout);
            Objects.requireNonNull(strategy);
            Objects.requireNonNull(appearance);
            if(modelId.isEmpty() || !(phase==-1 || phase>=0 && phase<=1) || choices.size()>4
                    || choices.stream().anyMatch(String::isBlank) || items.size()>128)
                throw new IllegalArgumentException("Invalid chest preview page");
            choices=List.copyOf(choices);
            panels=List.copyOf(panels);
            if(clock!=null && (clock.rate()==MenuClock.Rate.PAUSED?phase!=clock.phase():phase!=-1))
                throw new IllegalArgumentException("Page and clock disagree");
            if(!panels.isEmpty() && (panels.size()>3 || viewport==null || !choices.isEmpty()
                    || panels.stream().anyMatch(p->p.viewport==null || !p.panels.isEmpty()
                    || !p.choices.isEmpty() || !p.items.isEmpty())))
                throw new IllegalArgumentException("Use 2..4 independent viewport portraits without nested panels or cards");
            items=copy(items);
            limitations=List.copyOf(limitations);
        }
        private static Map<String,ItemStack> copy(Map<String,ItemStack> items) {
            var result=new TreeMap<String,ItemStack>();
            items.forEach((name,item)->result.put(name,item.clone()));
            return Collections.unmodifiableMap(result);
        }
        @Override public Map<String,ItemStack> items() { return copy(items); }
        public Page gallery(Layout side,Strategy mode,List<String> models) {
            return new Page(modelId,animation,phase,camera,side,mode,models,appearance,items,limitations,highlight,viewport,clock,panels);
        }
        public Page camera(Camera value) {
            return new Page(modelId,animation,phase,value,layout,strategy,choices,appearance,items,limitations,highlight,viewport,clock,panels);
        }
        public Page turn(double degrees) {
            return camera(new Camera(camera.yaw()+degrees,camera.pitch(),camera.scale(),false));
        }
        public Page zoom(double factor) {
            if(!(factor>0 && Double.isFinite(factor))) throw new IllegalArgumentException("Invalid zoom");
            return camera(new Camera(camera.yaw(),camera.pitch(),
                Math.clamp(camera.scale()*factor,.25,Math.pow(2,1.75)),camera.spin()));
        }
        public Page play(String clip) {
            var look=new ViewerAppearance(appearance.model(),"",appearance.representation(),
                appearance.nodes(),appearance.attachments(),appearance.constraints());
            return new Page(modelId,clip,-1,camera,layout,strategy,choices,look,items,limitations,highlight,viewport,null,panels);
        }
        public Page tryOn(ViewerAppearance look,Map<String,ItemStack> equipment) {
            return new Page(modelId,animation,phase,camera,layout,strategy,choices,look,equipment,limitations,highlight,viewport,clock,panels);
        }
        /** Visual snapshot only. No world handle, animation event subscription or gameplay callback. */
        public Page frame(ModelParameters.Frame frame) {
            return new Page(frame.modelId(),frame.action(),frame.action().isEmpty()?0:frame.phase(),camera,layout,
                strategy,choices,ViewerAppearance.action(""),frame.items(),frame.limitations(),highlight,viewport,null,panels);
        }
    }

    record Render(Component title,Mode portrait,List<Mode> cards,Map<String,Integer> icons,List<String> limitations,
                  Components.Style actualStyle) {
        public Render(Component title,Mode portrait,List<Mode> cards,Map<String,Integer> icons,List<String> limitations) {
            this(title,portrait,cards,icons,limitations,Components.Style.NONE);
        }
        public Render {
            Objects.requireNonNull(actualStyle);
            cards=List.copyOf(cards);
            icons=Map.copyOf(icons);
            limitations=List.copyOf(limitations);
        }
        public int activePreviews() { return (portrait==Mode.RAY?1:0)+Collections.frequency(cards,Mode.RAY); }
    }
    /** Return a fresh, unopened 54-slot chest using render.title(). Leave render.icons() slots empty. */
    @FunctionalInterface interface Factory { Inventory create(Render render); }

    Page page();
    Render render();
    Inventory inventory();
    boolean isOpen();
    Optional<MenuPreview> update(Page page);
    default Optional<MenuPreview> update(ModelParameters.Frame frame) { return update(page().frame(frame)); }
    default Optional<MenuPreview> turn(double degrees) { return update(page().turn(degrees)); }
    default Optional<MenuPreview> zoom(double factor) { return update(page().zoom(factor)); }
    default Optional<MenuPreview> play(String clip) { return update(page().play(clip)); }
    @Override void close();
}

package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;

/** Plan folding, motion equivalence and the bind frame against the whole library.
 * The encoder and its 16-slot track limit still operate on just one page. */
public final class NativeBank implements AutoCloseable {
    private final Scene source;
    private final Budget budget;
    private Budget.Reservation retained;
    private Map<String,Object> settings;
    private Layout layout;
    private boolean closed;

    /** One worker and one unchanged source. The shared layout never holds the encoder's track buffers. */
    public NativeBank(Scene source,Budget budget) {
        this.source=Objects.requireNonNull(source);
        this.budget=Objects.requireNonNull(budget);
    }

    public Product compile(String id,Map<String,Object> options,boolean sharedAtlas) {
        require(!closed,"Closed Native bank");
        return NativeModel.compile(id,source,options,budget,sharedAtlas,this);
    }

    record Layout(Scene scene,int[] active,NativeMotion.Plan motion,Animation bind,List<Animation> library) {}
    record Page(Layout layout,NativeControls.Plan controls) {}

    Page prepare(Map<String,Object> options,List<Animation> current) {
        require(!closed,"Closed Native bank");
        budget.check();
        var common=new LinkedHashMap<>(options);
        for(String name:List.of("id","clip_page","page_clips")) common.remove(name);
        if(layout!=null) {
            require(options.containsKey("page_clips") && settings.equals(common),
                "Different sources or settings in one Native bank");
            // Global rotations were validated across every page during the first pass.
            // Only the encoder and its control tracks are local to the current page.
            return new Page(layout,NativeControls.plan(source,options,RuntimeAnimation.enabled(options)?layout.library():current));
        }
        if(retained==null) retained=budget.reserve(NativeMotion.skeletonBytes(source));
        var clips=planningClips(source,options,current);
        // A page of static poses is valid when another page supplies the timed motion.
        require(clips.stream().anyMatch(c->c.length>0),"Native motion requires a timed clip");
        var controls=NativeControls.plan(source,options,clips);
        var folded=NativeMotion.fold(source,clips,budget,controls);
        var plan=NativeMotion.plan(folded,options,NativeMotion.Policy.defaults(),budget,true,clips);
        layout=new Layout(folded.scene(),folded.active(),plan,clips.getFirst(),RuntimeAnimation.enabled(options)?clips:List.of());
        settings=common;
        return new Page(layout,controls);
    }

    @Override public void close() {
        if(retained!=null) retained.close();
        layout=null;
        settings=null;
        closed=true;
    }

    static List<Animation> planningClips(Scene scene,Map<String,Object> options,List<Animation> current) {
        if(!options.containsKey("page_clips")) return current;
        var clips=rows(options,"import_clips");
        int size=integer(options.get("clip_page_size"));
        require(size>=1 && size<=16 && clips.size()<=256,"Invalid Native clip library");
        if(clips.size()<=size) return current;
        var plan=new ArrayList<Animation>();
        var page=new LinkedHashMap<>(options);
        for(int start=0;start<clips.size();start+=size) {
            Budget.poll();
            page.put("clip_page",1+start/size);
            page.put("page_clips",clips.subList(start,Math.min(start+size,clips.size())));
            plan.addAll(Animation.selectedMetadata(scene,page));
        }
        return List.copyOf(plan);
    }
}

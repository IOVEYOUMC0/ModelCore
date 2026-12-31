package example;

import java.util.*;
import lab.modelcore.api.*;

/** Shared deterministic score for the precompiled 10-second press demonstration. */
public final class SceneLesson {
    private SceneLesson() {}
    public static final String MODEL="gear_lesson";
    public static final SceneProgram PRESS=read("press");
    public static final SceneProgram KITCHEN=read("kitchen");
    public static final SceneTimeline SCORE=PRESS.timeline();
    public static final ParameterBindings COOKING=ParameterBindings.model("soup_lesson")
        .number("fluid_level",0,1,0,"fraction").number("temperature",20,100,20,"°C")
        .number("pressure",0,120,0,"kPa").choice("cooking_stage","raw","raw","hot","served").build();

    private static SceneProgram read(String name) {
        String path="/scenes/"+name+".json";
        try(var in=SceneLesson.class.getResourceAsStream(path)) {
            if(in==null) throw new IllegalStateException("Missing "+path);
            return new SceneProgram(lab.modelcore.composer.SceneDocument.read(path,in));
        } catch(java.io.IOException e) { throw new IllegalStateException(path,e); }
    }
    public static MenuPreview.Page page(SceneTimeline.State state,double yaw,double scale) {
        return page(PRESS,state,yaw,scale);
    }
    static MenuPreview.Page page(SceneProgram program,SceneTimeline.State state,double yaw,double scale) {
        var camera=new ModelScene.Camera(yaw,program.camera(state).pitch(),scale,0,0)
            .orbit(state.get("lesson:orbit",0));
        return program.menu(state,camera);
    }
    static MenuPreview.Page moving(SceneTimeline.State s,double yaw,double scale,double rate,long gameTick) {
        return moving(PRESS,s,yaw,scale,rate,gameTick);
    }
    static MenuPreview.Page moving(SceneProgram program,SceneTimeline.State s,double yaw,double scale,double rate,long gameTick) {
        var page=page(program,s,yaw,scale);
        if(s.paused() || s.phase()==1 && rate>0 || s.phase()==0 && rate<0) return page;
        var speed=rate==.5?MenuClock.Rate.HALF:rate==1?MenuClock.Rate.NORMAL:rate==2?MenuClock.Rate.DOUBLE:
            rate==-.5?MenuClock.Rate.BACK_HALF:rate==-1?MenuClock.Rate.BACK:MenuClock.Rate.BACK_DOUBLE;
        return page.camera(new MenuPreview.Camera(yaw,program.camera(s).pitch(),scale,true))
            .clock(new MenuClock(program.timeline().duration(),gameTick,s.phase(),speed,0,1,false));
    }
    static MenuPreview.Page sample(String key,String value) {
        var inputs=COOKING.instance();
        if(key.equals("cooking_stage")) {
            inputs.set(key,value);
            return inputs.page().play("lesson").pose(switch(value) {
                case "raw" -> .24;
                case "hot" -> .58;
                default -> .8;
            });
        }
        inputs.set(key,Double.parseDouble(value));
        String clip=switch(key) {
            case "fluid_level" -> "fill";
            case "temperature" -> "heat";
            case "pressure" -> "pressure";
            default -> throw new IllegalArgumentException("Expected fluid_level, temperature, pressure or cooking_stage");
        };
        return inputs.pose(clip,key);
    }
    record WorldNote(String name,PartLabel.Offset offset,String text) {
        static WorldNote parse(String[] args,int start) {
            if(start==args.length) return null;
            String anchor=args[start++];
            var offset=PartLabel.Offset.ZERO;
            if(start<args.length && args[start].equals("--offset")) {
                if(start+4>=args.length) throw new IllegalArgumentException("Expected --offset x y z and a description");
                offset=new PartLabel.Offset(Double.parseDouble(args[start+1]),Double.parseDouble(args[start+2]),
                    Double.parseDouble(args[start+3]));
                start+=4;
            }
            String text=String.join(" ",Arrays.copyOfRange(args,start,args.length));
            if(anchor.isBlank() || text.isBlank() || text.codePointCount(0,text.length())>96 ||
                    text.codePoints().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Expected an anchor and 1 to 96 plain characters for the label");
            return new WorldNote(anchor,offset,text);
        }
    }

    /** Plain text for the title and the pause control. Hidden parents suppress child notes too. */
    record Callout(String title,List<String> lines) {}

    static Callout callout(SceneProgram program,SceneTimeline.State state,Locale locale) {
        String caption=program.caption(state,locale);
        var notes=new LinkedHashSet<String>();
        for(var n:program.document().nodes().values()) {
            var node=program.node(state,n.key());
            if(!node.visible() || node.annotation()==null) continue;
            boolean visible=true;
            for(String parent=n.parent();!parent.isEmpty();parent=program.document().nodes().get(parent).parent())
                if(!program.node(state,parent).visible()) { visible=false; break; }
            String text=node.annotation().text(locale);
            if(visible && !text.isBlank()) notes.add(text);
        }
        if(!caption.isBlank()) notes.add(caption);
        var lines=new ArrayList<String>();
        for(var note:notes) lines.addAll(wrap(note,36));
        String title=String.join(" · ",notes);
        var parts=wrap(title,22);
        return new Callout(parts.isEmpty()?"":parts.getFirst()+(parts.size()>1?"…":""),List.copyOf(lines));
    }

    // Approximate vanilla widths. Never split a Unicode code point or drop the full tooltip.
    private static List<String> wrap(String text,int columns) {
        var result=new ArrayList<String>();
        int start=0,width=0;
        for(int i=0;i<text.length();) {
            int cp=text.codePointAt(i);
            int units=cp<128?1:2;
            if(width+units>columns) {
                result.add(text.substring(start,i));
                start=i;
                width=0;
            }
            width+=units;
            i+=Character.charCount(cp);
        }
        if(start<text.length()) result.add(text.substring(start));
        return result;
    }

    /** One player, one lesson. Clicks run after the inventory event and share a single draw. */
    static final class Input {
        enum Result { QUEUED, CLOSE, CLOSING, FULL, NOT_BUTTON }
        private final byte[] slots=new byte[32];
        private int size;
        private boolean closing;

        Result offer(int slot) {
            if(slot<45 || slot>53) return Result.NOT_BUTTON;
            if(closing) return Result.CLOSING;
            if(slot==53) {
                closing=true;
                size=0;
                return Result.CLOSE;
            }
            if(size==slots.length) return Result.FULL;
            slots[size++]=(byte)slot;
            return Result.QUEUED;
        }
        boolean closing() { return closing; }
        boolean pending() { return size>0; }
        void drain(java.util.function.IntConsumer press) {
            for(int i=0;i<size;i++) press.accept(slots[i]);
            size=0;
        }
    }

    public static String caption(SceneTimeline.State s) {
        return caption(s,false);
    }
    static String caption(SceneTimeline.State s,boolean zh) {
        return PRESS.caption(s,zh?Locale.CHINESE:Locale.ENGLISH);
    }
}

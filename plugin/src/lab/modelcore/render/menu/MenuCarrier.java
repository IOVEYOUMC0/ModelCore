package lab.modelcore.render.menu;

import java.util.List;
import lab.modelcore.GuiTag;
import lab.modelcore.api.*;
import lab.modelcore.api.MenuPreview.*;

/** Wire values for one verified Ray glyph. No inventory or viewer state. */
public record MenuCarrier(int x,int rgb,int fraction,Components.Style style) {
    public static final class Encoder {
        private final Page page;
        private final List<String> problems;
        private Components.Style actualStyle=Components.Style.NONE;

        public Encoder(Page page,List<String> problems) {
            this.page=page;
            this.problems=problems;
        }
        // 31 bits split across RGB (prefix 111) and the existing fractional title advance.
        static int selection(int mask,Components.Highlight effect,int clip,Camera camera,double phase) {
            if(mask<=0 || mask>4095 || clip<0 || clip>15) throw new IllegalArgumentException("Selection out of range");
            return descriptor(mask,effect.style(),effect.color().ordinal(),clip,camera,phase);
        }

        private static int descriptor(int mask,Components.Style style,int flag,int clip,Camera camera,double phase) {
            int yaw=Math.floorMod(Math.round((camera.yaw()%360)*32/360),32);
            int pitch=Math.clamp(Math.round(camera.pitch()/20)+1,0,3);
            int zoom=Math.clamp(Math.round(Math.log(camera.scale())/Math.log(2)*2)+1,0,3);
            int pose=phase<0?0:1+(int)Math.round(phase*2);
            return mask | style.ordinal()<<12 | flag<<15 | clip<<16
                | yaw<<20 | pitch<<25 | zoom<<27 | pose<<29;
        }

        public void selectionFailure(String reason) {
            if(page.highlight().strict()) throw new UnsupportedOperationException(reason);
            problems.add(reason);
        }

        private int viewport(ModelDetails info,int clip) {
            var viewport=page.viewport();
            if(clip<0 || clip>15) throw new IllegalArgumentException("Viewport clip out of range");
            int mask=0;
            var effect=page.highlight();
            if(effect!=null && effect.style()!=Components.Style.NONE) {
                if(!info.capabilities().contains("component_selection")) selectionFailure("selection_requires_component_export");
                else try {
                    mask=info.components().mask(effect.query());
                    if(mask==0) selectionFailure("empty_selection");
                    else actualStyle=effect.style();
                } catch(IllegalArgumentException bad) { selectionFailure(bad.getMessage()); }
            }
            if(viewport.target()!=null) {
                if(!info.capabilities().contains("component_selection"))
                    throw new UnsupportedOperationException("Viewport target requires component export");
                int target=info.components().mask(viewport.target());
                if(target==0) throw new IllegalArgumentException("Empty viewport target");
                if(mask!=0 && target!=mask) throw new UnsupportedOperationException("Focus and highlight require the same component mask");
                mask=target;
            }
            if(mask==0 && viewport.focus()>0) throw new IllegalArgumentException("Missing focus target");
            problems.add("viewport_quantized_camera_profile_color");
            if(page.phase()>=0 && !clock(info)) problems.add("selection_phase_steps_0_50_100");
            return descriptor(mask,actualStyle,page.camera().spin()?1:0,clip,page.camera(),page.phase());
        }

        private boolean clock(ModelDetails info) {
            return page.clock()!=null && info.capabilities().contains("menu_clock");
        }

        // A moving viewport trades multi-group masks for a 6-bit clock offset.
        // Bits 0..3 choose a whole group. Bits 4..20 reuse the old camera layout.
        private MenuCarrier compact(int x,int descriptor,boolean profile) {
            int mask=descriptor&4095;
            if(mask>=2048 || Integer.bitCount(mask)>1) {
                problems.add("clock_manual_sample_multi_group");
                return null;
            }
            int group=mask==0?0:Integer.numberOfTrailingZeros(mask)+1;
            var clock=page.clock();
            boolean paused=clock.rate()==MenuClock.Rate.PAUSED;
            int offset=paused?(int)Math.round(clock.phase()*63):((int)Math.round(clock.intercept()*64)&63);
            int bits=group|((descriptor>>>8)&0x1ffff0)|clock.rate().ordinal()<<21|offset<<24;
            problems.add("clock_phase_6bit");
            return new MenuCarrier(x,0x100000|(bits>>>10),((bits&1023)<<1)|(profile?0:1),actualStyle);
        }

        public MenuCarrier encode(String modelId,ModelDetails info,int clip,int x,int row) {
            if(row!=0) return new MenuCarrier(x,3<<16 | (row==2?4:0)<<8,0,Components.Style.NONE);
            boolean frozen=page.phase()>=0;
            int tag=0;
            int fraction=0;
            var effect=page.highlight();
            if(page.viewport()!=null) {
                int profile=info.menuViewports().indexOf(page.viewport().id());
                if(profile<0) throw new IllegalArgumentException("Unknown viewport "+page.viewport().id()+" for "+modelId);
                int bits=viewport(info,clip);
                tag=0x200000|(bits>>>10);
                fraction=1+2*(bits&1023);
                // The vanilla chest title starts at x=8. Keep all carriers inside the title.
                x=-1+profile+16*(int)Math.round(page.viewport().focus()*7);
                if(clock(info)) {
                    var timed=compact(x,bits,true);
                    if(timed!=null) return timed;
                    return new Encoder(page.pose(page.clock().phase()),problems).encode(modelId,info,clip,x,row);
                }
            } else if(effect!=null && effect.style()!=Components.Style.NONE) {
                if(!info.capabilities().contains("component_selection")) selectionFailure("selection_requires_component_export");
                else try {
                    int mask=info.components().mask(effect.query());
                    if(mask==0) selectionFailure("empty_selection");
                    else {
                        int bits=selection(mask,effect,clip,page.camera(),page.phase());
                        actualStyle=effect.style();
                        tag=0xe00000|(bits>>>10);
                        fraction=1+2*(bits&1023);
                        problems.add("selection_quantized_camera_static_yaw");
                        if(clock(info)) {
                            var timed=compact(x,bits,false);
                            if(timed!=null) return timed;
                            return new Encoder(page.pose(page.clock().phase()),problems).encode(modelId,info,clip,x,row);
                        }
                        if(frozen) problems.add("selection_phase_steps_0_50_100");
                    }
                } catch(IllegalArgumentException bad) { selectionFailure(bad.getMessage()); }
            }
            if(tag==0) {
                var camera=page.camera();
                var gui=new GuiTag(clip,0,0,GuiTag.FULL_SIZE,frozen?7:0,!frozen && camera.spin())
                    .turned(camera.yaw()%360).tilted(camera.pitch()).scaled(camera.scale());
                tag=gui.encode() | (frozen?0x800000:0);
                fraction=frozen?1+2*(int)Math.round(page.phase()*1023):0;
                if(!frozen && clock(info)) {
                    boolean orbit=camera.spin() && !page.clock().loop() && info.capabilities().contains("menu_orbit");
                    if(camera.spin() && !orbit) problems.add("clock_spin_requires_viewport_or_finite_orbit");
                    tag=0xc00000|(gui.encode()&0x3ffff)|page.clock().rate().ordinal()<<18;
                    if(page.clock().loop()) fraction=1+2*((int)Math.round(page.clock().intercept()*1024)&1023);
                    else {
                        // Odd fractions are looping offsets. Nonzero even fractions carry
                        // the low digit of the start tick. Integer advance carries the high digit.
                        int start=page.clock().startTick();
                        fraction=2*(1+start%1023);
                        x=-1+start/1023+(page.layout()==Layout.RIGHT?32:0)+(orbit?64:0);
                    }
                }
            }
            return new MenuCarrier(x,tag,fraction,actualStyle);
        }
    }
}

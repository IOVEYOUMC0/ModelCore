package liveqa;

import com.google.gson.Gson;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import lab.modelcore.api.SceneTimeline;
import lab.modelcore.api.ModelCoreService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.*;
import org.bukkit.inventory.ItemStack;

/** A loopback-only LiveGui experiment, never loaded by the ModelCore plugin. */
public final class LessonPlugin extends LiveGui {
    record Cue(String id,int step,int from,String target,String name,String body,String hint,String companion,String shortText,String style,String localeKey,String liveKey,
               Map<String,String> args,int until) {}
    record Lesson(String id,int duration,int waitAt,int[] keys,List<Cue> cues,
                  String display,int yawStep,int zoomStep) {
        Cue at(int tick) {
            for(int i=cues.size()-1;i>=0;i--)if(cues.get(i).from<=tick)return cues.get(i);
            throw new IllegalStateException("Missing first cue for "+id);
        }
        SceneTimeline timeline(){
            var b=new SceneTimeline.Builder();
            b.parallel(s->s.tween("lesson:progress",0,1,duration,0),s->{
                if(waitAt>0)s.delay(waitAt).await();
            },s->{
                int last=0;
                for(int i=0;i<keys.length;i++){
                    s.delay(keys[i]-last).step("lesson:key_"+i);
                    last=keys[i];
                }
            });
            return b.build();
        }
        int key(int t,int delta){
            int prior=0;
            for(int k:keys) {
                if(delta>0 && k>t)return k;
                if(k<t)prior=k;
            }
            return delta>0?duration:prior;
        }
        int progress(int column){
            if(column==0)return 0;
            if(column==8)return duration;
            return key(1+(int)Math.round(duration*column/8.),-1);
        }
    }
    record Catalog(Map<String,Lesson> lessons,Map<String,Integer> variants,Map<String,TickReference.Target> references,
                   Map<String,Glyphs.Font> fonts,Map<String,Glyphs.Style> styles,String defaultStyle,
                   List<String> locales,Map<String,Map<String,String>> dictionary,Map<String,Set<String>> dynamic,
                   TextBindings.Options placeholders) {}
    private Catalog catalog;
    private final Map<String,SceneTimeline> timelines=new HashMap<>();
    private static final Material[] ICONS={Material.ARROW,Material.SPECTRAL_ARROW,Material.SPYGLASS,Material.CLOCK,
        Material.WRITABLE_BOOK,Material.RED_DYE,Material.LIME_DYE,Material.COMPASS,Material.BARRIER};
    private static final String[] LABELS={"left","turn","zoom","toggle","layout","previous","next","replay","close"};
    private static Component nativeLabel(String key){
        return Component.translatable("modelcore.lesson."+key);
    }
    // An isolated control. Native text is part of the open packet and is fixed for the lifetime of this screen.
    static Component fontControl(){
        var title=Component.empty();
        int n=0;
        for(String line:List.of("输出轮","两轮外啮合，","转向相反。","Gear 2"))
            title=title.append(Component.text(line,TextColor.color(0x1d65a1+n++)));
        return title;
    }
    @Override public void onEnable(){
        try(var r=Files.newBufferedReader(getDataFolder().toPath().resolve("catalog.json"))){
            catalog=new Gson().fromJson(r,Catalog.class);
            catalog.styles.values().forEach(s->Glyphs.validate(catalog.fonts.get(s.font()),s));
            catalog.lessons.forEach((key,lesson)->timelines.put(key,lesson.timeline()));
        }catch(IOException ex){throw new UncheckedIOException(ex);}
        super.onEnable();
    }
    @Override Page pageFor(Audit viewer,String mode) {
        return mode.equals("guide")?new Reader(viewer):null;
    }
    final class Reader implements Page {
        final Audit a;
        Lesson lesson;
        SceneTimeline.Session clock;
        record Update(String title,String text,List<Color> words) {}
        String layout="fixed",previous="",style=null;
        String language;
        boolean autoLanguage=true;
        int languageIndex,nextRefresh=Integer.MAX_VALUE;
        Map<String,String> dictionary;
        final Map<String,TextBindings.Request> requests=new HashMap<>(),scripted=new HashMap<>();
        final TextBindings.Provider provider=new TextBindings.Provider();
        String activeBinding;
        boolean clockBinding;
        final Map<String,Update> messages=new HashMap<>();
        TickReference control;
        int yaw=6,zoom=3,lastSent=-100,turnStart=-1,count=1;
        int pulseEnd=-1, pulseStart=-1;
        boolean reverse,closed;
        Reader(Audit viewer){
            a=viewer;
            selectLanguage("auto");
        }
        void selectLanguage(String name){
            autoLanguage=name.equals("auto");
            String requested=autoLanguage?a.p.locale().toLanguageTag():name;
            language=TextBindings.locale(catalog.locales,requested);
            languageIndex=catalog.locales.indexOf(language);
            dictionary=catalog.dictionary.get(language);
            activeBinding=null;
            nextRefresh=Integer.MAX_VALUE;
            if(lesson!=null){
                messages.keySet().removeIf(id->id.startsWith("fixed/") || requests.containsKey(id));
                scriptBindings();
            }
            a.log("language","requested",requested,"selected",language,"automatic",autoLanguage);
        }
        @Override public void localeChanged(String locale){
            if(autoLanguage && !closed && !TextBindings.locale(catalog.locales,locale).equals(language)){
                selectLanguage(locale);
                autoLanguage=true;
                render(true);
            }
        }
        @Override public void providerDisabled(){
            provider.clear();
            if(nextRefresh!=Integer.MAX_VALUE)nextRefresh=a.t+1;
        }
        void scriptBindings(){
            scripted.clear();
            for(var cue:lesson.cues){
                if(cue.liveKey!=null || catalog.dynamic.get(language).contains(cue.localeKey))
                    scripted.put(cue.id,new TextBindings.Request(Objects.requireNonNullElse(cue.liveKey,cue.localeKey),cue.args));
            }
        }
        void use(String id) {
            if(!timelines.containsKey(id))throw new IllegalArgumentException("Unknown lesson "+id);
            if(clock!=null)clock.close();
            lesson=catalog.lessons.get(id);
            clock=timelines.get(id).play(a.t,false);
            scriptBindings();
            reverse=false;turnStart=-1;messages.clear();requests.clear();control=null;
            nextRefresh=Integer.MAX_VALUE;activeBinding=null;
            layout=lesson.display;style=null;zoom=lesson.zoomStep;yaw=lesson.yawStep;count=1;pulseEnd=-1;
        }
        void hold(int tick) {
            if(tick<0||tick>lesson.duration)throw new IllegalArgumentException("Outside lesson");
            clock.pause(a.t);
            clock.seek(a.t,tick);
            if(clockBinding)activeBinding=null;
        }
        void start(boolean backward) {
            turnStart=-1;reverse=backward;
            clock.rate(a.t,backward?-1:1);
            clock.resume(a.t);
        }
        void orbit(){
            if(turnStart>=0)return;
            if(clock.state().paused())turnStart=a.t;
            else yaw=(yaw+16)&63;
        }
        void mode(String name){
            if(name.contains("@") || lesson.cues.stream().anyMatch(c->!catalog.variants.containsKey(lesson.id+"/"+c.id+"/"+name)))
                throw new IllegalArgumentException("Missing layout "+name);
            layout=name;
            activeBinding=null;nextRefresh=Integer.MAX_VALUE;
            if(!name.equals("runtime"))pulseEnd=-1;
            if(name.equals("meter") && control==null){
                control=new TickReference(getServer().getServicesManager().load(ModelCoreService.class),a);
                for(var cue:lesson.cues)control.prepare(catalog.references.get(lesson.id+"/"+cue.id));
            }
        }
        String styleFor(Cue cue){return style==null?Objects.requireNonNullElse(cue.style,catalog.defaultStyle):style;}
        Update prepare(Cue cue,String title,String text){
            long before=System.nanoTime();
            String selected=styleFor(cue);
            var metrics=catalog.styles.get(selected);
            var font=catalog.fonts.get(metrics.font());
            var encoded=Glyphs.encode(font,metrics,title,text);
            var words=encoded.words(font,metrics);
            long elapsed=System.nanoTime()-before;
            a.log("message","title",title,"text",text,"lines",encoded.rows(),"missing",encoded.missing(),
                "overflow",encoded.clipped(),"words",words.size(),"marks",encoded.marks().size(),
                "width",encoded.width(),"height",encoded.height(),"styleName",selected,"encodeNs",elapsed);
            return new Update(title,text,words);
        }
        void style(String name){
            if(!catalog.styles.containsKey(name) || name.equals("pair"))
                throw new IllegalArgumentException("Unknown single-card style "+name);
            String old=style;
            style=name;
            try{
                var refreshed=new HashMap<String,Update>();
                for(Cue cue:lesson.cues){
                    for(String key:List.of(cue.id,"fixed/"+cue.id)){
                        var v=messages.get(key);
                        if(v!=null)refreshed.put(key,prepare(cue,v.title,v.text));
                    }
                }
                messages.putAll(refreshed);
            }catch(RuntimeException ex){style=old;throw ex;}
            if(!Set.of("fixed","runtime","near","number").contains(layout))mode("fixed");
        }
        String translated(Cue cue,String field,String fallback){
            return dictionary.getOrDefault(cue.localeKey+"."+field,fallback);
        }
        void bind(TextBindings.Request request){
            if(!dictionary.containsKey(request.key()+".body"))
                throw new IllegalArgumentException("Unknown caption key "+request.key());
            var cue=lesson.at((int)clock.state().tick());
            requests.put(cue.id,request);
            messages.remove(cue.id);
            pulseEnd=-1;
            mode("runtime");
        }
        Update resolve(Cue cue,String cacheKey,TextBindings.Request request,int position,boolean playing){
            String part=translated(cue,"name",cue.name);
            var values=new HashMap<String,String>(request.arguments());
            values.put("part",part);
            values.put("player",a.p.getName());
            values.put("step",Integer.toString(cue.step));
            values.put("tick",Integer.toString(position));
            values.put("lesson",lesson.id);
            long before=System.nanoTime();
            var resolver=new TextBindings(catalog.placeholders,values,token->provider.read(a.p,token));
            var shown=resolver.resolve(dictionary,request,part);
            clockBinding=shown.clock();
            nextRefresh=shown.refresh(playing)?a.t+catalog.placeholders.refreshTicks():Integer.MAX_VALUE;
            var old=messages.get(cacheKey);
            boolean changed=old==null || !old.title.equals(shown.title()) || !old.text.equals(shown.body());
            a.log("binding","translation",request.key(),"language",language,"unresolved",shown.unresolved(),
                "changed",changed,"cost",System.nanoTime()-before);
            if(!changed)return old;
            var result=prepare(cue,shown.title(),shown.body());
            messages.put(cacheKey,result);
            return result;
        }
        void note(String text){
            var cue=lesson.at((int)clock.state().tick());
            String[] data=text.split("\\|",2);
            var prepared=prepare(cue,data.length==2?data[0]:translated(cue,"name",cue.name),data[data.length-1]);
            requests.remove(cue.id);
            messages.put(cue.id,prepared);
            mode("runtime");
        }
        @Override public void command(String[] args) {
            boolean open=a.inv==null;
            if(open){
                use(args.length>1?args[1]:"gears");
                boolean nativeTest=args.length>3 && args[3].equals("native");
                if(nativeTest)mode("native");
                a.inv=Bukkit.createInventory(null,54,nativeTest?fontControl():nativeLabel("title"));
                for(int n=0;n<ICONS.length;n++){
                    var button=new ItemStack(ICONS[n]);
                    String label=LABELS[n];
                    button.editMeta(meta->meta.displayName(nativeLabel(label)));
                    a.inv.setItem(45+n,button);
                }
                if(args.length>2)hold(Integer.parseInt(args[2]));
                if(args.length>3)mode(args[3]);
                if(args.length>4)style(args[4]);
            } else {
                a.input=System.nanoTime();
                switch(args[1]){
                    case "use" -> {
                        use(args[2]);
                        if(args.length>3)hold(Integer.parseInt(args[3]));
                        if(args.length>4)mode(args[4]);
                    }
                    case "count" -> {if(layout.equals("native"))count=Math.clamp(Integer.parseInt(args[2]),1,64);}
                    case "seek" -> hold(Integer.parseInt(args[2]));
                    case "play" -> start(false);
                    case "reverse" -> start(true);
                    case "pause" -> clock.pause(a.t);
                    case "mode" -> {
                        if(args[2].equals("native") || layout.equals("native"))
                            throw new IllegalArgumentException("Native titles are fixed at open time");
                        mode(args[2]);
                    }
                    case "style" -> style(args[2]);
                    case "locale" -> selectLanguage(args[2]);
                    case "key" -> bind(TextBindings.Request.command(args));
                    case "pulse" -> {
                        pulseStart=a.t;
                        pulseEnd=a.t+Math.clamp(Integer.parseInt(args[2]),1,600);
                        note("转速 0 RPM\n输出轮 Gear 2");
                    }
                    case "turn" -> orbit();
                    case "camera" -> {turnStart=-1;yaw=Math.floorMod(Integer.parseInt(args[2]),64);zoom=Math.clamp(Integer.parseInt(args[3]),0,7);}
                    case "replay" -> {hold(0);start(false);}
                    case "message" -> {
                        pulseEnd=-1;
                        note(String.join(" ",Arrays.copyOfRange(args,2,args.length)).replace("\\n","\n"));
                    }
                    case "random" -> {
                        pulseEnd=-1;
                        note("转速 "+new Random().nextInt(100,999)+" RPM\n输出轮 Gear "+new Random().nextInt(10,99));
                    }
                    case "status" -> {a.log("status","lesson",lesson.id,"tickValue",clock.state().tick(),"layout",layout,"styleName",style);return;}
                    default -> throw new IllegalArgumentException("Unknown reader action "+args[1]);
                }
            }
            render(true);
            if(open){
                if(a.p.openInventory(a.inv)==null)throw new IllegalStateException("Menu refused");
                a.log("start","start",a.input);
            }
        }
        @Override public void button(int slot,long time){
            a.input=time;
            var s=clock.state();
            int n=(int)s.tick();
            a.log("button","slot",slot,"input",time,"position",n);
            switch(slot){
                case 45 -> {turnStart=-1;yaw=(yaw+48)&63;}
                case 46 -> orbit();
                case 47 -> zoom=zoom==3?5:zoom==5?2:3;
                case 48 -> {
                    if(!s.paused())clock.pause(a.t);
                    else {
                        if(!reverse && n==lesson.duration)hold(0);
                        else if(reverse && n==0)hold(lesson.duration);
                        start(reverse);
                    }
                }
                case 49 -> mode(layout.equals("near")?"fixed":"near");
                case 50,51 -> hold(lesson.key(n,slot==50?-1:1));
                case 52 -> {hold(0);start(false);}
                case 53 -> {a.p.closeInventory();return;}
                default -> {if(slot>=36 && slot<45)hold(lesson.progress(slot-36));else return;}
            }
            render(true);
        }
        @Override public void tick(){
            if(!a.p.isOnline() || a.p.isDead()){a.p.closeInventory();return;}
            if(turnStart>=0 && a.t-turnStart>=11){
                yaw=(yaw+16)&63;
                turnStart=-1;
                render(true);
            }
            boolean pulse=a.t<pulseEnd && a.t>pulseStart;
            if(a.play){
                var state=clock.advance(a.t);
                if((reverse && state.tick()==0) || (!reverse && state.tick()==lesson.duration))clock.pause(a.t);
            }
            if(pulse)note("转速 "+((a.t-pulseStart)*7%1000)+" RPM\n输出轮 Gear 2");
            if(a.play||pulse||a.t>=nextRefresh)render(pulse);
            if(control!=null && layout.equals("meter")){
                var state=clock.state();
                String id=lesson.id+"/"+lesson.at((int)state.tick()).id;
                double angle=yaw*5.625+(turnStart<0?0:Math.clamp(a.t-turnStart-1,0,10)*9.);
                control.sample(catalog.references.get(id),state.phase(),angle,1+.12*(zoom-3),id);
            }
        }
        void render(boolean force){
            var s=clock.state();
            int position=(int)Math.round(s.tick());
            Cue note=lesson.at(position);
            int action=s.paused()?(turnStart<0?0:3):reverse?2:1;
            boolean turning=turnStart>=0 && action==3;
            boolean runtime=layout.equals("runtime");
            boolean changed=false,playing=!s.paused();
            boolean manual=runtime && (requests.containsKey(note.id) || messages.containsKey(note.id));
            var request=manual?requests.get(note.id):runtime || layout.equals("fixed")?scripted.get(note.id):null;
            String cacheKey=!manual && request!=null?"fixed/"+note.id:note.id;
            if(request!=null && position<note.until){
                if(!cacheKey.equals(activeBinding) || a.t>=nextRefresh || (clockBinding && playing!=a.play)){
                    var old=messages.get(cacheKey);
                    changed=resolve(note,cacheKey,request,position,playing)!=old;
                    activeBinding=cacheKey;
                }
            }else{
                activeBinding=null;
                clockBinding=false;
                nextRefresh=Integer.MAX_VALUE;
            }
            var update=(manual || request!=null) && position<note.until?messages.get(cacheKey):null;
            String selected=update!=null?"runtime":runtime?"fixed":layout;
            String key=lesson.id+"/"+note.id+"/"+selected;
            String visualStyle=selected.equals("dual")?"pair":styleFor(note);
            if(!visualStyle.equals(catalog.defaultStyle) && catalog.variants.containsKey(key+"@"+visualStyle))key+="@"+visualStyle;
            if(!force && !changed && key.equals(previous) && playing==a.play && (!playing || a.t-lastSent<8))return;
            long before=System.nanoTime();
            if(!force)a.input=before;
            long at=a.p.getWorld().getGameTime()-(turning?a.t-turnStart-1:0);
            int bits=position|(yaw<<8)|(zoom<<14)|(((int)at&31)<<17)|(action<<22);
            int id=Objects.requireNonNull(catalog.variants.get(key),key);
            var item=new ItemStack(Material.PAPER,layout.equals("native")?count:1);
            item.editMeta(meta->{
                meta.setItemModel(new NamespacedKey("modelcore","lesson/a"+id));
                var cmd=meta.getCustomModelDataComponent();
                var colors=new ArrayList<Color>(catalog.locales.size()+(update==null?0:update.words.size()));
                // Tick 255 is reserved. Inactive language quads never rasterize.
                for(int i=0;i<catalog.locales.size();i++)colors.add(i==languageIndex?Color.fromRGB(bits):Color.WHITE);
                if(update!=null)colors.addAll(update.words);
                cmd.setColors(colors);
                meta.setCustomModelDataComponent(cmd);
                meta.setHideTooltip(true);
            });
            a.inv.setItem(22,item);
            long end=System.nanoTime();
            lastSent=a.t;previous=key;
            a.play=playing;a.seq++;
            a.log("page","lesson",lesson.id,"key",key,"note",note.id,"target",note.target,
                "title",update!=null?update.title:translated(note,"name",note.name),"styleName",visualStyle,"companion",note.companion,
                "language",language,"localeKey",note.localeKey,"activeCue",position<note.until,
                "text",update!=null?update.text:selected.equals("dual")?translated(note,"short",note.shortText):translated(note,"body",note.body),
                "step",note.step,"action",action,
                "data",bits,"variant",id,"position",position,"yaw",yaw*5.625,"zoom",zoom,"waiting",s.waiting(),
                "input",a.input,"begin",before,"end",end,"cost",end-before);
        }
        @Override public void close(){
            if(closed)return;
            closed=true;
            if(clock!=null)clock.close();
            messages.clear();requests.clear();scripted.clear();provider.clear();
            activeBinding=null;nextRefresh=Integer.MAX_VALUE;
            control=null;previous="";turnStart=-1;pulseEnd=-1;style=catalog.defaultStyle;
            a.log("disposed","clockClosed",clock!=null,"labels",0,"style",a.style,"pending",a.pending.size());
        }
    }
}

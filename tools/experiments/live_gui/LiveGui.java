package liveqa;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import lab.modelcore.api.*;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;

/** Isolated loopback experiment for Paper 26.3. No dependency from either published JAR. */
public class LiveGui extends JavaPlugin implements Listener {
    // Optional in-process experiment. The original C and D cases keep their own protocol.
    interface Page extends AutoCloseable {
        void command(String[] args);
        void button(int slot,long time);
        default void localeChanged(String locale){}
        default void providerDisabled(){}
        void tick();
        @Override void close();
    }
    Page pageFor(Audit viewer,String mode) { return null; }
    private static final Gson JSON=new Gson();
    private static final UUID PACK=UUID.fromString("1b00e5e2-d312-43bd-bc85-35ca2b977eaf");
    private static final int SLOT=20;
    private static final int PORT=29739;
    private static final String URL="http://127.0.0.1:"+PORT;
    private static final String[] BUTTONS={"Turn left","Turn right","Zoom","Pause / Play","Outline","Isolate","Change","Reset","Close"};
    private static final Material[] ICONS={Material.ARROW,Material.SPECTRAL_ARROW,Material.SPYGLASS,Material.CLOCK,Material.GLOW_INK_SAC,Material.SHEARS,Material.FEATHER,Material.COMPASS,Material.BARRIER};
    private final Map<UUID,Audit> viewers=new HashMap<>();
    private HttpServer http;
    private ModelCoreService api;
    private Path dir;
    private volatile byte[] archive;
    @Override public void onEnable() {
        try {
            dir=getDataFolder().toPath();
            api=Objects.requireNonNull(getServer().getServicesManager().load(ModelCoreService.class));
            http=HttpServer.create(new InetSocketAddress("127.0.0.1",PORT),0);
            http.createContext("/clock",exchange->{
                byte[] msg=Long.toString(System.nanoTime()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,msg.length);
                try(var out=exchange.getResponseBody()){out.write(msg);}
            });
            http.createContext("/local.zip",exchange->{
                var bytes=archive;
                exchange.getResponseHeaders().set("Content-Type","application/zip");
                exchange.sendResponseHeaders(200,bytes.length);
                try(var out=exchange.getResponseBody()){out.write(bytes);}
            });
            http.start();
            getServer().getPluginManager().registerEvents(this,this);
            getServer().getScheduler().runTaskTimer(this,()->{
                for(var a:List.copyOf(viewers.values()))a.tick();
            },1,1);
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
    @Override public void onDisable() {
        if(http!=null)http.stop(0);
        for(var a:List.copyOf(viewers.values()))a.leave();
        viewers.clear();
    }
    @EventHandler public void joined(PlayerJoinEvent event)throws Exception{
        var p=event.getPlayer();
        if(!p.isOp()||!p.getName().matches("Audit[AB]")||!p.getAddress().getAddress().isLoopbackAddress())return;
        archive=Files.readAllBytes(dir.resolve("live.zip"));
        byte[] hash=MessageDigest.getInstance("SHA-1").digest(archive);
        String id=HexFormat.of().formatHex(hash);
        var a=new Audit(p);
        viewers.put(p.getUniqueId(),a);
        a.log("join","file","live.zip","bytes",archive.length);
        getServer().getScheduler().runTaskLater(this,()->{
            if(viewers.get(p.getUniqueId())==a)p.setResourcePack(PACK,URL+"/local.zip?v="+id,hash,"ModelCore GUI QA",false);
        },5);
    }
    @EventHandler public void loaded(PlayerResourcePackStatusEvent e){
        var a=viewers.get(e.getPlayer().getUniqueId());
        if(a==null||!PACK.equals(e.getID()))return;
        if(e.getStatus()==PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED)
            a.ready=api.confirmPack(a.p,api.resourceVersion().orElseThrow());
        a.log("pack","status",e.getStatus(),"ready",a.ready);
    }
    @EventHandler public void locale(PlayerLocaleChangeEvent e){
        var a=viewers.get(e.getPlayer().getUniqueId());
        if(a!=null && a.page!=null)a.page.localeChanged(e.locale().toLanguageTag());
    }
    @EventHandler public void pluginStopped(org.bukkit.event.server.PluginDisableEvent e){
        if(e.getPlugin().getName().equals("PlaceholderAPI"))
            for(var a:viewers.values())if(a.page!=null)a.page.providerDisabled();
    }
    @EventHandler public void quit(PlayerQuitEvent e){
        var a=viewers.remove(e.getPlayer().getUniqueId());
        if(a!=null)a.leave();
    }
    @EventHandler(priority=EventPriority.MONITOR) public void open(InventoryOpenEvent e){
        var a=viewers.get(e.getPlayer().getUniqueId());
        if(a==null||e.isCancelled())return;
        String stack=StackWalker.getInstance().walk(s->String.join(" > ",s
            .filter(f->!f.getClassName().startsWith("org.bukkit.")&&!f.getClassName().startsWith("net.minecraft."))
            .skip(1).limit(10).map(f->f.getClassName()+"."+f.getMethodName()+":"+f.getLineNumber()).toList()));
        a.generation++;
        a.log("open","inventory",System.identityHashCode(e.getInventory()),"stack",stack);
    }
    @EventHandler public void closed(InventoryCloseEvent e) {
        var a=viewers.get(e.getPlayer().getUniqueId());
        if(a==null)return;
        long start=System.nanoTime();
        boolean own=e.getInventory()==a.inv;
        if(own)a.clear();
        a.log("close","reason",e.getReason(),"inventory",System.identityHashCode(e.getInventory()),"owned",own,
              "cleanup_ns",System.nanoTime()-start,"pending",a.pending.size());
    }
    @EventHandler public void click(InventoryClickEvent e){
        var a=viewers.get(e.getWhoClicked().getUniqueId());
        if(a==null||e.getView().getTopInventory()!=a.inv)return;
        e.setCancelled(true);
        int slot=e.getRawSlot();
        boolean valid=slot>=(a.page==null?45:36)&&slot<54&&e.getClick()==ClickType.LEFT;
        if(valid)a.pending.add(new Click(slot,System.nanoTime()));
        a.log("input","slot",slot,"button",e.getClick(),"valid",valid,"cursor",e.getCursor().getAmount());
    }
    @EventHandler public void drag(InventoryDragEvent e){
        var a=viewers.get(e.getWhoClicked().getUniqueId());
        if(a!=null&&e.getView().getTopInventory()==a.inv){
            e.setCancelled(true);
            a.log("drag","count",e.getRawSlots().size());
        }
    }
    @Override public boolean onCommand(CommandSender sender,Command cmd,String alias,String[] args){
        if(!(sender instanceof Player player)||args.length==0)return false;
        var a=viewers.get(player.getUniqueId());
        if(a==null||!a.ready)return false;
        a.command(args);
        return true;
    }
    private record Click(int slot,long time){}
    private static ItemStack item(Material m,String name){
        var s=new ItemStack(m);
        s.editMeta(meta->meta.displayName(Component.text(name)));
        return s;
    }
    private static ItemStack carrier(String model,int data){
        var s=new ItemStack(Material.PAPER);
        s.editMeta(meta->{
            meta.setItemModel(new NamespacedKey("modelcore","live/"+model));
            var cmd=meta.getCustomModelDataComponent();
            cmd.setColors(List.of(Color.fromRGB(data&0xffffff)));
            meta.setCustomModelDataComponent(cmd);
            meta.setHideTooltip(true);
        });
        return s;
    }
    private static int code(double yaw,double zoom,double phase){
        return Math.floorMod(Math.round(yaw*1024./360),1024)
            |Math.clamp(Math.round((zoom-.5)*100),0,127)<<10
            |Math.clamp(Math.round(phase*127),0,127)<<17;
    }
    final class Audit {
        final Player p;
        final Meter meter;
        final PrintWriter file;
        final ArrayDeque<Click> pending=new ArrayDeque<>();
        int generation,seq,t,style,step,rate,session,period;
        boolean ready,play,fox,full,flag;
        double yaw,zoom,phase;
        long seed,input,epoch;
        String mode="none";
        Inventory inv;
        Page page;
        void clear(){
            inv=null;pending.clear();mode="closed";play=false;style=0;
            if(page!=null){var prior=page;page=null;prior.close();}
        }
        MenuPreview old;
        Random random;
        Audit(Player p)throws IOException{
            this.p=p;
            Path logs=dir.resolve("logs/"+p.getName()+"-"+System.nanoTime());
            Files.createDirectories(logs);
            file=new PrintWriter(Files.newBufferedWriter(logs.resolve("events.jsonl"),StandardOpenOption.CREATE_NEW));
            meter=new Meter(p,logs);
        }
        void log(String event,Object...extra){
            var row=new LinkedHashMap<String,Object>();
            var menu=((CraftPlayer)p).getHandle().containerMenu;
            row.put("ns",System.nanoTime()); row.put("tick",Bukkit.getCurrentTick());row.put("game",p.getWorld().getGameTime());
            row.put("viewer",p.getName());row.put("window",menu.containerId);row.put("state",menu.getStateId());
            row.put("menu",System.identityHashCode(menu));row.put("gen",generation);row.put("session",session);row.put("mode",mode);
            row.put("seq",seq);row.put("t",t);row.put("event",event);
            for(int k=0;k<extra.length;k+=2)row.put((String)extra[k],extra[k+1]);
            file.println(JSON.toJson(row));
        }
        void leave(){
            log("leave","active",inv!=null,"pending",pending.size());
            if(inv!=null)p.closeInventory();
            if(page!=null)clear();
            if(old!=null&&old.isOpen())old.close();
            file.close();meter.close();
        }
        void inventory(){
            var bag=new TreeMap<String,Integer>();
            for(var stack:p.getInventory().getContents())if(stack!=null)
                bag.merge(stack.getType()+"/"+stack.getItemMeta().hashCode(),stack.getAmount(),Integer::sum);
            int drops=p.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class).stream()
                .mapToInt(o->o.getItemStack().getAmount()).sum();
            log("inventory","bag",bag,"cursor",p.getItemOnCursor().getAmount(),"drops",drops,
                "textDisplays",p.getWorld().getEntitiesByClass(org.bukkit.entity.TextDisplay.class).size(),
                "active",inv!=null,"pending",pending.size(),"style",style,"listeners",HandlerList.getRegisteredListeners(LiveGui.this).size(),
                "tasks",Bukkit.getScheduler().getPendingTasks().stream().filter(task->task.getOwner()==LiveGui.this).count());
        }
        void command(String[] args){
            String name=args[0];
            switch(name){
                case "check" -> {inventory();return;}
                case "carry" -> {
                    if(inv!=null && p.getItemOnCursor().getType().isAir()){
                        var bag=p.getInventory();
                        for(int n=0;n<36;n++){
                            var current=bag.getItem(n);
                            if(current!=null && !current.getType().isAir()){
                                bag.setItem(n,null);p.setItemOnCursor(current);
                                log("carry","slot",n,"count",current.getAmount());return;
                            }
                        }
                    }
                    return;
                }
                case "set" -> {if(inv!=null){input=System.nanoTime();
                    yaw=Double.parseDouble(args[1]);zoom=Double.parseDouble(args[2]);
                    phase=Double.parseDouble(args[3]);render(args[4],code(yaw,zoom,phase));}return;}
                case "mark" -> {log("mark","tag",args[1]);return;}
                case "hold" -> {if(inv!=null){mode="hold";play=false;}return;}
            }
            if(page!=null && name.equals("guide")){page.command(args);return;}
            if(inv!=null || old!=null&&old.isOpen())p.closeInventory();
            session++;old=null;t=seq=step=style=0;mode=name;
            input=System.nanoTime();yaw=33.75;zoom=1;phase=0;fox=play=flag=false;
            page=pageFor(this,name);
            if(page!=null){
                try {page.command(args);}
                catch(RuntimeException failure){clear();throw failure;}
                return;
            }
            full=name.equals("full");rate=args.length>1?Integer.parseInt(args[1]):20;
            Inventory chest=Bukkit.createInventory(null,54,Component.text("Live QA"));
            for(int j=0;j<9;j++)chest.setItem(45+j,item(ICONS[j],BUTTONS[j]));
            if(name.startsWith("old")||name.equals("r0")||name.equals("text")||name.equals("caption")){
                var page=page();
                old=api.openMenuPreview(LiveGui.this,p,page,(player,id)->true,r->{
                    var bag=Bukkit.createInventory(null,54,r.title().append(Component.text((mode.equals("text")||mode.equals("caption"))?"Step "+t:"Live QA")));
                    bag.setContents(chest.getContents());return bag;
                }).orElseThrow();
            }else{
                inv=chest;
                inv.setItem(SLOT,name.equals("plain")?new ItemStack(Material.COAL):carrier(name.equals("probe")||full?"probe":"rover",code(yaw,zoom,phase)));
                if(p.openInventory(inv)==null)throw new IllegalStateException("open failed");
            }
            log("start","rate",rate,"start",input);
            epoch=System.nanoTime();
        }
        MenuPreview.Page page(){
            var page=new MenuPreview.Page("trail_rover").camera(new MenuPreview.Camera(yaw,20,zoom,false));
            return mode.equals("oldplay")?page:page.pose(phase);
        }
        void render(String model,int data){
            long began=System.nanoTime();
            inv.setItem(SLOT,carrier(model,data));
            if(full)p.updateInventory();
            sent(model,data,began);
        }
        void sent(String model,int data,long began){
            long end=System.nanoTime();
            seq++;
            log("update","model",model,"data",data,"yaw",yaw,"zoom",zoom,"phase",phase,"style",style,"play",play,
                "input",input,"begin",began,"end",end,"cost",end-began);
        }
        void draw(){render(fox?"fox":style==1?"outline":style==2?"isolate":"rover",code(yaw,zoom,phase));}
        void button(Click click){
            input=click.time;
            switch(click.slot){
                case 45 -> yaw-=12;
                case 46 -> yaw+=12;
                case 47 -> zoom=zoom>=1.3?.7:zoom+.15;
                case 48 -> play=!play;
                case 49 -> style=style==1?0:1;
                case 50 -> style=style==2?0:2;
                case 51 -> {fox=!fox;play=false;phase=0;style=0;}
                case 52 -> {fox=play=false;phase=0;zoom=1;yaw=33.75;style=0;}
                case 53 -> {log("button","slot",click.slot,"input",input);p.closeInventory();return;}
            }
            log("button","slot",click.slot,"input",input,"play",play,"fox",fox);
            draw();
        }
        void tick(){
            meter.sample();
            if((Bukkit.getCurrentTick()&15)==0)file.flush();
            if(inv==null&&(old==null||!old.isOpen()))return;
            if(inv!=null&&p.getOpenInventory().getTopInventory()!=inv){log("invalid");clear();return;}
            t++;
            if(page!=null){
                while(page!=null && !pending.isEmpty()){
                    Click c=pending.remove();
                    page.button(c.slot,c.time);
                }
                if(page!=null)page.tick();
                return;
            }
            if(t==4){
                seed=System.nanoTime()^UUID.randomUUID().getLeastSignificantBits();
                random=new Random(seed);
                log("seed","seed",seed);
            }
            while(inv!=null&&!pending.isEmpty())button(pending.remove());
            input=System.nanoTime();
            if(inv!=null&&play){phase=(phase+.05)%1;draw();}
            if(t==601||t==1200)log("timer");
            switch(mode){
                case "scripted" -> {
                    if(t>=20 && t<=40 && t%5==0){yaw+=30;draw();}
                }
                case "r0","plain" -> {
                    if(t<=600 && t%4==0){
                        long start=System.nanoTime();
                        var holding=mode.equals("r0")?old.inventory():inv;
                        holding.setItem(33,new ItemStack((t/4)%2==1?Material.DIAMOND:Material.EMERALD));
                        sent("ordinary",0,start);
                    }
                }
                case "oldturn","motion" -> {
                    if(t>20 && t<=620 && (t-21)%(20/rate)==0){
                        yaw=33.75+((t-21)*5.625)%360;
                        if(mode.equals("oldturn")){
                            long start=System.nanoTime();
                            old=old.update(page()).orElseThrow();
                            sent("title",code(yaw,zoom,0),start);
                        }else draw();
                    }
                }
                case "probe","full" -> {
                    if(t==10)render("constant",0);
                    if(t==30)render("clock",0);
                    if(t==70)render("clock_animated",0);
                    if(t>=110&&t<190&&t%10==0){
                        if(step%4==0)period=random.nextInt(4);
                        render("probe",(period+(step++%4)*3)%4);
                    }
                }
                case "script" -> script();
                case "latency" -> {
                    if(t>=20 && t<20+rate*6 && (t-20)%6==0){
                        yaw=(yaw+35+random.nextDouble()*280)%360;
                        zoom=.74+.52*random.nextDouble();draw();
                    }
                }
                case "caption" -> {
                    if(t==20 || t==60 || t==100){
                        long begin=System.nanoTime();
                        old=api.openMenuPreview(LiveGui.this,p,page(),(player,id)->true,r->
                            Bukkit.createInventory(null,54,r.title().append(Component.text("Step "+t)))).orElseThrow();
                        sent("caption",t,begin);
                    }
                }
                case "interpolated","keys","steps","reversal","stutter" -> transition();
                case "overlap" -> {
                    // The first D trial lost most of every 1-tick segment while waiting for its start.
                    // Include the last two intervals in the same message. No prediction of a future target.
                    int k=t-21;
                    if(k>=0 && k<600)animate(33.75+Math.max(0,k-2)*5.625,33.75+k*5.625,2,false,0);
                    if(k==614){yaw=(33.75+599*5.625)%360;draw();}
                }
                case "wrap" -> {
                    long time=p.getWorld().getGameTime()%24000;
                    if(time==23994){animate(33.75,123.75,10,false,0);flag=true;}
                    if(flag && time==10){yaw=123.75;draw();flag=false;}
                }
                case "phasehold" -> {
                    // A side view makes the moving door visible. Rebase the epoch when changing direction.
                    yaw=270;
                    if(t==8){phase=0;draw();}
                    if(t==20)timedDoor(false,0);
                    if(t==38)timedDoor(true,18);
                    if(t==48){phase=.2;draw();}
                    if(t==68)timedDoor(false,8);
                    if(t==90){phase=.75;draw();}
                }
                case "text" -> {
                    if(t==20 || t==60 || t==100){
                        long begin=System.nanoTime();
                        old=old.update(page()).orElseThrow();
                        sent("caption",t,begin);
                    }
                }
                case "lesson" -> {
                    if(t==20||t==60||t==100||t==140){
                        phase=t==60?.3:.5;
                        yaw=22.5;
                        render("press",code(yaw,1,phase));
                        if(t>100 || rate==1)inv.setItem(34,item(t==60?Material.COPPER_INGOT:Material.PISTON,t==60?"Gears":"Ram"));
                    }
                }
                case "local" -> {
                    if(t==20 || t==62 || t==104){
                        phase=p.getWorld().getGameTime()%128/127.;
                        render(t==20?"forward":t==62?"reverse":"forward",code(yaw,zoom,phase));
                    }
                    if(t==88){phase=.5;draw();}
                }
            }
        }
        void timedDoor(boolean backward,int frame){
            int elapsed=backward?40-frame:frame;
            int start=Math.floorMod(p.getWorld().getGameTime()%24000-elapsed,128);
            phase=frame/40.;
            render(backward?"reverse":"forward",code(yaw,zoom,start/127.));
        }
        int angle(double degrees){ return Math.floorMod(Math.round(degrees*1024/360.),1024); }
        void animate(double from,double to,int duration,boolean scale,int ahead){
            int start=(int)((p.getWorld().getGameTime()+ahead)&63);
            int type=scale?1:0;
            int length=switch(duration){case 1->0;case 2->1;case 4->2;case 10->3;default->throw new IllegalArgumentException();};
            int a=scale?(int)Math.round(from*512):angle(from);
            int b=scale?(int)Math.round(to*512):angle(to);
            int bits=a|(b<<10)|(length<<20)|(type<<22);
            yaw=scale?270:to; zoom=scale?to:1;
            render("blend_"+start,bits);
            log("transition","from",from,"to",to,"scale",scale,"duration",duration,"ahead",ahead);
        }
        void transition(){
            if(mode.equals("interpolated")||mode.equals("keys")){
                int k=t-21;
                int interval=mode.equals("keys")?10:1;
                if(k>=0 && k<600 && k%interval==0)animate(33.75+(k-interval)*5.625,33.75+k*5.625,interval,false,rate);
                if(k==614){yaw=(33.75+(600-interval)*5.625)%360;draw();}
            }else if(mode.equals("steps")){
                if(t<20||t>=20+9*32)return;
                int trial=(t-20)/32,sub=(t-20)%32;
                int group=trial/3;
                double a=group==0?0:group==1?350:1,b=group==0?90:group==1?10:1.5;
                if(sub==0||sub==27){
                    yaw=group==2?270:sub==0?a:b; zoom=group==2?(sub==0?a:b):1;draw();
                }
                if(sub==9)animate(a,b,new int[]{2,4,10}[trial%3],group==2,rate);
            }else if(mode.equals("stutter")){
                // A delayed next target, with the initial state allowed to complete during the gap.
                if(t==20)animate(33.75,90,10,false,rate);
                if(t==40)animate(90,150,10,false,rate);
                if(t==52){fox=true;draw();}
                if(t==55){fox=false;draw();}
                if(t==57){fox=true;draw();}
                if(t==60){fox=false;draw();}
            }else{
                if(t==10){yaw=0;draw();}
                if(t==20)animate(0,90,10,false,rate);
                if(t==25)animate(45,0,10,false,rate);
                if(t==42){yaw=0;draw();}
            }
        }
        void script(){
            if(t>=100 && t<300 && t%20==0){
                yaw=random.nextDouble()*360;
                zoom=new double[]{.75,1.,1.25}[step++%3];draw();
            }else if(t>=300&&t<500){
                yaw=t<400?(t-300)*3.6:t<480?360-(t-400)*3.6:67.5;zoom=1;
                if(t<=480)draw();
            }else if(t==500){yaw=270;phase=0;play=true;draw();}
            else if(t==530){play=false;log("pause","phase",phase);}
            else if(t==550){yaw=247.5;draw();}
            else if(t==570)play=true;
            else if(t==600){style=1;draw();}
            else if(t==640){style=2;draw();}
            else if(t==680){style=0;play=false;draw();}
            else if(t==700){phase=0;yaw=33.75;zoom=1;draw();}
            else if(t==750){fox=true;yaw=225;zoom=.95;draw();}
            else if(t==830){fox=false;yaw=33.75;zoom=1;draw();}
        }
    }
}

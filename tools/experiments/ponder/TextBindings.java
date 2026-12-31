package liveqa;

import java.lang.reflect.Method;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Resolve only authored templates. Substitutions are plain text, never interpreted a second time. */
final class TextBindings {
    record Options(boolean papi,String fallback,int refreshTicks) {}
    record Request(String key,Map<String,String> arguments) {
        Request {
            if(key==null || !key.matches("[a-z0-9_.-]{1,128}"))
                throw new IllegalArgumentException("Invalid caption key");
            arguments=arguments==null?Map.of():Map.copyOf(arguments);
        }
        static Request command(String[] args){
            var values=new LinkedHashMap<String,String>();
            for(int i=3;i<args.length;i++){
                int cut=args[i].indexOf('=');
                if(cut<1 || !args[i].substring(0,cut).matches("[a-zA-Z0-9_.-]{1,64}"))
                    throw new IllegalArgumentException("Use name=value");
                String key=args[i].substring(0,cut);
                if(values.putIfAbsent(key,args[i].substring(cut+1))!=null)
                    throw new IllegalArgumentException("Duplicate argument "+key);
            }
            return new Request(args[2],values);
        }
    }
    record Result(String title,String body,int unresolved,boolean clock,boolean external) {
        boolean refresh(boolean playing){return external || (clock && playing);}
    }
    private static final Pattern TOKEN=Pattern.compile(
        "\\{([a-zA-Z0-9_.-]{1,64})\\}|<arg:([a-zA-Z0-9_.-]{1,64})>|%[a-zA-Z0-9.-]{1,64}(?:_[^%\\r\\n]{0,128})?%");
    private final Options options;
    private final Map<String,String> values;
    private final Function<String,String> external;
    private final Map<String,String> seen=new HashMap<>();
    private int unresolved;
    private boolean clock,usesProvider;

    TextBindings(Options options,Map<String,String> values,Function<String,String> external){
        this.options=options;
        this.values=values;
        this.external=external;
    }
    static String locale(List<String> supported,String name){
        String id=name.toLowerCase(Locale.ROOT).replace('-','_');
        if(supported.contains(id))return id;
        String basic=id.split("_",2)[0];
        return supported.contains(basic)?basic:supported.getFirst();
    }
    Result resolve(Map<String,String> dictionary,Request request,String fallbackTitle){
        unresolved=0;
        clock=usesProvider=false;
        seen.clear();
        String prefix=request.key+".";
        String name=dictionary.getOrDefault(prefix+"name",fallbackTitle);
        String body=dictionary.get(prefix+"body");
        // The binding can outlive a manually selected language that alone provided the key.
        if(body==null)return new Result(fallbackTitle,options.fallback,1,false,false);
        return new Result(expand(name),expand(body),unresolved,clock,usesProvider);
    }
    private String expand(String s){
        Matcher m=TOKEN.matcher(s);
        StringBuilder out=new StringBuilder();
        int end=0;
        while(m.find()){
            out.append(s,end,m.start());
            String key=m.group(1)!=null?m.group(1):m.group(2);
            String value;
            if(key!=null){
                if(key.equals("tick"))clock=true;
                value=values.get(key);
            }else{
                String token=m.group();
                usesProvider|=options.papi;
                if(!seen.containsKey(token)){
                    String result=options.papi && external!=null?external.apply(token):null;
                    seen.put(token,token.equals(result)?null:result);
                }
                value=seen.get(token);
            }
            if(value==null || value.length()>1024){
                value=options.fallback;
                unresolved++;
            }
            out.append(value);
            end=m.end();
            if(out.length()>4096)return out.append('…').toString();
        }
        out.append(s,end,s.length());
        return out.toString();
    }

    /** Optional Paper hook. Look up the current provider on the server thread, never pin a retired classloader. */
    static final class Provider {
        private Plugin installed;
        private Method resolve;
        private boolean failed;
        String read(Player player,String token){
            var plugin=player.getServer().getPluginManager().getPlugin("PlaceholderAPI");
            if(plugin==null || !plugin.isEnabled()){
                clear();
                return null;
            }
            try{
                if(plugin!=installed){
                    clear();
                    installed=plugin;
                    var api=Class.forName("me.clip.placeholderapi.PlaceholderAPI",true,plugin.getClass().getClassLoader());
                    resolve=api.getMethod("setPlaceholders",Player.class,String.class);
                }
                if(resolve==null)return null;
                return (String)resolve.invoke(null,player,token);
            }catch(ReflectiveOperationException | LinkageError | RuntimeException error){
                if(!failed){
                    Throwable cause=Objects.requireNonNullElse(error.getCause(),error);
                    player.getServer().getLogger().warning("ModelCore lesson placeholder failed: "+cause.getClass().getSimpleName());
                    failed=true;
                }
                return null;
            }
        }
        void clear(){installed=null;resolve=null;failed=false;}
    }
}

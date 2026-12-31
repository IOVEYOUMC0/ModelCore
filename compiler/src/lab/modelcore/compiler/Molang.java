package lab.modelcore.compiler;

import java.util.*;
import static lab.modelcore.compiler.Data.*;

/**
 * Bounded expression compiler. The pack always uses the authored or configured baseline.
 * Runtime inputs are explicit per CPU sample, never stored in a scene, cache or thread-local.
 */
public final class Molang {
    /** CLIENT describes data available to a client, not an implicit shader input. */
    public enum Source { CONSTANT, TIME, CLIENT, SERVER, COMPLEX }
    public record Analysis(Set<Source> sources,Map<String,Source> inputs,String diagnostic) {
        public Analysis {
            sources=Set.copyOf(sources);
            inputs=Map.copyOf(inputs);
        }
    }
    /**
     * Canonical names, including the () suffix for functions. Arguments are Double or String.
     * A provider should use an immutable snapshot and must tolerate repeated, out-of-order reads.
     * Empty means use the same baseline as a resource-pack build.
     */
    @FunctionalInterface
    public interface Runtime {
        OptionalDouble resolve(String name,List<Object> arguments,double seconds,double life);
    }
    /** Optional owner-local memoization. Time and lexical captures must always be evaluated. */
    public interface Evaluator extends Runtime {
        double evaluate(Program program,double seconds,double life);
    }
    interface Expr {
        double at(double t,double life,Runtime runtime);
        default double at(double t,double life) { return at(t,life,null); }
        default double at(double t) { return at(t,t); }
    }
    /** An immutable, compiled expression. Dynamic bindings are supplied afresh by the instance. */
    public static final class Program implements Expr {
        private final Expr expression;
        private final int cost;
        private final Map<String,Source> inputs;
        private final String source;
        private final boolean cacheable;
        private Program(Expr expression,int cost,Map<String,Source> inputs,String source,boolean independent) {
            this.expression=expression;
            this.cost=cost;
            this.inputs=Map.copyOf(inputs);
            this.source=source;
            cacheable=independent && cost>0 && !inputs.isEmpty() &&
                inputs.values().stream().allMatch(value->value==Source.SERVER);
        }
        public int cost() { return cost; }
        public Map<String,Source> inputs() { return inputs; }
        public boolean cacheable() { return cacheable; }
        @Override public double at(double seconds,double life,Runtime snapshot) {
            if(cost>0 && snapshot instanceof Evaluator evaluator) return evaluator.evaluate(this,seconds,life);
            return evaluate(seconds,life,snapshot);
        }
        public double evaluate(double seconds,double life,Runtime snapshot) {
            try {
                double result=expression.at(seconds,life,snapshot);
                if(!Double.isFinite(result) || Math.abs(result)>=1e6)
                    throw new IllegalArgumentException("Non-finite or excessive result");
                return result;
            } catch(IllegalArgumentException invalid) {
                throw new IllegalArgumentException("Molang ["+source+"]: "+invalid.getMessage(),invalid);
            }
        }
    }

    public static Program program(Object value,Map<String,RuntimeAnimation.Variable> variables) {
        return new Context(variables,Map.of()).compile(value,new HashMap<>());
    }

    /** Fixed parameters are baked. Only declared variables and the supported host queries are late-bound. */
    static final class Context {
        static final Set<String> QUERIES=Set.of("ground_speed","vertical_speed","health","max_health",
            "is_on_ground","is_sneaking","is_sprinting","is_swimming","is_riding","head_y_rotation","head_x_rotation");
        final Map<String,Object> fixed;
        private final Map<String,Object> params=new HashMap<>();
        private final Map<String,RuntimeAnimation.Variable> variables;
        private final Set<String> dynamic=new HashSet<>();

        Context(Map<String,RuntimeAnimation.Variable> variables,Map<String,Object> fixed) {
            this.variables=Map.copyOf(variables);
            this.fixed=Map.copyOf(fixed);
            require(fixed.size()<=256,"Too many fixed Molang parameters");
            fixed.forEach((k,v)->{
                String key=canonical(k.toLowerCase(Locale.ROOT));
                String shortName=key.startsWith("variable.")?key.substring(9):key;
                require(!variables.containsKey(shortName),
                    "runtime_animation variable "+shortName+" conflicts with a fixed molang parameter or Blockbench placeholder");
                require(params.putIfAbsent(key,num(v))==null,"Duplicate fixed Molang parameter "+key);
            });
            for(String query:QUERIES) {
                String key="query."+query;
                if(params.containsKey(key) || params.containsKey("q."+query) || params.containsKey(query)) continue;
                params.put(key,switch(query) {
                    case "health","max_health" -> 20;
                    case "is_on_ground" -> 1;
                    default -> 0;
                });
                dynamic.add(key);
            }
            variables.forEach((key,v)->{
                params.put("variable."+key,v.value());
                dynamic.add("variable."+key);
            });
        }
        Program compile(Object value,Map<String,Binding> shared) {
            if(value instanceof Number) {
                double number=num(value);
                return new Program((t,l,r)->number,0,Map.of(),String.valueOf(value),true);
            }
            require(value instanceof String,"Invalid runtime Molang expression");
            var dependencies=new LinkedHashMap<String,Source>();
            var parser=new Molang((String)value,params,dependencies,false);
            parser.context=this;
            boolean simple=shared.isEmpty();
            Expr expression=parser.text.isEmpty()?(t,l,r)->0:parser.parse(shared);
            var program=new Program(expression,parser.cost,dependencies,parser.text,simple);
            if(simple && dependencies.isEmpty()) {
                double constant=program.at(0,0,null);
                return new Program((t,l,r)->constant,0,Map.of(),parser.text,true);
            }
            return program;
        }
    }
    private Context context;
    private final String text;
    private final Map<String,Object> params;
    private final Map<String,Source> inputs;
    private final boolean inspecting;
    private static final java.util.regex.Pattern ASSIGN=java.util.regex.Pattern.compile(
        "((?:t|temp|v|variable)\\.\\w+(?:\\.\\w+)*)\\s*=(?!=)",java.util.regex.Pattern.CASE_INSENSITIVE);
    record Binding(Expr value, int cost) {}
    private Map<String,Binding> locals;
    private int pos,nesting,cost;
    private static String canonical(String id) {
        if(id.startsWith("v.")) return "variable"+id.substring(1);
        if(id.startsWith("t.")) return "temp"+id.substring(1);
        if(id.startsWith("c.")) return "context"+id.substring(1);
        if(id.startsWith("q.")) return "query"+id.substring(1);
        return id;
    }
    private Molang(String s,Map<String,Object> params,Map<String,Source> inputs,boolean inspecting) {
        require(s!=null && s.length()<=1024,"Missing or too long Molang expression");
        text=s.strip();
        this.params=params;
        this.inputs=inputs;
        this.inspecting=inspecting;
    }
    /** Classifies parsed dependencies without executing queries or requiring concrete bindings. */
    public static Analysis inspect(String source) {
        var inputs=new LinkedHashMap<String,Source>();
        String error="";
        try {
            var p=new Molang(source,Map.of(),inputs,true);
            if(!p.text.isEmpty()) p.parse(new HashMap<>());
        } catch(IllegalArgumentException ex) {
            error=ex.getMessage();
        }
        var sources=EnumSet.noneOf(Source.class);
        sources.addAll(inputs.values());
        if(!error.isEmpty()) sources.add(Source.COMPLEX);
        if(sources.isEmpty()) sources.add(Source.CONSTANT);
        return new Analysis(sources,inputs,error);
    }
    static Expr compile(Object value,Map<String,Object> params) {
        return compile(value,params,new HashMap<>());
    }
    static Expr compile(Object value,Map<String,Object> params,Map<String,Binding> shared) {
        return compile(value,params,shared,null);
    }
    static Expr compile(Object value,Map<String,Object> params,Map<String,Binding> shared,Map<String,Source> inputs) {
        if(value instanceof Number) { double n=num(value); return (t,life,r)->n; }
        require(value instanceof String,"Invalid Molang expression "+value);
        Molang p=new Molang((String)value,params,inputs,false);
        if(p.text.isEmpty()) return (t,life,r)->0;
        return p.parse(shared);
    }
    private Expr parse(Map<String,Binding> shared) {
        locals=shared;
        // Assignment failure must not leak a partial binding to later channels.
        if(text.indexOf('=')<0 || !ASSIGN.matcher(text).lookingAt()) return statements();
        locals=new HashMap<>(shared);
        var result=statements();
        locals.keySet().removeIf(k->k.startsWith("temp."));
        require(locals.size()<=256,"Too many shared Molang variables");
        shared.putAll(locals);
        return result;
    }
    private Expr statements() {
        var assign=ASSIGN.matcher(text);
        while(assign.region(pos,text.length()).lookingAt()) {
            String name=canonical(assign.group(1).toLowerCase(Locale.ROOT));
            if(context!=null) require(!context.dynamic.contains(name),"Cannot assign external runtime input "+name);
            pos=assign.end();
            cost=0;
            Expr value=expression(0);
            // Capture expressions by value and bound the expanded tree, including repeated references.
            var binding=new Binding(value,cost);
            locals.put(name,binding);
            space();
            if(pos==text.length()) return value;
            require(take(';'),"Missing semicolon after Molang assignment");
            space();
            if(pos==text.length()) return (t,life,r)->0;
        }
        if(text.regionMatches(true,pos,"return",0,6) && pos+6<text.length() &&
                !Character.isJavaIdentifierPart(text.charAt(pos+6))) pos+=6;
        cost=0;
        Expr result=expression(0);
        take(';');
        space();
        require(pos==text.length(),"Unsupported Molang "+text);
        return result;
    }
    private void space() { while(pos<text.length() && Character.isWhitespace(text.charAt(pos))) pos++; }
    private boolean take(char c) {
        space();
        if(pos==text.length() || text.charAt(pos)!=c) return false;
        pos++;
        return true;
    }
    private Expr expression(int precedence) {
        require(++nesting<64,"Molang nesting limit");
        Expr result=atom(precedence);
        while(true) {
            space();
            if(pos==text.length()) break;
            String op=text.substring(pos,Math.min(pos+2,text.length()));
            if(!List.of("||","&&","==","!=","<=",">=").contains(op)) op=text.substring(pos,pos+1);
            int rank=switch(op) {
                case "||"->2; case "&&"->3; case "==","!="->4;
                case "<",">","<=",">="->5; case "+","-"->6; case "*","/","%"->7; default->0;
            };
            if(rank<=precedence) break;
            pos+=op.length();
            Expr a=result,b=expression(rank);
            result=switch(op) {
                case "||" -> (t,life,r)->a.at(t,life,r)!=0 || b.at(t,life,r)!=0?1:0;
                case "&&" -> (t,life,r)->a.at(t,life,r)!=0 && b.at(t,life,r)!=0?1:0;
                case "==" -> (t,life,r)->a.at(t,life,r)==b.at(t,life,r)?1:0;
                case "!=" -> (t,life,r)->a.at(t,life,r)!=b.at(t,life,r)?1:0;
                case "<" -> (t,life,r)->a.at(t,life,r)<b.at(t,life,r)?1:0;
                case ">" -> (t,life,r)->a.at(t,life,r)>b.at(t,life,r)?1:0;
                case "<=" -> (t,life,r)->a.at(t,life,r)<=b.at(t,life,r)?1:0;
                case ">=" -> (t,life,r)->a.at(t,life,r)>=b.at(t,life,r)?1:0;
                case "+" -> (t,life,r)->a.at(t,life,r)+b.at(t,life,r);
                case "-" -> (t,life,r)->a.at(t,life,r)-b.at(t,life,r);
                case "*" -> (t,life,r)->a.at(t,life,r)*b.at(t,life,r);
                case "/" -> context==null?(t,life,r)->a.at(t,life,r)/b.at(t,life,r)
                    :(t,life,r)->a.at(t,life,r)/nonzero(b.at(t,life,r));
                default -> context==null?(t,life,r)->a.at(t,life,r)%b.at(t,life,r)
                    :(t,life,r)->a.at(t,life,r)%nonzero(b.at(t,life,r));
            };
        }
        if(precedence==0 && take('?')) {
            Expr condition=result,yes=expression(0);
            // MoLang's binary conditional evaluates to zero when false.
            Expr no=take(':')?expression(0):(t,life,r)->0;
            result=(t,life,r)->condition.at(t,life,r)!=0?yes.at(t,life,r):no.at(t,life,r);
        }
        nesting--;
        return result;
    }
    private Expr atom(int precedence) {
        require(++cost<=512,"Molang expression expansion limit");
        if(take('!')) { Expr a=expression(7); return (t,life,r)->a.at(t,life,r)==0?1:0; }
        if(take('-')) { Expr a=expression(7); return (t,life,r)->-a.at(t,life,r); }
        if(take('+')) return expression(7);
        if(take('(')) { Expr a=expression(0); require(take(')'),text); return a; }
        int begin=pos;
        while(pos<text.length() && (Character.isLetterOrDigit(text.charAt(pos)) || "._".indexOf(text.charAt(pos))>=0)) pos++;
        if(pos>begin && Character.toLowerCase(text.charAt(pos-1))=='e' && Character.isDigit(text.charAt(begin))
                && pos<text.length() && "+-".indexOf(text.charAt(pos))>=0) {
            pos++;
            while(pos<text.length() && Character.isDigit(text.charAt(pos))) pos++;
        }
        String id=text.substring(begin,pos).toLowerCase(Locale.ROOT);
        require(!id.isEmpty(),"Invalid expression "+text);
        if(Character.isDigit(id.charAt(0)) || id.startsWith(".")) { double v=num(id); return (t,life,r)->v; }
        if(id.equals("true")) return (t,life,r)->1;
        if(id.equals("false")) return (t,life,r)->0;
        if(id.equals("math.pi")) return (t,life,r)->Math.PI;
        String name=canonical(id);
        require(!name.endsWith(".") && !name.contains(".."),"Invalid Molang name "+name);
        if(!take('(')) {
            if(name.equals("query.anim_time") || name.equals("query.life_time") ||
                    name.equals("query.time_stamp") || name.equals("query.delta_time")) {
                input(name,Source.TIME);
                return switch(name) {
                    case "query.anim_time" -> (t,life,r)->t;
                    case "query.life_time" -> (t,life,r)->clock(r,name,t,life,life);
                    case "query.delta_time" -> (t,life,r)->clock(r,name,t,life,.05);
                    default -> (t,life,r)->clock(r,name,t,life,Math.floor(life*20+1e-6));
                };
            }
            var binding=locals.get(name);
            Expr fallback=null;
            // Support the common direct variable form v.size ?? 1. Zero is a present value.
            if(text.startsWith("??",pos)) {
                require(precedence<=1,"Parenthesize the variable fallback before arithmetic");
                require(name.startsWith("variable.") || name.startsWith("temp.") || name.startsWith("context."),
                    "Expected a variable before ??");
                pos+=2;
                fallback=expression(1);
            }
            if(binding!=null) {
                cost+=binding.cost;
                require(cost<=512,"Molang expression expansion limit");
                return binding.value;
            }
            if(name.startsWith("math.")) throw new IllegalArgumentException("Unknown math constant "+name);
            Object value=parameter(id,name);
            if(context!=null && !context.dynamic.contains(name)) {
                require(value!=null || fallback!=null && name.startsWith("temp."),"Unknown runtime Molang input "+name);
                if(value==null) return fallback;
                double frozen=num(value);
                return (t,life,r)->frozen;
            }
            if(value==null && fallback==null && !inspecting) throw missing(name);
            input(name,switch(name) {
                case "query.is_first_person","query.distance_from_camera","query.is_in_ui","query.lod_index",
                     "query.has_cape","query.cape_flap_amount","query.actor_count" -> Source.CLIENT;
                default -> Source.SERVER;
            });
            double baseline=value==null?0:num(value);
            Expr whenMissing=value==null?fallback:null;
            var variable=context!=null && name.startsWith("variable.")?context.variables.get(name.substring(9)):null;
            return (t,life,r)->{
                if(r!=null) {
                    var result=r.resolve(name,List.of(),t,life);
                    if(result.isPresent()) {
                        double external=checked(result.getAsDouble(),name);
                        if(variable!=null) variable.check(external);
                        return external;
                    }
                }
                return whenMissing==null?baseline:whenMissing.at(t,life,r);
            };
        }
        if(!name.startsWith("math.")) return query(id,name);
        if(id.equals("math.random") || id.equals("math.random_integer") || id.startsWith("math.die_roll"))
            throw new IllegalArgumentException("Non-deterministic Molang "+id+" cannot be baked");
        Expr a=expression(0),b=take(',')?expression(0):null,c=take(',')?expression(0):null;
        require(take(')'),text);
        if(c!=null && id.startsWith("math.ease_")) {
            String curve=id.substring(10).replace("_","");
            var easing=Easing.read(map("easing","ease"+curve));
            return (t,life,r)->{
                double from=a.at(t,life,r);
                return from+(b.at(t,life,r)-from)*easing.molang(c.at(t,life,r));
            };
        }
        if(c!=null && id.equals("math.inverse_lerp")) {
            boolean checked=context!=null;
            return (t,life,r)->{
                double from=a.at(t,life,r);
                double range=b.at(t,life,r)-from;
                return (c.at(t,life,r)-from)/(checked?nonzero(range):range);
            };
        }
        if(c!=null && id.equals("math.lerprotate")) return (t,life,r)->{
            double from=a.at(t,life,r);
            return from+angle(b.at(t,life,r)-from)*c.at(t,life,r);
        };
        if(c!=null && id.equals("math.clamp")) return (t,life,r)->Math.max(b.at(t,life,r),Math.min(a.at(t,life,r),c.at(t,life,r)));
        if(c!=null && id.equals("math.lerp")) return (t,life,r)->{
            double from=a.at(t,life,r);
            return from+(b.at(t,life,r)-from)*c.at(t,life,r);
        };
        if(b!=null && c==null) return switch(id) {
            case "math.min" -> (t,life,r)->Math.min(a.at(t,life,r),b.at(t,life,r));
            case "math.max" -> (t,life,r)->Math.max(a.at(t,life,r),b.at(t,life,r));
            case "math.atan2" -> (t,life,r)->Math.toDegrees(Math.atan2(a.at(t,life,r),b.at(t,life,r)));
            case "math.copy_sign" -> (t,life,r)->Math.abs(a.at(t,life,r))*Math.signum(b.at(t,life,r));
            case "math.pow" -> (t,life,r)->Math.pow(a.at(t,life,r),b.at(t,life,r));
            case "math.mod" -> context==null?(t,life,r)->a.at(t,life,r)%b.at(t,life,r)
                :(t,life,r)->a.at(t,life,r)%nonzero(b.at(t,life,r));
            default -> throw new IllegalArgumentException("Unsupported expression "+text);
        };
        require(b==null,"Invalid arguments "+text);
        return switch(id) {
            case "math.sin" -> (t,life,r)->Math.sin(Math.toRadians(a.at(t,life,r)));
            case "math.cos" -> (t,life,r)->Math.cos(Math.toRadians(a.at(t,life,r)));
            case "math.asin" -> (t,life,r)->Math.toDegrees(Math.asin(a.at(t,life,r)));
            case "math.acos" -> (t,life,r)->Math.toDegrees(Math.acos(a.at(t,life,r)));
            case "math.atan" -> (t,life,r)->Math.toDegrees(Math.atan(a.at(t,life,r)));
            case "math.ln" -> (t,life,r)->Math.log(a.at(t,life,r));
            case "math.exp" -> (t,life,r)->Math.exp(a.at(t,life,r));
            case "math.round" -> (t,life,r)->Math.floor(a.at(t,life,r)+.5);
            case "math.sign" -> (t,life,r)->Math.signum(a.at(t,life,r));
            case "math.min_angle" -> (t,life,r)->angle(a.at(t,life,r));
            case "math.trunc" -> (t,life,r)->{ double x=a.at(t,life,r); return x<0?Math.ceil(x):Math.floor(x); };
            case "math.hermite_blend" -> (t,life,r)->{ double x=a.at(t,life,r); return (3-2*x)*x*x; };
            case "math.sqrt" -> (t,life,r)->Math.sqrt(a.at(t,life,r));
            case "math.abs" -> (t,life,r)->Math.abs(a.at(t,life,r));
            case "math.floor" -> (t,life,r)->Math.floor(a.at(t,life,r));
            case "math.ceil" -> (t,life,r)->Math.ceil(a.at(t,life,r));
            default -> throw new IllegalArgumentException("Unsupported expression "+text);
        };
    }
    private void input(String name,Source source) {
        if(inputs!=null) {
            inputs.put(name,source);
            require(inputs.size()<=512,"Too many Molang inputs");
        }
    }
    private Object parameter(String id,String name) {
        Object value=params.get(id);
        if(value==null) value=params.get(name);
        if(value==null && (name.startsWith("query.") || name.startsWith("variable."))) {
            String key=name.substring(name.indexOf('.')+1);
            value=params.get(name.charAt(0)+"."+key);
            if(value==null && !name.contains("(")) value=params.get(key);
        }
        return value;
    }
    private static IllegalArgumentException missing(String name) {
        return new IllegalArgumentException((name.startsWith("query.")?"Runtime query ":"Runtime parameter ")+name+
            " needs an explicit numeric molang."+name+" binding. It is frozen in the pack");
    }
    private static double clock(Runtime r,String name,double t,double life,double baseline) {
        if(r==null) return baseline;
        double value=r.resolve(name,List.of(),t,life).orElse(baseline);
        if(!Double.isFinite(value) || value<0) throw new IllegalArgumentException("Invalid clock "+name);
        return value;
    }
    private static double checked(double value,String name) {
        if(!(Math.abs(value)<1e6)) throw new IllegalArgumentException("Invalid runtime value for "+name);
        return value;
    }
    private static double nonzero(double value) {
        if(value==0) throw new IllegalArgumentException("Division by zero");
        return value;
    }
    private Expr query(String id,String name) {
        require(context==null,"Runtime query functions are unsupported: "+name);
        require(name.indexOf('.')>0,"Invalid query "+name);
        var arguments=new ArrayList<Object>();
        if(!take(')')) {
            do {
                require(arguments.size()<16,"Molang query argument limit");
                if(take('\'')) {
                    int end=text.indexOf('\'',pos);
                    require(end>=pos,"Unterminated Molang string");
                    arguments.add(text.substring(pos,end));
                    pos=end+1;
                } else arguments.add(expression(0));
            } while(take(','));
            require(take(')'),"Unterminated query "+name);
        }
        String suffix="()";
        if(take('.')) {
            require(pos<text.length() && "xyzXYZ".indexOf(text.charAt(pos))>=0,"Expected x, y or z after "+name);
            suffix+="."+Character.toLowerCase(text.charAt(pos++));
        }
        String key=name+suffix;
        input(key,Source.COMPLEX);
        Object value=parameter(id+suffix,key);
        if(value==null && !inspecting) throw missing(key);
        double baseline=value==null?0:num(value);
        Object[] args=arguments.toArray();
        return (t,life,r)->{
            if(r==null) return baseline;
            var values=new Object[args.length];
            for(int i=0;i<args.length;i++) values[i]=args[i] instanceof Expr e?
                checked(e.at(t,life,r),key):args[i];
            return checked(r.resolve(key,List.of(values),t,life).orElse(baseline),key);
        };
    }
    private static double angle(double x) { return x-360*Math.floor((x+180)/360); }
}

package lab.modelcore;

import java.util.*;
import lab.modelcore.api.ModelDisplay.Delivery;
import lab.modelcore.render.packet.DeliveryPolicy;

/** Parsed with the rest of the configuration. Resolution happens at creation or a profile change. */
record RenderProfiles(Map<String,Limits> profiles,Map<String,String> models) {
    static final RenderProfiles EMPTY=new RenderProfiles(Map.of(),Map.of());
    record Limits(Double distance,Double vertical,Double hysteresis) {
        DeliveryPolicy resolve(DeliveryPolicy defaults) {
            return new DeliveryPolicy(defaults.bundleSize(),distance==null?defaults.distance():distance,
                vertical==null?defaults.vertical():vertical,hysteresis==null?defaults.hysteresis():hysteresis);
        }
    }
    RenderProfiles {
        profiles=Map.copyOf(profiles);
        models=Map.copyOf(models);
    }
    private static Double number(Map<?,?> row,String name) {
        if(!row.containsKey(name)) return null;
        if(row.get(name) instanceof Number n) return n.doubleValue();
        throw new IllegalArgumentException(name+" must be numeric");
    }
    static RenderProfiles read(Object raw) {
        if(!(raw instanceof Map<?,?> values) || values.size()>128)
            throw new IllegalArgumentException("Expected up to 128 named render-profiles");
        var profiles=new LinkedHashMap<String,Limits>();
        var models=new LinkedHashMap<String,String>();
        for(var entry:values.entrySet()) {
            if(!(entry.getKey() instanceof String name) || !name.matches("[a-z0-9_-]{1,48}") ||
                    !(entry.getValue() instanceof Map<?,?> row) || row.isEmpty() ||
                    !Set.of("models","max-distance","max-vertical-distance","hysteresis").containsAll(row.keySet()))
                throw new IllegalArgumentException("Invalid render-profiles."+entry.getKey());
            try {
                var limits=new Limits(number(row,"max-distance"),number(row,"max-vertical-distance"),number(row,"hysteresis"));
                limits.resolve(DeliveryPolicy.DEFAULT);
                profiles.put(name,limits);
                if(!row.containsKey("models")) continue;
                if(!(row.get("models") instanceof List<?> ids)) throw new IllegalArgumentException("Expected models list");
                for(var value:ids) {
                    if(!(value instanceof String key) || !key.matches("([a-z0-9_-]{1,32}:)?[a-z0-9_.-]{1,96}") ||
                            key.contains("..") || models.size()>=4096)
                        throw new IllegalArgumentException("Invalid or excessive model "+value);
                    var prior=models.putIfAbsent(key.replace(":","__"),name);
                    if(prior!=null) throw new IllegalArgumentException("Duplicate model "+key+" also assigned to "+prior);
                }
            } catch(IllegalArgumentException invalid) {
                throw new IllegalArgumentException("render-profiles."+name+" "+invalid.getMessage(),invalid);
            }
        }
        return new RenderProfiles(profiles,models);
    }
    String selected(String id,String requested) {
        if(!requested.isEmpty()) {
            if(!profiles.containsKey(requested)) throw new IllegalArgumentException("Unknown render profile "+requested);
            return requested;
        }
        String match=models.get(id);
        if(match==null && id.endsWith(".native")) match=models.get(id.substring(0,id.length()-7));
        return match==null?"":match;
    }
    DeliveryPolicy resolve(DeliveryPolicy defaults,String id,String requested) {
        var name=selected(id,requested);
        return name.isEmpty()?defaults:profiles.get(name).resolve(defaults);
    }
    Delivery describe(DeliveryPolicy policy,String id,String requested) {
        var name=selected(id,requested);
        return new Delivery(name,!requested.isEmpty()?Delivery.Source.INSTANCE:
            name.isEmpty()?Delivery.Source.GLOBAL:Delivery.Source.MODEL,policy.distance(),policy.vertical(),policy.hysteresis());
    }
}

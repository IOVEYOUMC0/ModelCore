package lab.modelcore.render.motion;

import lab.modelcore.compiler.NativeMotion;
import org.bukkit.configuration.ConfigurationSection;

/** One validated set of Native sampling and display limits, shared by startup and diagnostics. */
public record MotionSettings(NativeMotion.Policy policy,double margin,double angularError,int maxInterval,int total) {
    public static MotionSettings read(ConfigurationSection c) {
        var policy=new NativeMotion.Policy(c.getInt("native-motion.max-entities-per-model",64),
            c.getDouble("native-motion.updates-per-second",10),c.getDouble("native-motion.distance",48));
        double margin=c.getDouble("native-motion.hysteresis",Math.min(2,policy.lodDistance()/10));
        double angularError=c.getDouble("native-motion.adaptive-error-mrad",0)/1000;
        int maxInterval=c.getInt("native-motion.max-interval",8);
        if(!(margin>=0 && margin<policy.lodDistance()/4 && angularError>=0 && angularError<=.05)
            || maxInterval<1 || maxInterval>40) throw new IllegalArgumentException("Invalid Native LOD settings");
        int total=c.getInt("native-motion.max-entities-total",256);
        if(total<1) throw new IllegalArgumentException("Invalid Native display budget");
        return new MotionSettings(policy,margin,angularError,maxInterval,total);
    }
}

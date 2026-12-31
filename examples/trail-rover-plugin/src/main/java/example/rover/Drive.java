package example.rover;

/** Flat test-track bicycle model. Distances in blocks, yaw in Minecraft degrees. */
final class Drive {
    static final double WHEELBASE=43./16, RADIUS=8.8/16;
    record Pose(double x,double z,double yaw) {
        Pose local(double right,double ahead) {
            double t=Math.toRadians(yaw),s=Math.sin(t),c=Math.cos(t);
            return new Pose(x-right*c-ahead*s,z-right*s+ahead*c,yaw);
        }
    }
    record Input(boolean w,boolean s,boolean a,boolean d,boolean brake) {
        static final Input PARK=new Input(false,false,false,false,true);
    }
    private Pose pose;
    private double velocity,steer,roll;
    Drive(Pose origin) { pose=origin; }
    Pose pose() { return pose; }
    double steer() { return steer; }
    double roll() { return roll; }
    double velocity() { return velocity; }
    void stop() { velocity=0; }
    private static double approach(double value,double target,double step) {
        return value+Math.clamp(target-value,-step,step);
    }
    void step(Input input,double radius,java.util.function.Predicate<Pose> allowed) {
        int throttle=Boolean.compare(input.w,input.s);
        steer=approach(steer,Boolean.compare(input.a,input.d),.18);
        if(input.brake) stop();
        else velocity=approach(velocity,throttle>0?.26:throttle<0?-.13:0,throttle==0?.018:.012);
        if(velocity==0) return;
        double turn=Math.toDegrees(velocity*Math.tan(Math.toRadians(22*steer))/WHEELBASE);
        var target=new Pose(pose.x,pose.z,Math.IEEEremainder(pose.yaw-turn,360)).local(0,velocity);
        if(!allowed.test(target)) { stop(); return; }
        double distance=Math.hypot(target.x-pose.x,target.z-pose.z);
        roll=Math.IEEEremainder(roll-Math.copySign(distance,velocity)/radius,Math.PI*2);
        pose=target;
    }
}

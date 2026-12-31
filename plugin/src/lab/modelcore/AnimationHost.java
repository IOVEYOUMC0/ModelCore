package lab.modelcore;

/** Numeric input captured once on the entity owner. Distances in blocks, speeds per second, angles in degrees. */
record AnimationHost(double groundSpeed,double verticalSpeed,double health,double maxHealth,
                     boolean onGround,boolean sneaking,boolean sprinting,boolean swimming,boolean riding,
                     double headYaw,double headPitch,boolean teleport) {
    static final AnimationHost DEFAULT=new AnimationHost(0,0,20,20,true,false,false,false,false,0,0,false);

    double query(String name) {
        return switch(name) {
            case "query.ground_speed" -> teleport?0:groundSpeed;
            case "query.vertical_speed" -> teleport?0:verticalSpeed;
            case "query.health" -> health;
            case "query.max_health" -> maxHealth;
            case "query.is_on_ground" -> onGround?1:0;
            case "query.is_sneaking" -> sneaking?1:0;
            case "query.is_sprinting" -> sprinting?1:0;
            case "query.is_swimming" -> swimming?1:0;
            case "query.is_riding" -> riding?1:0;
            case "query.head_y_rotation" -> headYaw;
            case "query.head_x_rotation" -> headPitch;
            default -> throw new IllegalArgumentException("Unknown animation input "+name);
        };
    }
}

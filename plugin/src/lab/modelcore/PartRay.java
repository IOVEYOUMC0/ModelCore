package lab.modelcore;

import lab.modelcore.api.PartRegion;
import org.bukkit.Location;
import org.bukkit.util.Vector;
import org.joml.Matrix4d;
import org.joml.Vector3d;

/** Scratch for one input. The ray parameter always measures blocks, even for scaled spheres. */
final class PartRay {
    final Location eye;
    final Vector direction;
    final Matrix4d root = new Matrix4d();
    final double[] pose = new double[12];
    private final Matrix4d inverse = new Matrix4d();
    private final Vector3d origin = new Vector3d(), delta = new Vector3d();

    PartRay(Location eye) {
        this.eye = eye;
        this.direction = eye.getDirection().normalize();
    }

    void fixed() {
        pose[0] = root.m00(); pose[1] = root.m10(); pose[2] = root.m20(); pose[3] = root.m30();
        pose[4] = root.m01(); pose[5] = root.m11(); pose[6] = root.m21(); pose[7] = root.m31();
        pose[8] = root.m02(); pose[9] = root.m12(); pose[10] = root.m22(); pose[11] = root.m32();
    }

    double intersect(PartRegion region, double limit) {
        double distance = 0;
        if (region instanceof PartRegion.Box box) {
            distance = box.bounds().intersect(pose, 0, eye.getX(), eye.getY(), eye.getZ(),
                direction.getX(), direction.getY(), direction.getZ(), limit);
            if (!Double.isFinite(distance)) return distance;
        }
        inverse.set(pose[0], pose[4], pose[8], 0, pose[1], pose[5], pose[9], 0, pose[2], pose[6], pose[10], 0,
            pose[3], pose[7], pose[11], 1).invertAffine();
        inverse.transformPosition(eye.getX(), eye.getY(), eye.getZ(), origin);
        inverse.transformDirection(direction.getX(), direction.getY(), direction.getZ(), delta);
        if (!origin.isFinite() || !delta.isFinite()) return Double.POSITIVE_INFINITY;
        if (region instanceof PartRegion.Sphere sphere) {
            double x = origin.x - sphere.x(), y = origin.y - sphere.y(), z = origin.z - sphere.z();
            double c = x*x + y*y + z*z - sphere.radius()*sphere.radius();
            if (c <= 0) return 0;
            double b = delta.dot(x, y, z);
            double discriminant = b*b - c*delta.lengthSquared();
            if (!(b < 0 && discriminant >= 0)) return Double.POSITIVE_INFINITY;
            distance = c / (-b + Math.sqrt(discriminant));
        }
        return distance >= 0 && distance <= limit ? distance : Double.POSITIVE_INFINITY;
    }

    Vector local(double distance) {
        return new Vector(origin.x + delta.x * distance, origin.y + delta.y * distance, origin.z + delta.z * distance);
    }
}

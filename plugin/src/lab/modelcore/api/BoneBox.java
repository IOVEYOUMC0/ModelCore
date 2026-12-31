package lab.modelcore.api;

/**
 * A closed box in bone or locator coordinates. The bounds use the input units of the
 * supplied affine transform. A zero extent is allowed, for example for a flat target.
 * Visibility and gameplay rules are the caller's responsibility.
 */
public record BoneBox(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
    public BoneBox {
        if (!finite(minX, minY, minZ) || !finite(maxX, maxY, maxZ)
                || minX > maxX || minY > maxY || minZ > maxZ)
            throw new IllegalArgumentException("Expected finite, ordered bone box bounds");
    }

    private static boolean finite(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }

    private static double largest(double x, double y, double z) {
        return Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
    }

    /**
     * Intersects a ray with this box after applying a row-major 3x4 node-to-target
     * transform starting at {@code offset} in {@code matrix}. The origin, direction
     * and inclusive {@code maxDistance} are in target space. The direction may have
     * any nonzero length. Supports reflection, nonuniform scale and shear.
     *
     * @return the first hit distance in target units, zero if the origin is in or on
     *         the box, or positive infinity for a miss or a numerically singular pose
     * @throws IllegalArgumentException for missing matrix data, nonfinite input,
     *         a zero direction or a negative range
     */
    public double intersect(double[] matrix, int offset, double ox, double oy, double oz,
                            double dx, double dy, double dz, double maxDistance) {
        if (matrix == null || offset < 0 || offset > matrix.length - 12)
            throw new IllegalArgumentException("Expected a 3x4 affine matrix");
        for (int k = offset; k < offset + 12; k++)
            if (!Double.isFinite(matrix[k])) throw new IllegalArgumentException("Nonfinite bone transform");
        double length = largest(dx, dy, dz);
        if (!finite(ox, oy, oz) || !Double.isFinite(length) || length == 0
                || !Double.isFinite(maxDistance) || maxDistance < 0)
            throw new IllegalArgumentException("Invalid ray or maximum distance");

        // Normalize in target space only. A second normalization in local space
        // would turn the hit parameter into a different distance on every bone.
        dx /= length; dy /= length; dz /= length;
        length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        dx /= length; dy /= length; dz /= length;
        ox -= matrix[offset + 3]; oy -= matrix[offset + 7]; oz -= matrix[offset + 11];

        // Factor column scales out before computing the adjugate. This keeps a
        // tiny or highly anisotropic box from looking singular by determinant size.
        double a = matrix[offset], b = matrix[offset + 1], c = matrix[offset + 2];
        double d = matrix[offset + 4], e = matrix[offset + 5], f = matrix[offset + 6];
        double g = matrix[offset + 8], h = matrix[offset + 9], i = matrix[offset + 10];
        double sx = largest(a, d, g), sy = largest(b, e, h), sz = largest(c, f, i);
        if (sx == 0 || sy == 0 || sz == 0) return Double.POSITIVE_INFINITY;
        // Scale by powers of two. Dividing by an arbitrary column maximum can
        // round a ray on a closed, sheared face just outside the parallel slab.
        sx = Math.scalb(1.0, Math.getExponent(sx));
        sy = Math.scalb(1.0, Math.getExponent(sy));
        sz = Math.scalb(1.0, Math.getExponent(sz));
        a /= sx; d /= sx; g /= sx;
        b /= sy; e /= sy; h /= sy;
        c /= sz; f /= sz; i /= sz;
        double xx = e * i - f * h, xy = c * h - b * i, xz = b * f - c * e;
        double det = xx * a + xy * d + xz * g;
        double magnitude = Math.abs(a) * (Math.abs(e * i) + Math.abs(f * h))
                         + Math.abs(d) * (Math.abs(c * h) + Math.abs(b * i))
                         + Math.abs(g) * (Math.abs(b * f) + Math.abs(c * e));
        if (Math.abs(det) <= 8 * Math.ulp(1.0) * magnitude) return Double.POSITIVE_INFINITY;

        double near = 0, far = maxDistance;
        for (int axis = 0; axis < 3; axis++) {
            double x, y, z, lo, hi;
            if (axis == 0) {
                x = xx; y = xy; z = xz;
                lo = minX * sx; hi = maxX * sx;
            } else if (axis == 1) {
                x = f * g - d * i; y = a * i - c * g; z = c * d - a * f;
                lo = minY * sy; hi = maxY * sy;
            } else {
                x = d * h - e * g; y = b * g - a * h; z = a * e - b * d;
                lo = minZ * sz; hi = maxZ * sz;
            }
            double origin = (x * ox + y * oy + z * oz) / det;
            double direction = (x * dx + y * dy + z * dz) / det;
            if (direction == 0) {
                if (!(origin >= lo && origin <= hi)) return Double.POSITIVE_INFINITY;
                continue;
            }
            double start = (lo - origin) / direction, end = (hi - origin) / direction;
            near = Math.max(near, Math.min(start, end));
            far = Math.min(far, Math.max(start, end));
            if (!(near <= far)) return Double.POSITIVE_INFINITY;
        }
        return near;
    }
}

package lab.modelcore.api;

import org.junit.jupiter.api.Test;
import static java.lang.Double.POSITIVE_INFINITY;
import static org.junit.jupiter.api.Assertions.*;

class BoneBoxTest {
    private static final BoneBox BOX = new BoneBox(-1, -1, -1, 1, 1, 1);
    private static final double[] IDENTITY = {1,0,0,0, 0,1,0,0, 0,0,1,0};

    @Test void usesTheActualTransformedBoxAndPreservesTargetDistance() {
        // Negative determinant, nonuniform scale and shear. Only the requested
        // matrix in the batch is relevant, even when its neighbors are invalid.
        double[] batch = {Double.NaN, 0,-2,1,10, -3,1,.5,-4, 0,0,4,7, Double.NaN};
        assertEquals(6, BOX.intersect(batch, 1, 10,5,7, 0,-9,0, 6));
        assertEquals(POSITIVE_INFINITY, BOX.intersect(batch, 1, 10,5,7, 0,-9,0, Math.nextDown(6.0)));
        // Traverse the local +Z axis starting at (0,0,-3).
        assertEquals(Math.sqrt(69), BOX.intersect(batch, 1, 7,-5.5,-5, 2,1,8, 20), 1e-13);
        // The ray crosses the world AABB, but remains at local Y=-1.25.
        assertEquals(POSITIVE_INFINITY, BOX.intersect(batch, 1, 12.5,5,7, 0,-1,0, 20));
        assertEquals(6, BOX.intersect(batch, 1, 12,4,7, 0,-1,0, 20));
    }

    @Test void includesBoundaryInsideParallelAndZeroThicknessHits() {
        double[] shear = {1,2,0,0, 6,5,0,0, 0,0,1,0};
        assertEquals(2, BOX.intersect(shear, 0, 1,6,3, 0,0,-1, 2));
        assertEquals(POSITIVE_INFINITY, BOX.intersect(shear, 0, 1,Math.nextUp(6.),3, 0,0,-1, 2));
        assertEquals(0, BOX.intersect(IDENTITY, 0, 0,0,0, 7,4,1, 0));
        assertEquals(0, BOX.intersect(IDENTITY, 0, 1,1,1, 1,1,1, 0));
        assertEquals(2, BOX.intersect(IDENTITY, 0, 1,-1,3, -0.,0,-1, 2));
        assertEquals(POSITIVE_INFINITY, BOX.intersect(IDENTITY, 0, Math.nextUp(1.),-1,3, 0,0,-1, 3));
        assertEquals(POSITIVE_INFINITY, BOX.intersect(IDENTITY, 0, 0,0,3, 0,0,1, 10));
        var plane = new BoneBox(-3,2,1, 1,2,7);
        assertEquals(4, plane.intersect(IDENTITY, 0, -1,-2,4, 0,3,0, 5));
    }

    @Test void handlesSmallAndLargeMagnitudesWithoutTreatingAThinBoxAsSingular() {
        for (double scale : new double[]{1e-150, 1e150}) {
            double[] m = {scale,0,0,0, 0,scale,0,0, 0,0,scale,0};
            for (double speed : new double[]{Double.MIN_VALUE, Double.MAX_VALUE})
                assertEquals(scale, BOX.intersect(m, 0, 2*scale,0,0, -speed,0,0, 2*scale));
        }
        double[] thin = {1e-20,0,0,0, 0,2,0,0, 0,0,3,0};
        assertEquals(2, BOX.intersect(thin, 0, 0,4,0, 0,-1,0, 2));
    }

    @Test void singularTransformsDoNotHitEvenWhenTheRayStartsAtThePivot() {
        for (double[] m : new double[][]{
                {0,0,0,0, 0,1,0,0, 0,0,1,0},
                {1,2,3,0, 4,5,6,0, 5,7,9,0}})
            assertEquals(POSITIVE_INFINITY, BOX.intersect(m, 0, 0,0,0, 0,1,0, 10));
    }

    @Test void validatesAllInputsEvenForASingularMatrix() {
        assertThrows(IllegalArgumentException.class, () -> new BoneBox(1,0,0, 0,1,1));
        assertThrows(IllegalArgumentException.class, () -> BOX.intersect(null, 0, 0,0,0, 1,0,0, 1));
        for (int offset : new int[]{-1, 1, Integer.MAX_VALUE})
            assertThrows(IllegalArgumentException.class, () -> BOX.intersect(IDENTITY, offset, 0,0,0, 1,0,0, 1));
        assertThrows(IllegalArgumentException.class, () -> BOX.intersect(IDENTITY, 0, 0,0,0, 0,0,0, 1));
        assertThrows(IllegalArgumentException.class, () -> BOX.intersect(IDENTITY, 0, 0,0,0, 0,0,1, -1));
        for (double bad : new double[]{Double.NaN, POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            var invalid = new double[12];
            invalid[11] = bad;
            assertThrows(IllegalArgumentException.class, () -> new BoneBox(0,0,0, 1,bad,1));
            assertThrows(IllegalArgumentException.class, () -> BOX.intersect(invalid, 0, 0,0,0, 1,0,0, 1));
            assertThrows(IllegalArgumentException.class, () -> BOX.intersect(IDENTITY, 0, bad,0,0, 1,0,0, 1));
            assertThrows(IllegalArgumentException.class, () -> BOX.intersect(IDENTITY, 0, 0,0,0, 1,bad,0, 1));
            assertThrows(IllegalArgumentException.class, () -> BOX.intersect(IDENTITY, 0, 0,0,0, 1,0,0, bad));
        }
    }
}

package lab.modelcore.api;

/**
 * Pre-resolved node on one Native display or caller-owned sampler. A live point follows
 * compatible action pages and expires with the display. Use on its owner's thread.
 * Geometry is distinct from logical visibility. Empty pivots are valid attachment targets.
 */
public interface BonePoint {
    enum Space { LOCAL, MODEL, WORLD }
    enum Geometry { EMPTY, MERGED, INDEPENDENT }
    BoneNode node();
    Geometry geometry();
    boolean valid();
    /** Logical visibility, independent of tracking distance or pack download. */
    boolean visible();
    /** Immutable snapshot of all three spaces. Throws after retirement or before sampling. */
    BonePose pose();
    /** Writes 12 row-major values, without allocating a BonePose. Local/model use author
     * pixels, world uses blocks. Translation is in columns 3, 7, 11. */
    void matrix(Space space,double[] destination,int offset);
}

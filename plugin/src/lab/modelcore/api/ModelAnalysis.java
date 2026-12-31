package lab.modelcore.api;

import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Optional;

/**
 * Immutable measurements from one validated compiler report. Safe to retain across reloads.
 *
 * @param sourceFile relative project path for display, empty if unavailable. Never use it to authorize file access.
 * @param groups motion groups for Ray or Mesh, rigid parts for grouped Native, one for static Native
 * @param samples stored pose samples for Ray and Mesh, pose evaluations for grouped Native, one for static Native
 * @param maxError maximum measured pose error at compiler probes, in the backend's report units
 * @param unitsPerAuthorPixel Ray or Mesh normalization factor, one for Native
 * @param warningCount total warning count in the report
 * @param warnings bounded preview of compiler diagnostics. The complete list remains in models-report.json.
 */
public record ModelAnalysis(ModelInfo model, ModelDetails details, String sourceFile,
                            int cubes, int triangles, int primitives, int bones, int groups,
                            int textureWidth, int textureHeight, int samples, OptionalDouble maxError,
                            double unitsPerAuthorPixel, int warningCount, List<String> warnings, Optional<ImportStats> imports) {
    /** Import totals across the selected source library. Not a count of slots on this carrier. */
    public record ImportStats(int sourceBones,int initiallyHidden,int excludedElements,int roundedAxes,
                              int reflectedAxes,int thinCubes,int sourceClips,int importedClips,int tracks,int bound) {
        public ImportStats {
            if(sourceBones<0 || initiallyHidden<0 || excludedElements<0 || roundedAxes<0 || reflectedAxes<0 ||
                thinCubes<0 || sourceClips<0 || importedClips<0 || tracks<0 || bound<0 || bound>tracks)
                throw new IllegalArgumentException("invalid import statistics");
        }
        public int unbound() { return tracks-bound; }
        public OptionalDouble bindingRate() {
            return tracks==0?OptionalDouble.empty():OptionalDouble.of((double)bound/tracks);
        }
    }
    public ModelAnalysis(ModelInfo model, ModelDetails details, String sourceFile,
                         int cubes, int triangles, int primitives, int bones, int groups,
                         int textureWidth, int textureHeight, int samples, OptionalDouble maxError,
                         double unitsPerAuthorPixel, int warningCount, List<String> warnings) {
        this(model,details,sourceFile,cubes,triangles,primitives,bones,groups,textureWidth,textureHeight,
            samples,maxError,unitsPerAuthorPixel,warningCount,warnings,Optional.empty());
    }
    public ModelAnalysis {
        Objects.requireNonNull(imports);
        Objects.requireNonNull(model);
        Objects.requireNonNull(details);
        Objects.requireNonNull(sourceFile);
        warnings = List.copyOf(warnings);
        if (cubes < 0 || triangles < 0 || primitives < 0 || bones < 0 || groups < 1
            || textureWidth < 1 || textureHeight < 1 || samples < 0 || warningCount < warnings.size()
            || !(unitsPerAuthorPixel > 0) || !Double.isFinite(unitsPerAuthorPixel)
            || maxError.orElse(0) < 0 || !Double.isFinite(maxError.orElse(0) / unitsPerAuthorPixel))
            throw new IllegalArgumentException("invalid model measurements");
    }

    /** Compiler probe error in source pixels. This excludes network sampling and client interpolation. */
    public OptionalDouble maxErrorAuthorPixels() {
        return maxError.isEmpty() ? OptionalDouble.empty() : OptionalDouble.of(maxError.getAsDouble() / unitsPerAuthorPixel);
    }

    /** Full-detail logical display count. Actual per-viewer counts depend on distance and frame playback. */
    public int displayCount() { return details.capabilities().contains("native_motion") ? groups : 1; }

    /** Union over all clips, in blocks relative to the display origin. */
    public ModelDetails.Bounds bounds() { return details.bounds(); }

    /** Motion bounds for one clip in catalog order. */
    public ModelDetails.Bounds bounds(int clip) {
        if (clip < 0 || clip >= details.animationBounds().size())
            throw new IllegalArgumentException("unknown animation index " + clip + " for " + model.id());
        return details.animationBounds().get(clip);
    }
}

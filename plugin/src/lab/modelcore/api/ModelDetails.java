package lab.modelcore.api;

import java.util.Set;

/** Immutable, versioned compiler metadata. Bounds include motion and are relative to the display origin, in blocks. */
public record ModelDetails(String backend, Set<String> capabilities, Bounds bounds,
                           String resourceVersion, String protocol, int tileVersion, java.util.List<Bounds> animationBounds,
                           Components.Index components,java.util.List<String> menuViewports,
                           java.util.Map<String,MenuRegion> menuRegions) {
    /** Clipped logical chest coordinates relative to the first item cell. Right and bottom are exclusive. */
    public record MenuRegion(int left,int top,int right,int bottom) {
        public MenuRegion {
            if(left< -128 || top< -128 || right>382 || bottom>382 || left>=right || top>=bottom)
                throw new IllegalArgumentException("Invalid clipped viewport rectangle");
        }
        public boolean overlaps(MenuRegion other) {
            return left<other.right && right>other.left && top<other.bottom && bottom>other.top;
        }
        public boolean insidePreview() { return left>=0 && top>=0 && right<=162 && bottom<=90; }
    }
    /** Revision 5 catalogs have no region metadata. */
    public ModelDetails(String backend,Set<String> capabilities,Bounds bounds,String resourceVersion,
                        String protocol,int tileVersion,java.util.List<Bounds> animationBounds,Components.Index components,
                        java.util.List<String> menuViewports) {
        this(backend,capabilities,bounds,resourceVersion,protocol,tileVersion,animationBounds,components,
             menuViewports,java.util.Map.of());
    }
    /** Ordered layout ids in the current resource version. Previous catalogs expose an empty list. */
    public ModelDetails(String backend,Set<String> capabilities,Bounds bounds,String resourceVersion,
                        String protocol,int tileVersion,java.util.List<Bounds> animationBounds,Components.Index components) {
        this(backend,capabilities,bounds,resourceVersion,protocol,tileVersion,animationBounds,components,java.util.List.of());
    }
    public ModelDetails(String backend,Set<String> capabilities,Bounds bounds,String resourceVersion,
                        String protocol,int tileVersion,java.util.List<Bounds> animationBounds) {
        this(backend,capabilities,bounds,resourceVersion,protocol,tileVersion,animationBounds,Components.Index.EMPTY);
    }
    public ModelDetails {
        capabilities = Set.copyOf(capabilities);
        animationBounds = java.util.List.copyOf(animationBounds);
        menuViewports = java.util.List.copyOf(menuViewports);
        menuRegions=java.util.Map.copyOf(menuRegions);
        if(!menuRegions.isEmpty() && !menuRegions.keySet().equals(Set.copyOf(menuViewports)))
            throw new IllegalArgumentException("Viewport region metadata does not match its profile table");
        if(menuViewports.size()>16 || Set.copyOf(menuViewports).size()!=menuViewports.size()
                || menuViewports.stream().anyMatch(id->!id.matches("[a-z0-9_.-]{1,48}")))
            throw new IllegalArgumentException("Invalid or duplicate menu viewport id");
    }

    public boolean supportsAnimation() { return capabilities.contains("supports_animation") || capabilities.contains("native_motion"); }
    public boolean hasAnimations() { return capabilities.contains("animated"); }
    public boolean supportsGui() { return capabilities.contains("gui"); }
    public boolean supportsTooltip() { return capabilities.contains("model_tooltip"); }
    public boolean supportsWorld() { return capabilities.contains("world"); }
    public boolean supportsNative() { return backend.equals("native") || capabilities.contains("native_variant"); }
    public boolean supportsRay() { return backend.equals("ray"); }
    public boolean supportsMesh() { return backend.equals("mesh"); }
    public boolean supportsDynamicTextures() { return capabilities.contains("animated_textures"); }
    public boolean requiresCoreShader() { return capabilities.contains("needs_core_shader_for_world"); }
    public boolean requiresSubgroup() { return capabilities.contains("requires_subgroup"); }
    /** Direct rendering capabilities. CPU samplers are queried separately through the service. */
    public boolean supportsRuntimeVariables() { return capabilities.contains("runtime_variables"); }
    public boolean supportsBoneControl() { return capabilities.contains("bone_control"); }
    public boolean supportsAnimationLayers() { return capabilities.contains("animation_layers"); }

    public record Bounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        public Bounds {
            if (!(minX <= maxX && minY <= maxY && minZ <= maxZ)
                || !Double.isFinite(maxX - minX + (maxY - minY) + (maxZ - minZ)))
                throw new IllegalArgumentException("invalid bounds");
        }

        public double width() { return maxX - minX; }
        public double height() { return maxY - minY; }
        public double depth() { return maxZ - minZ; }

        /** Uniform display scale for a desired height in blocks. A flat model has no such scale. */
        public double scaleForHeight(double blocks) {
            if (height() == 0) throw new IllegalArgumentException("cannot fit a zero-height model");
            return positiveScale(blocks / height());
        }

        /** Scale about the display origin before translation. */
        public Bounds scaled(double scale) {
            positiveScale(scale);
            return new Bounds(minX * scale, minY * scale, minZ * scale, maxX * scale, maxY * scale, maxZ * scale);
        }

        /** Shift along world axes in blocks. Rotation is not applied. */
        public Bounds translated(double x, double y, double z) {
            return new Bounds(minX + x, minY + y, minZ + z, maxX + x, maxY + y, maxZ + z);
        }

        private static double positiveScale(double scale) {
            if (!(scale > 0) || !Double.isFinite(scale)) throw new IllegalArgumentException("invalid display scale");
            return scale;
        }
    }
}

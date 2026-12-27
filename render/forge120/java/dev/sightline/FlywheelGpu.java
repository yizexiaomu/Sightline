package dev.sightline;

/** Optional Flywheel 1.0.5 indirect renderer support. No Flywheel types in the public API. */
public final class FlywheelGpu {
    public static final String UNIFORM = "sightline_cullDistance";
    public static final String WALL = "sightline_frontWall";
    private static final String FN = "bool _flw_isVisible(uint instanceIndex, uint modelIndex) {";
    private static final String INSTANCE = "flw_transformBoundingSphere(instance, center, radius);";
    private static final String EMBED = "transformBoundingSphere(_flw_matrices[matrixIndex].pose, center, radius);";
    private static final String VIEW = "transformBoundingSphere(flw_view, center, radius);";
    // The embedded sphere is now relative to Flywheel's integer render origin.
    // Subtract the origin before converting to float, including near the world border.
    private static final String PLANE = """
                    if (sightline_frontWall.x != 0) {
                        int slAxis = abs(sightline_frontWall.x) - 1;
                        float slBack = float(sightline_frontWall.y - _flw_renderOrigin[slAxis]);
                        float slGap = center[slAxis] - slBack;
                        if (slGap * float(sign(sightline_frontWall.x)) > abs(radius) + 0.5) return false;
                    }
                    """;
    private static final String GATE = """

                    if (sightline_cullDistance > 0.0) {
                        float sightline_range = sightline_cullDistance + abs(radius) + 0.5;
                        if (dot(center, center) > sightline_range * sightline_range) return false;
                    }
            """;

    private static volatile int patched, fallback, lastDistance;
    private static volatile long bound, active, wallBinds;

    private FlywheelGpu() {}

    /** Only edit a recognized compute function, after both instance and embedding transforms. */
    public static String patch(String src) {
        int fn = src.indexOf(FN);
        if (fn < 0 || src.contains(UNIFORM) || src.contains(WALL) || fn != src.lastIndexOf(FN)) return src;
        int instance = src.indexOf(INSTANCE, fn);
        int embed = src.indexOf(EMBED, instance);
        int view = src.indexOf(VIEW, embed);
        int end = src.indexOf("return isVisible;", fn);
        if (instance <= fn || embed <= instance || view <= embed || end <= view
                || view != src.lastIndexOf(VIEW)) return src;
        int insert = view + VIEW.length();
        boolean origin=src.contains("ivec4 _flw_renderOrigin;");
        return src.substring(0, fn) + "uniform float " + UNIFORM + ";\n"
                + (origin ? "uniform ivec2 " + WALL + ";\n" : "")
                + src.substring(fn, view) + (origin ? PLANE : "") + src.substring(view,insert)
                + GATE + src.substring(insert);
    }

    public static void compiled(boolean success) {
        if (success) patched++;
        else fallback++;
    }

    public static void dispatched(int distance) {
        bound++;
        if (distance > 0) active++;
        lastDistance = distance;
    }
    public static void wallBound() { wallBinds++; }

    public static String diagnostics() {
        return "patched=" + patched + " fallback=" + fallback + " bound=" + bound
                + " active=" + active + " lastDistance=" + lastDistance + " gpuWall=" + wallBinds;
    }
}

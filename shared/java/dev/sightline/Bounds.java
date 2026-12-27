package dev.sightline;

/** Primitive operations on a box, kept independent of the game for property tests. */
public final class Bounds {
    private Bounds() {}

    public static double distanceSquared(double cx, double cy, double cz, double x0, double y0, double z0,
                                         double x1, double y1, double z1) {
        double x = Math.max(0, Math.max(x0 - cx, cx - x1));
        double y = Math.max(0, Math.max(y0 - cy, cy - y1));
        double z = Math.max(0, Math.max(z0 - cz, cz - z1));
        return x*x + y*y + z*z;
    }

    // The support point maximizes the dot product over the entire box.
    public static boolean behind(double cx, double cy, double cz, double fx, double fy, double fz,
                                 double x0, double y0, double z0, double x1, double y1, double z1) {
        return ((fx >= 0 ? x1 : x0) - cx) * fx + ((fy >= 0 ? y1 : y0) - cy) * fy
                + ((fz >= 0 ? z1 : z0) - cz) * fz < -0.0001;
    }
}

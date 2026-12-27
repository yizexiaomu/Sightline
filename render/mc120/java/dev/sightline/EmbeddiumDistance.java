package dev.sightline;

import java.util.Arrays;

/** Independent of frustum, occlusion and shader policy. Test the center of
 * each original quad's conservative bounds, before shader displacement. */
final class EmbeddiumDistance {
    private static final int GROUP = 32;
    private static final int UNKNOWN = 1 << 18;
    // Coordinates in half blocks relative to the packed mesh origin.
    private final int low, high;
    private final int[] groups;
    private double x, y, z, radius2 = Double.NaN;
    int[] runs;
    private int length;

    /** Constructed on the chunk builder, before publication to the render thread. */
    EmbeddiumDistance(int[] boxes) {
        this(boxes,false);
    }

    EmbeddiumDistance(int[] boxes, boolean stableOrder) {
        // Two packed bounds per 32 centers. Index-only resort uploads never
        // reuse this hierarchy, since they can replace the draw order.
        groups = stableOrder && boxes.length >= 128 ? new int[2 * ((boxes.length + GROUP - 1) / GROUP)] : null;
        int a = 63, b = 63, c = 63, d = 0, e = 0, f = 0, unknown = 0;
        int minX = 63, minY = 63, minZ = 63, maxX = 0, maxY = 0, maxZ = 0, missing = 0;
        for (int p = 0; p < boxes.length; p++) {
            int q = boxes[p];
            if (q < 0) {
                unknown = missing = UNKNOWN;
            } else {
                int i = (q & 31) + ((q >>> 15) & 31);
                int j = ((q >>> 5) & 31) + ((q >>> 20) & 31);
                int k = ((q >>> 10) & 31) + ((q >>> 25) & 31);
                a = Math.min(a, i); b = Math.min(b, j); c = Math.min(c, k);
                d = Math.max(d, i); e = Math.max(e, j); f = Math.max(f, k);
                if (groups != null) {
                    minX = Math.min(minX, i); minY = Math.min(minY, j); minZ = Math.min(minZ, k);
                    maxX = Math.max(maxX, i); maxY = Math.max(maxY, j); maxZ = Math.max(maxZ, k);
                }
            }
            if (groups != null && ((p + 1) % GROUP == 0 || p + 1 == boxes.length)) {
                int group = (p / GROUP) * 2;
                groups[group] = minX | minY << 6 | minZ << 12 | missing;
                groups[group + 1] = maxX | maxY << 6 | maxZ << 12;
                minX = minY = minZ = 63;
                maxX = maxY = maxZ = missing = 0;
            }
        }
        low = a | b << 6 | c << 12 | unknown;
        high = d | e << 6 | f << 12;
    }

    void invalidate() { radius2 = Double.NaN; }

    /** A whole section or region can be skipped without inspecting its meshes.
     * The margin includes every representable model protrusion. */
    static boolean inside(int ox, int oy, int oz, int width, int height, int depth, double limit) {
        double dx = Math.abs(Visibility.cameraX() - (ox + width * 0.5 + 0.5)) + width * 0.5 + 7.5;
        double dy = Math.abs(Visibility.cameraY() - (oy + height * 0.5 + 0.5)) + height * 0.5 + 7.5;
        double dz = Math.abs(Visibility.cameraZ() - (oz + depth * 0.5 + 0.5)) + depth * 0.5 + 7.5;
        return dx * dx + dy * dy + dz * dz <= limit;
    }

    /** -1 means unchanged, zero means empty. Reuse both the decision and run
     * storage on turns in place. A camera move, slider edit or resort invalidates it. */
    int visible(int[] boxes, int ox, int oy, int oz, double limit) {
        double cx = (Visibility.cameraX() - ox) * 2, cy = (Visibility.cameraY() - oy) * 2;
        double cz = (Visibility.cameraZ() - oz) * 2;
        if (radius2 == limit && cx == x && cy == y && cz == z) return length;
        x = cx; y = cy; z = cz; radius2 = limit;
        double r2 = limit * 4;
        int state = classify(low, high, cx, cy, cz, r2);
        if (state != 0) return length = state < 0 ? -1 : 0;
        int n = 0, from = 0;
        int step = groups == null ? boxes.length : GROUP;
        for (int start = 0, group = 0; start < boxes.length; start += step, group += 2) {
            int end = Math.min(start + step, boxes.length);
            if (groups != null) {
                state = classify(groups[group], groups[group + 1], cx, cy, cz, r2);
                if (state < 0) continue;
                if (state > 0) {
                    if (start > from) n = add(n, from, start);
                    from = end;
                    continue;
                }
            }
            for (int i = start; i < end; i++) {
                int q = boxes[i];
                if (q < 0) continue;
                double dx = (q & 31) + ((q >>> 15) & 31) - cx;
                double dy = ((q >>> 5) & 31) + ((q >>> 20) & 31) - cy;
                double dz = ((q >>> 10) & 31) + ((q >>> 25) & 31) - cz;
                if (dx * dx + dy * dy + dz * dz <= r2) continue;
                if (i > from) n = add(n, from, i);
                from = i + 1;
            }
        }
        if (from == 0) return length = -1;
        if (from < boxes.length) n = add(n, from, boxes.length);
        return length = n;
    }

    // -1 = wholly inside, +1 = wholly outside, 0 = needs individual tests.
    // Unknown bounds always draw and therefore disable a wholesale rejection.
    private static int classify(int low, int high, double x, double y, double z, double r2) {
        int a = low & 63, b = (low >>> 6) & 63, c = (low >>> 12) & 63;
        int d = high & 63, e = (high >>> 6) & 63, f = high >>> 12;
        if (a == 63) return -1;
        double dx = Math.max(x - a, d - x), dy = Math.max(y - b, e - y), dz = Math.max(z - c, f - z);
        if (dx * dx + dy * dy + dz * dz <= r2) return -1;
        if (low == high) return 1;
        if ((low & UNKNOWN) != 0) return 0;
        dx = Math.max(0, Math.max(a - x, x - d));
        dy = Math.max(0, Math.max(b - y, y - e));
        dz = Math.max(0, Math.max(c - z, z - f));
        return dx * dx + dy * dy + dz * dz > r2 ? 1 : 0;
    }

    private int add(int n, int from, int until) {
        if (runs == null) runs = new int[8];
        else if (runs.length == n) runs = Arrays.copyOf(runs, n * 2);
        runs[n++] = from;
        runs[n++] = until;
        return n;
    }
}

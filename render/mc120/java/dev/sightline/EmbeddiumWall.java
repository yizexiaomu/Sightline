package dev.sightline;

/** A small hierarchy over the current submission order. Only geometry is
 * cached. The wall itself is re-tested on every frame, including after edits. */
final class EmbeddiumWall {
    static final int GROUP = 32;
    private final int[] groups;
    private final int whole;

    EmbeddiumWall(int[] boxes) {
        groups = new int[(boxes.length + GROUP - 1) / GROUP];
        for (int i = 0; i < groups.length; i++) {
            int start = i * GROUP;
            groups[i] = union(boxes, start, Math.min(start + GROUP, boxes.length));
        }
        whole = union(groups, 0, groups.length);
    }

    private static int union(int[] boxes, int from, int until) {
        int x0 = 31, y0 = 31, z0 = 31, x1 = 0, y1 = 0, z1 = 0;
        for (int i = from; i < until; i++) {
            int q = boxes[i];
            if (q < 0) return -1;
            x0 = Math.min(x0, q & 31);
            y0 = Math.min(y0, (q >>> 5) & 31);
            z0 = Math.min(z0, (q >>> 10) & 31);
            x1 = Math.max(x1, (q >>> 15) & 31);
            y1 = Math.max(y1, (q >>> 20) & 31);
            z1 = Math.max(z1, (q >>> 25) & 31);
        }
        return x0 | y0 << 5 | z0 << 10 | x1 << 15 | y1 << 20 | z1 << 25;
    }

    static boolean outside(int q, int x, int y, int z, double pad) {
        return q >= 0 && Visibility.wallBoxOutside(x + (q & 31) - pad, y + ((q >>> 5) & 31) - pad,
                z + ((q >>> 10) & 31) - pad, x + ((q >>> 15) & 31) + pad,
                y + ((q >>> 20) & 31) + pad, z + ((q >>> 25) & 31) + pad);
    }

    boolean wholeOutside(int x, int y, int z, double pad) {
        return outside(whole, x, y, z, pad);
    }

    boolean groupOutside(int i, int x, int y, int z, double pad) {
        return outside(groups[i / GROUP], x, y, z, pad);
    }
}

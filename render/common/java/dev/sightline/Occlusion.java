package dev.sightline;

/**
 * Allocation-free visibility test against opaque unit cubes. A negative answer also
 * covers "unknown". Callers must supply a box enclosing all rendered geometry and
 * treat unloaded cells, transparent models and incomplete cubes as empty.
 */
public final class Occlusion {
    private Occlusion() {}

    @FunctionalInterface
    public interface Solids {
        boolean solid(int x, int y, int z);
    }

    // In empty space this costs at most 32 single-cell lookups. In clutter,
    // secondary projections and full rectangle checks share one hard budget.
    static final int MAX_SLICES = 32;
    static final int MAX_QUERIES = 64;
    static final int EXTRA_SLICES = 4;
    private static final double MIN_DEPTH = 0.25;
    private static final double INSET = 1.0 / 4096.0;
    private static final double MARGIN = 1.0e-6;
    private static final double WORLD_LIMIT = 64_000_000;

    public static boolean hidden(Solids solids, double cx, double cy, double cz,
                                 double minX, double minY, double minZ,
                                 double maxX, double maxY, double maxZ, boolean aggressive) {
        // Reject invalid input before converting to integer voxel coordinates.
        if (!(minX <= maxX && minY <= maxY && minZ <= maxZ
                && minX >= -WORLD_LIMIT && minY >= -WORLD_LIMIT && minZ >= -WORLD_LIMIT
                && maxX <= WORLD_LIMIT && maxY <= WORLD_LIMIT && maxZ <= WORLD_LIMIT
                && Math.abs(cx) <= WORLD_LIMIT && Math.abs(cy) <= WORLD_LIMIT && Math.abs(cz) <= WORLD_LIMIT)) {
            return false;
        }
        double dx = Math.max(minX - cx, cx - maxX);
        double dy = Math.max(minY - cy, cy - maxY);
        double dz = Math.max(minZ - cz, cz - maxZ);
        if (Math.max(dx, Math.max(dy, dz)) <= MIN_DEPTH + INSET) return false;

        // A missed gap on a whole section of terrain can expose the void.
        // Sampling is only permitted for small targets, even in aggressive mode.
        boolean sample = aggressive && maxX - minX <= 4 && maxY - minY <= 4 && maxZ - minZ <= 4;
        if (dx >= dy && dx >= dz) {
            return scan(solids, 0, cx, cy, cz, minX, minY, minZ, maxX, maxY, maxZ, sample);
        }
        if (dy >= dz) {
            return scan(solids, 1, cy, cz, cx, minY, minZ, minX, maxY, maxZ, maxX, sample);
        }
        return scan(solids, 2, cz, cx, cy, minZ, minX, minY, maxZ, maxX, maxY, sample);
    }

    /**
     * Test every voxel visited by a representative ray up to the near surface.
     * Each solid is a candidate for a proof on all three axis-aligned planes.
     * If the complete box is not covered by one wall, prove both halves separately.
     * Only small targets may opt into an additional approximate corner test.
     */
    public static boolean hiddenFull(Solids s, double cx, double cy, double cz,
                                     double x0, double y0, double z0,
                                     double x1, double y1, double z1, boolean aggressive) {
        return full(s, cx, cy, cz, x0, y0, z0, x1, y1, z1, aggressive, 0);
    }

    /**
     * Prove occlusion for every camera in the closed cube centered on (cx,cy,cz)
     * with half-extent margin. The caller may reuse a positive result inside that
     * cube only while the target bounds and all sampled solids remain valid.
     * There is no approximate sampling on this path.
     */
    public static boolean hiddenRegion(Solids s, double cx, double cy, double cz,
                                       double x0, double y0, double z0,
                                       double x1, double y1, double z1, double margin) {
        if (!(margin >= 0 && margin <= WORLD_LIMIT - Math.abs(cx)
                && margin <= WORLD_LIMIT - Math.abs(cy) && margin <= WORLD_LIMIT - Math.abs(cz))) return false;
        return full(s, cx, cy, cz, x0, y0, z0, x1, y1, z1, false, margin);
    }

    private static boolean full(Solids s, double cx, double cy, double cz,
                                double x0, double y0, double z0, double x1, double y1, double z1,
                                boolean aggressive, double margin) {
        if (!(x0 <= x1 && y0 <= y1 && z0 <= z1
                && x0 >= -WORLD_LIMIT && y0 >= -WORLD_LIMIT && z0 >= -WORLD_LIMIT
                && x1 <= WORLD_LIMIT && y1 <= WORLD_LIMIT && z1 <= WORLD_LIMIT
                && Math.abs(cx) <= WORLD_LIMIT && Math.abs(cy) <= WORLD_LIMIT && Math.abs(cz) <= WORLD_LIMIT)) {
            return false;
        }
        // Outside the client world's supported view, a modded/invalid box can
        // otherwise ask for a walk of tens of millions of voxels. Fail open.
        double dx = Math.max(x0 - cx, cx - x1);
        double dy = Math.max(y0 - cy, cy - y1);
        double dz = Math.max(z0 - cz, cz - z1);
        double d = Math.max(dx, Math.max(dy, dz));
        if (d <= MIN_DEPTH + INSET + margin || d > 4096 || x1-x0 > 512 || y1-y0 > 512 || z1-z0 > 512) return false;

        int hit = trace(s, cx, cy, cz, x0, y0, z0, x1, y1, z1,
                (x0+x1)*0.5, (y0+y1)*0.5, (z0+z1)*0.5, true, margin);
        if (hit != PARTIAL) return hit == COVERED;
        if (aggressive && x1-x0 <= 4 && y1-y0 <= 4 && z1-z0 <= 4) {
            for (int k=0;k<8;k++) {
                if (trace(s, cx, cy, cz, x0, y0, z0, x1, y1, z1,
                        (k&1)==0 ? x0 : x1, (k&2)==0 ? y0 : y1, (k&4)==0 ? z0 : z1, false, 0) == CLEAR) return false;
            }
            return true;
        }
        return subdivide(s, cx, cy, cz, x0, y0, z0, x1, y1, z1, 4, margin);
    }

    private static final int CLEAR = 0, PARTIAL = 1, COVERED = 2;
    private static final int FULL_PLANE = Integer.MAX_VALUE - 1;

    // Wrapped box halves overlap at the cut plane. A proof for just one half
    // can never suppress the original target. Stop immediately on an open ray.
    private static boolean subdivide(Solids s, double cx, double cy, double cz,
                                     double x0, double y0, double z0, double x1, double y1, double z1,
                                     int depth, double margin) {
        double w = x1-x0, h = y1-y0, l = z1-z0;
        if (depth == 0 || Math.max(w, Math.max(h, l)) < 0.125) return false;
        // Split a transverse dimension first: this separates sight lines
        // ending behind adjacent walls at different depths.
        double dx = Math.abs((x0+x1)*0.5-cx), dy = Math.abs((y0+y1)*0.5-cy), dz = Math.abs((z0+z1)*0.5-cz);
        double ax = w * (dy+dz), ay = h * (dx+dz), az = l * (dx+dy);
        if (ax >= ay && ax >= az && w > 0) {
            double mid = (x0+x1)*0.5;
            return piece(s,cx,cy,cz,x0,y0,z0,mid,y1,z1,depth-1,margin) && piece(s,cx,cy,cz,mid,y0,z0,x1,y1,z1,depth-1,margin);
        }
        if (ay >= az && h > 0) {
            double mid = (y0+y1)*0.5;
            return piece(s,cx,cy,cz,x0,y0,z0,x1,mid,z1,depth-1,margin) && piece(s,cx,cy,cz,x0,mid,z0,x1,y1,z1,depth-1,margin);
        }
        if (l == 0) return false;
        double mid = (z0+z1)*0.5;
        return piece(s,cx,cy,cz,x0,y0,z0,x1,y1,mid,depth-1,margin) && piece(s,cx,cy,cz,x0,y0,mid,x1,y1,z1,depth-1,margin);
    }

    private static boolean piece(Solids s, double cx, double cy, double cz,
                                 double x0, double y0, double z0, double x1, double y1, double z1,
                                 int depth, double margin) {
        int hit = trace(s, cx, cy, cz, x0, y0, z0, x1, y1, z1,
                (x0+x1)*0.5, (y0+y1)*0.5, (z0+z1)*0.5, true, margin);
        return hit == COVERED || (hit == PARTIAL && subdivide(s,cx,cy,cz,x0,y0,z0,x1,y1,z1,depth,margin));
    }

    private static double entry(double c, double min, double max, double delta) {
        if (c < min) return (min-c)/delta;
        if (c > max) return (max-c)/delta;
        return 0.0;
    }

    // Amanatides-Woo traversal. A ray entering a target at its near side must
    // not be blocked by the target itself, even when aiming at a far corner.
    private static int trace(Solids s, double cx, double cy, double cz,
                             double x0, double y0, double z0, double x1, double y1, double z1,
                             double x, double y, double z, boolean prove, double margin) {
        double dx = x-cx, dy = y-cy, dz = z-cz;
        double stop = Math.max(entry(cx,x0,x1,dx), Math.max(entry(cy,y0,y1,dy), entry(cz,z0,z1,dz)));
        int ix = floor(cx), iy = floor(cy), iz = floor(cz);
        int sx = dx > 0 ? 1 : -1, sy = dy > 0 ? 1 : -1, sz = dz > 0 ? 1 : -1;
        double ux = 1/Math.abs(dx), uy = 1/Math.abs(dy), uz = 1/Math.abs(dz);
        double tx = dx == 0 ? Double.POSITIVE_INFINITY : (sx > 0 ? ix+1-cx : cx-ix)*ux;
        double ty = dy == 0 ? Double.POSITIVE_INFINITY : (sy > 0 ? iy+1-cy : cy-iy)*uy;
        double tz = dz == 0 ? Double.POSITIVE_INFINITY : (sz > 0 ? iz+1-cz : cz-iz)*uz;
        int result = CLEAR;
        int triedX = floor(cx), triedY = floor(cy), triedZ = floor(cz);
        for (;;) {
            double t = Math.min(tx, Math.min(ty, tz));
            if (!(t < stop-1.0e-10)) return result;
            if (tx == t) { ix += sx; tx += ux; }
            if (ty == t) { iy += sy; ty += uy; }
            if (tz == t) { iz += sz; tz += uz; }
            if (!s.solid(ix, iy, iz)) continue;
            if (!prove) return PARTIAL;
            result = PARTIAL;
            if (ix != triedX) {
                triedX = ix;
                if (cover(s,0,ix,iy,iz,cx,cy,cz,x0,y0,z0,x1,y1,z1,FULL_PLANE,margin) < 0) return COVERED;
            }
            if (iy != triedY) {
                triedY = iy;
                if (cover(s,1,iy,iz,ix,cy,cz,cx,y0,z0,x0,y1,z1,x1,FULL_PLANE,margin) < 0) return COVERED;
            }
            if (iz != triedZ) {
                triedZ = iz;
                if (cover(s,2,iz,ix,iy,cz,cx,cy,z0,x0,y0,z1,x1,y1,FULL_PLANE,margin) < 0) return COVERED;
            }
        }
    }

    // D points along the chosen world axis. U,V are the two remaining axes in cyclic order.
    private static boolean scan(Solids s, int axis, double cd, double cu, double cv,
                                double d0, double u0, double v0, double d1, double u1, double v1,
                                boolean sample) {
        int sign = cd < d0 ? 1 : -1;
        double near = sign > 0 ? d0 - cd : cd - d1;
        int start = floor(cd) + sign;
        int end = floor((sign > 0 ? d0 : d1) - sign * INSET);
        int count = (end - start) * sign + 1;
        if (count <= 0) return false;
        int steps = Math.min(count, MAX_SLICES);
        double front = (sign > 0 ? start - cd : cd - start - 1);
        double middle = Math.abs((d0 + d1) * 0.5 - cd);
        double slopeU = ((u0 + u1) * 0.5 - cu) / middle;
        double slopeV = ((v0 + v1) * 0.5 - cv) / middle;
        int budget = MAX_QUERIES;
        int lastU = floor(cu), lastV = floor(cv);
        int cornerMask = 0, sampled = 0;
        for (int i = 0; i < steps && budget > 0; i++) {
            // Resolve every near layer and the last four layers. When far away,
            // spread the remaining checks across the intervening space.
            int offset = i;
            if (count > MAX_SLICES && i >= 16) {
                offset = i >= MAX_SLICES - 4 ? count - MAX_SLICES + i
                        : 16 + (int) ((long) (i - 16) * (count - 20) / (MAX_SLICES - 20));
            }
            double depth = Math.max(MIN_DEPTH, front + offset + INSET);
            if (depth + INSET >= near) break;
            int d = start + sign * offset;
            int u = floor(cu + slopeU * depth);
            int v = floor(cv + slopeV * depth);
            budget--;
            if (!read(s, axis, d, u, v)) continue;

            budget = cover(s, axis, d, u, v, cd, cu, cv, d0, u0, v0, d1, u1, v1, budget, 0);
            if (budget < 0) return true;
            // A diagonal view can hit a wall whose normal differs from D.
            if (u != lastU) {
                lastU = u;
                budget = cover(s, (axis + 1) % 3, u, v, d, cu, cv, cd, u0, v0, d0, u1, v1, d1, budget, 0);
                if (budget < 0) return true;
            }
            if (v != lastV) {
                lastV = v;
                budget = cover(s, (axis + 2) % 3, v, d, u, cv, cd, cu, v0, d0, u0, v1, d1, u1, budget, 0);
                if (budget < 0) return true;
            }
            if (sample && sampled < EXTRA_SLICES) {
                // The center ray and all eight corner rays must hit, possibly
                // at different depths. An opening between rays can be missed.
                sampled++;
                for (int k = 0; k < 8; k++) {
                    if ((cornerMask & (1 << k)) != 0) continue;
                    double ratio = depth / Math.abs(((k & 1) == 0 ? d0 : d1) - cd);
                    int a = floor(cu + (((k & 2) == 0 ? u0 : u1) - cu) * ratio);
                    int b = floor(cv + (((k & 4) == 0 ? v0 : v1) - cv) * ratio);
                    if ((a == u && b == v) || read(s, axis, d, a, b)) cornerMask |= 1 << k;
                }
                if (cornerMask == 255) return true;
            }
        }
        return false;
    }

    /**
     * Return -1 for a proof, or the remaining query budget. Every segment from
     * the camera to the box crosses this plane strictly before its endpoint.
     * Projected extrema of U (and likewise V) occur at the near or far depth,
     * selected by the sign of the transverse displacement. The resulting
     * rectangle contains the complete silhouette, including perspective spread.
     * A proof requires every cell touched by the expanded rectangle to be solid.
     */
    private static int cover(Solids s, int axis, int d, int knownU, int knownV,
                             double cd, double cu, double cv,
                             double d0, double u0, double v0, double d1, double u1, double v1, int budget, double margin) {
        double near, far, front;
        if (cd < d0) {
            near = d0 - cd;
            far = d1 - cd;
            front = d - cd;
        } else if (cd > d1) {
            near = cd - d1;
            far = cd - d0;
            front = cd - d - 1;
        } else {
            return budget;
        }
        // Place the proof plane strictly between the entire eye cube and
        // the entire target, inside the tested voxel slab. Reject slabs the
        // camera could enter, even when their center ray is blocked.
        if (front < margin) return budget;
        double depth = Math.max(MIN_DEPTH + margin, front + INSET);
        if (depth + INSET >= near) return budget;

        // The interpolation fraction t=(depth-e)/(targetDepth-e) decreases
        // in both eye offset e and targetDepth. Thus all lenses and endpoints
        // use t in [distant, close]. For any t in this interval, (1-t)*eyeU
        // + t*targetU increases in both U coordinates. Take extrema over the
        // resulting linear functions of t, and repeat for V.
        double close = (depth + margin) / (near + margin);
        double distant = (depth - margin) / (far - margin);
        double cu0 = cu-margin, cu1 = cu+margin, cv0 = cv-margin, cv1 = cv+margin;
        int left = floor(cu0 + (u0-cu0) * (u0 < cu0 ? close : distant) - MARGIN);
        int right = floor(cu1 + (u1-cu1) * (u1 > cu1 ? close : distant) + MARGIN);
        int low = floor(cv0 + (v0-cv0) * (v0 < cv0 ? close : distant) - MARGIN);
        int high = floor(cv1 + (v1-cv1) * (v1 > cv1 ? close : distant) + MARGIN);
        long area = (long) (right - left + 1) * (high - low + 1);
        boolean inside = left <= knownU && knownU <= right && low <= knownV && knownV <= high;
        if (area > budget + (inside ? 1 : 0)) return budget;
        for (int b = low; b <= high; b++) {
            for (int a = left; a <= right; a++) {
                if (a == knownU && b == knownV) continue;
                budget--;
                if (!read(s, axis, d, a, b)) return budget;
            }
        }
        return -1;
    }

    private static int floor(double n) {
        return (int) Math.floor(n);
    }

    private static boolean read(Solids s, int axis, int d, int u, int v) {
        return switch (axis) {
            case 0 -> s.solid(d, u, v);
            case 1 -> s.solid(v, d, u);
            default -> s.solid(u, v, d);
        };
    }
}

package dev.sightline;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Per-frame, full-key cache. Misses use the client chunk cache without requesting new
 * chunks. No chunk or world reference survives a frame. A budget miss means unknown.
 */
final class FrameSolids implements Occlusion.Solids {
    private static final int SIZE = 1 << 14;
    private final long[] keys = new long[SIZE];
    private final int[] stamps = new int[SIZE];
    private final boolean[] opaque = new boolean[SIZE];
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private int stamp;
    private int remaining;
    private boolean exhaustive;
    private static final int RADIUS = 33;
    private static final int SIDE = RADIUS * 2 + 3;
    private final int[] ceilings = new int[SIDE * SIDE], ceilingFrames = new int[SIDE * SIDE];

    void reset(boolean full) {
        if (++stamp == 0) {
            java.util.Arrays.fill(stamps, 0);
            java.util.Arrays.fill(ceilingFrames, 0);
            stamp = 1;
        }
        exhaustive = full;
        remaining = 24_576;
    }

    boolean available() { return exhaustive || remaining > 0; }

    /**
     * A rectangle enclosing the center ray gives a cheap open-sky proof.
     * Each quadrant uses a camera-rooted 2D prefix maximum. It is built lazily
     * for this frame, once per chunk, even for hundreds of thousands of quads.
     * When uncertain we fall back to an ordinary full traversal.
     */
    boolean clearToFace(double cx, double cy, double cz, double x, double y, double z) {
        int ox = (int)Math.floor(cx), oz = (int)Math.floor(cz);
        int tx = (int)Math.floor(x), tz = (int)Math.floor(z);
        int dx = (tx >> 4) - (ox >> 4), dz = (tz >> 4) - (oz >> 4);
        if (Math.abs(dx) > RADIUS || Math.abs(dz) > RADIUS) return false;
        return Math.min(cy,y) >= ceiling(ox, oz, dx, dz, Integer.compare(tx, ox), Integer.compare(tz, oz));
    }

    // A ray only visits columns between its endpoints. In the camera chunk
    // restrict each axis to the correct side of the eye, including the eye's
    // own column. A wall behind the camera must not poison the opposite prefix.
    // For nonzero offsets the sign is implicit. Offset zero has three cache keys.
    private int ceiling(int ox, int oz, int dx, int dz, int sx, int sz) {
        int i = (dz+sz+RADIUS+1)*SIDE + dx+sx+RADIUS+1;
        if (ceilingFrames[i] == stamp) return ceilings[i];
        int upper = Integer.MIN_VALUE;
        if (dx != 0) upper = ceiling(ox,oz,dx-sx,dz,sx,sz);
        if (dz != 0) upper = Math.max(upper, ceiling(ox,oz,dx,dz-sz,sx,sz));
        int u = ox >> 4, v = oz >> 4;
        ClientLevel level = Minecraft.getInstance().level;
        ChunkSource source = level == null ? null : level.getChunkSource();
        ChunkAccess chunk = source == null ? null : source.getChunkNow(u+dx, v+dz);
        if (chunk == null || !chunk.hasPrimedHeightmap(Heightmap.Types.WORLD_SURFACE)) {
            upper = Integer.MAX_VALUE;
        } else {
            Heightmap heights = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE);
            int minX = dx == 0 && sx >= 0 ? ox & 15 : 0;
            int maxX = dx == 0 && sx <= 0 ? ox & 15 : 15;
            int minZ = dz == 0 && sz >= 0 ? oz & 15 : 0;
            int maxZ = dz == 0 && sz <= 0 ? oz & 15 : 15;
            for (int z=minZ;z<=maxZ;z++) {
                for (int x=minX;x<=maxX;x++) {
                    int h = heights.getFirstAvailable(x,z);
                    // Ignore up to four non-occluding surface blocks (e.g. tall grass).
                    // The highest untested layer remains a conservative upper bound.
                    int lower = Math.max(h-4, upper);
                    while (h > lower && !solid(((u+dx)<<4)+x,h-1,((v+dz)<<4)+z)) h--;
                    upper = Math.max(upper, h);
                }
            }
        }
        ceilingFrames[i] = stamp;
        return ceilings[i] = upper;
    }

    @Override
    public boolean solid(int x, int y, int z) {
        long key = BlockPos.asLong(x, y, z);
        int slot = (int)((key * 0x9E3779B97F4A7C15L) >>> 50);
        if (stamps[slot] == stamp && keys[slot] == key) return opaque[slot];
        if (!exhaustive) {
            if (remaining <= 0) return false;
            remaining--;
        }
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return false;
        ChunkSource source = level.getChunkSource();
        LevelChunk chunk = source.getChunkNow(x >> 4, z >> 4);
        boolean result = false;
        if (chunk != null) {
            BlockBehaviour.BlockStateBase state = chunk.getBlockState(pos.set(x, y, z));
            result = state.isSolidRender(level, pos) && state.getLightBlock(level, pos) == 15
                    && state.getRenderShape() == RenderShape.MODEL && state.getFluidState().isEmpty();
        }
        stamps[slot] = stamp;
        keys[slot] = key;
        opaque[slot] = result;
        return result;
    }
}

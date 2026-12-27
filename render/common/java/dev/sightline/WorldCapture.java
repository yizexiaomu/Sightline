package dev.sightline;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ChunkSource;

/**
 * Client render thread only. Never request a chunk, and never retain a live
 * level, palette, section, mutable position or block state in a worker task.
 * Result arrays are immutable after publication. null means not loaded.
 */
public final class WorldCapture {
    private static final long[] EMPTY = new long[64];

    private WorldCapture() {}

    // Only complete masks are published. Between slices there is no retained
    // reference to the world, chunk, section or palette. A dirty tile discards
    // its scratch mask before the renderer can resume the next slice.
    static final class Slice {
        private long[] mask;
        private int word;
        long[] step(int sx, int sy, int sz) {
            ClientLevel level = Minecraft.getInstance().level;
            if (level == null) return EMPTY;
            LevelHeightAccessor heights = level;
            int index = heights.getSectionIndexFromSectionY(sy);
            if (index < 0 || index >= heights.getSectionsCount()) return EMPTY;
            ChunkSource source = level.getChunkSource();
            ChunkAccess chunk = source.getChunkNow(sx, sz);
            if (chunk == null) return EMPTY;
            LevelChunkSection section = chunk.getSection(index);
            if (section == null || section.hasOnlyAir()) return EMPTY;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            int end=word+8;
            for (; word<end; word++) {
                long bits = 0L;
                int y = word >>> 2;
                int baseZ = (word & 3) << 2;
                for (int bit = 0; bit < 64; bit++) {
                    int x = bit & 15;
                    int z = baseZ + (bit >>> 4);
                    BlockBehaviour.BlockStateBase state = section.getBlockState(x, y, z);
                    if (state.isAir() || state.getRenderShape() != RenderShape.MODEL || !state.getFluidState().isEmpty()) continue;
                    pos.set((sx << 4) + x, (sy << 4) + y, (sz << 4) + z);
                    if (state.isSolidRender(level, pos) && state.getLightBlock(level, pos) == 15) bits |= 1L << bit;
                }
                if (bits != 0L) {
                    if (mask == null) mask = new long[64];
                    mask[word] = bits;
                }
            }
            return word==64 ? (mask==null ? EMPTY : mask) : null;
        }
    }
    public static long[] copy(int sx, int sy, int sz) {
        Slice piece=new Slice();
        long[] data;
        do { data=piece.step(sx,sy,sz); } while (data==null);
        return data;
    }
}

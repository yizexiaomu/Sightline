package dev.sightline;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.WeakHashMap;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

/** Skip the per-entry pose, buffer, and dispatcher setup for invisible local renderers. */
public final class FastBlockArrays {
    private FastBlockArrays() {}
    private static long retained, rebuilt;
    public static String diagnostics() { return "blockRetained="+retained+" blockRebuilt="+rebuilt; }
    private static final WeakHashMap<BlockEntity[],Entry> cache=new WeakHashMap<>();
    private static final BlockEntity[] EMPTY=new BlockEntity[0];
    private static final WeakReference<BlockEntity[]> NONE=new WeakReference<>(EMPTY);
    private static final class Entry {
        long version=-1, view=-1, rebuilt=-1, validated=-1;
        final WeakReference<BlockEntity[]> original;
        WeakReference<BlockEntity[]> filtered;
        int[] dropped;
        long[] accepted;
        int acceptedCount;
        boolean global, checked, stable;
        Entry(BlockEntity[] input) { original=new WeakReference<>(input); }

        // Record indices, not game objects. The source may outlive the level only
        // through the renderer. One partial result array at most per new view.
        BlockEntity[] compact(BlockEntity[] input,int count,BlockEntity[] previous,boolean same) {
            if (count==0) { filtered=original; return input; }
            if (count==input.length) { filtered=NONE; return EMPTY; }
            // Embeddium sections own immutable source arrays. Check the actual
            // references as well as the indices before returning the old result,
            // so an in-place replacement by another renderer cannot be missed.
            if (same && previous!=null && previous.length==input.length-count) {
                int skip=0;
                for (int i=0;i<input.length;i++) {
                    if (skip<count && dropped[skip]==i) { skip++; continue; }
                    if (previous[i-skip]!=input[i]) { same=false; break; }
                }
                if (same) { retained++; return previous; }
            }
            rebuilt++;
            BlockEntity[] out=new BlockEntity[input.length-count];
            int from=0;
            for (int i=0;i<count;i++) {
                int to=dropped[i];
                if (to!=from) System.arraycopy(input,from,out,from-i,to-from);
                from=to+1;
            }
            if (from<input.length) System.arraycopy(input,from,out,from-count,input.length-from);
            filtered=new WeakReference<>(out);
            return out;
        }
    }
    public static BlockEntity[] filter(BlockEntity[] input,boolean global) {
        if (WallCaster.active()) return WallCaster.filter(input);
        if (input==null || input.length==0) return input;
        boolean checked=!global && Visibility.blockOcclusionActive();
        if (!checked && !Visibility.earlyBlocksActive()) return input;
        if (global && Settings.distance==0) return input;
        long version=Visibility.visibilityGeneration();
        long view=Visibility.blockViewGeneration();
        Entry e=cache.computeIfAbsent(input,Entry::new);
        BlockEntity[] result=e.filtered==null ? null : e.filtered.get();
        boolean reuse=e.global==global && e.checked==checked && result!=null && e.view==view;
        if (reuse && e.version!=version) {
            // Only ordinary chest arrays with a stable camera and a mostly open
            // view qualify. Refresh pending worker proofs at least every 8 frames.
            reuse=e.stable && Visibility.terrainFrame()-e.rebuilt<8
                    && (e.validated==version || BlockBatch.revalidate(input,e.dropped,input.length-result.length));
            if (reuse) e.validated=version;
        }
        if (!reuse) {
            if (checked) BlockBatch.prepare(input.length);
            int count=0;
            boolean same=result!=null && e.dropped!=null;
            boolean stable=checked && input.length>=16 && e.view==view && !Visibility.wallBoxActive();
            e.acceptedCount=0;
            if (e.accepted!=null) Arrays.fill(e.accepted,0L);
            for (int i=0;i<input.length;i++) {
                BlockEntity be=input[i];
                if (be==null) { stable=false; continue; }
                if (stable && be.getClass()!=ChestBlockEntity.class) stable=false;
                if (!Visibility.beyondLimit(be.getBlockPos())) {
                    if (!checked) continue;
                    int decision=BlockBatch.classify(be);
                    if (decision==BlockBatch.FALLBACK) { stable=false; continue; }
                    if (decision==BlockBatch.KEEP) {
                        int index=i-count;
                        if (e.accepted==null) e.accepted=new long[(input.length+63)>>>6];
                        e.accepted[index>>>6]|=1L<<(index&63);
                        e.acceptedCount++;
                        continue;
                    }
                } else stable=false;
                if (e.dropped==null) e.dropped=new int[input.length];
                if (same && e.dropped[count]!=i) same=false;
                e.dropped[count++]=i;
            }
            result=e.compact(input,count,result,same);
            e.stable=stable && count<=input.length/3;
            e.rebuilt=Visibility.terrainFrame();e.view=view;e.validated=version;
            e.version=version;e.global=global;e.checked=checked;
        }
        BlockBatch.dispatched(e.acceptedCount>0 ? e.filtered : null,
                e.acceptedCount==result.length ? null : e.accepted);
        Visibility.countEarlyBlocks(input.length-result.length,reuse);
        return result.length==0 ? null : result;
    }
}

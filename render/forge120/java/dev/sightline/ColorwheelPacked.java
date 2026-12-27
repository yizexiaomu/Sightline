package dev.sightline;

import dev.djefrey.colorwheel.engine.ClrwlMeshPool;
import dev.engine_room.flywheel.backend.gl.TextureBuffer;
import dev.engine_room.flywheel.backend.gl.buffer.GlBuffer;
import dev.engine_room.flywheel.backend.util.AtomicBitSet;
import java.util.Arrays;
import java.util.BitSet;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL45;

/** Ordered GPU-only gather for a fragmented Colorwheel instance batch. */
public final class ColorwheelPacked {
    public interface Source { ColorwheelPacked sightline$packed(); }
    public interface DirtySource { AtomicBitSet sightline$changedRows(); }
    private static long submissions, saved, builds, hits, tails, spills, copiedBytes;
    private static long patchCopies, hiddenUpdates, trimmedBytes;
    private static final long MAX_SPILL_BYTES = 16L << 20;

    private final GlBuffer source;
    private final int stride;
    private int spill, previousBuffer, previousCount, previousVisible, used;
    private long spillBytes, previousLayout, previousEvaluation, previousCapacity;
    private int[] spans = new int[0];
    private final BitSet pending = new BitSet();
    private final AtomicBitSet.BitSpanConsumer markChanged = this::markChanged;
    private boolean valid, tail, bitmap;
    private int[] previousMask=new int[0];
    private ColorwheelIndirect indirect;
    private GpuOwnerKernel ownerKernel;
    private float[] owners;
    private boolean ownerValid,justPrepared,ownerIndexed,declinedRows;
    private long ownerView;
    private int ownerSource,ownerIndices,ownerFirst,ownerBase,ownerDepth;

    public ColorwheelPacked(GlBuffer source, int stride) {
        this.source = source;
        this.stride = stride;
    }

    public static String diagnostics() {
        return " packedDraws=" + submissions + " savedDraws=" + saved + " packBuilds=" + builds
                + " packHits=" + hits + " tailDraws=" + tails + " spillDraws=" + spills
                + " packBytes=" + copiedBytes + " packPatches=" + patchCopies + " hiddenUpdates=" + hiddenUpdates
                + " packTrimmed=" + trimmedBytes + ColorwheelIndirect.diagnostics()+GpuOwnerKernel.diagnostics();
    }

    public void changed() { ownerValid=false; valid = false; pending.clear(); }

    // A full reallocation in 1.2.1 always increases capacity. For sub-data writes keep the union
    // of changed source rows until the next main pass, including updates during shadow frames.
    public void changed(AtomicBitSet rows) {
        // An index list points into the original VBO. A pure pose/light
        // upload cannot stale it. Membership updates still invalidate data.
        if (!ownerIndexed) ownerValid=false;
        if (!valid) return;
        if (source.handle() != previousBuffer || source.size() != previousCapacity || rows.isEmpty()) {
            changed();
            return;
        }
        rows.forEachSetSpan(markChanged);
    }

    private void markChanged(int first, int last) {
        // Flywheel's span callback has inclusive endpoints, as used by writeChanged().
        if (first < 0 || last < first || last >= previousCount) {
            changed();
            return;
        }
        if (valid) pending.set(first, last+1);
    }

    public void close() {
        valid = false;
        if (indirect!=null) indirect.close();
        if (ownerKernel!=null) ownerKernel.close();
        ownerKernel=null;owners=null;ownerValid=false;
        if (spill != 0) GL15.glDeleteBuffers(spill);
        spill = 0;
        spillBytes = 0;
    }

    boolean prepareOwners(ClrwlMeshPool.PooledMesh mesh,float[] data,GpuOwnerKernel.Batch batch,
                          double eyeX,double eyeY,double eyeZ,int distance,int depth) {
        int original=source.handle(),count=data.length/12;
        long bytes=(long)count*stride;
        if ((depth==0 && !GpuOcclusion.ownerFrustum()) || original<=0 || stride<=0 || (stride&15)!=0 || count<128 || count>4096
                || bytes>source.size() || source.size()>(128L<<20) || bytes>MAX_SPILL_BYTES
                || bytes>16L*TextureBuffer.MAX_TEXELS || mesh.indexCount()<=0 || mesh.firstIndex()<0
                || mesh.baseVertex()<0 || !GpuOwnerKernel.initialize()) return false;
        if (ownerKernel==null) ownerKernel=new GpuOwnerKernel();
        if (owners!=data) {
            if (!ownerKernel.upload(data)) return false;
            owners=data;ownerValid=false;declinedRows=false;
        }
        long view=Visibility.blockViewGeneration();
        boolean same=ownerValid && ownerDepth==depth && ownerView==view && ownerSource==original && ownerIndices==mesh.indexCount()
                && ownerFirst==mesh.firstIndex() && ownerBase==mesh.baseVertex();
        if (!same) {
            valid=false; pending.clear();
            ownerValid=false;
            ownerIndexed=GpuRowIndex.ENABLED && !declinedRows && batch!=null
                    && ownerKernel.queueRows(batch,count,mesh.indexCount(),mesh.firstIndex(),mesh.baseVertex());
            if (!ownerIndexed && !allocateSpill(bytes,16L*TextureBuffer.MAX_TEXELS)) return false;
            if (ownerIndexed) {
                // The prepass publishes the row table before the first draw.
            } else if (batch!=null) {
                if (!ownerKernel.queue(batch,original,spill,stride,count,mesh.indexCount(),mesh.firstIndex(),mesh.baseVertex()))
                    return false;
            } else {
                ownerKernel.gather(original,spill,stride,count,mesh.indexCount(),mesh.firstIndex(),mesh.baseVertex(),
                        depth,GpuOcclusion.ownerWidth(),GpuOcclusion.ownerHeight(),GpuOcclusion.ownerHistory(),
                        GpuOcclusion.ownerCurrent(),GpuOcclusion.ownerPrevious(),eyeX,eyeY,eyeZ,distance);
                if (!GpuOwnerKernel.available()) return false;
            }
            justPrepared=true;
            ownerValid=true;ownerDepth=depth;ownerView=view;ownerSource=original;
            ownerIndices=mesh.indexCount();ownerFirst=mesh.firstIndex();ownerBase=mesh.baseVertex();
        }
        return true;
    }

    boolean drawOwners(ClrwlMeshPool.PooledMesh mesh,TextureBuffer texture,float[] data,
                       double eyeX,double eyeY,double eyeZ,int distance) {
        // Validate again after shader/material setup. A VBO upload or a change
        // in terrain between the filter and the draw invalidates the prepass.
        if (!prepareOwners(mesh,data,null,eyeX,eyeY,eyeZ,distance,GpuOcclusion.ownerDepth(false))) return false;
        if (ownerIndexed) {
            // ClrwlInstancedDraw.render has already bound the current source VBO.
            if (ownerKernel.drawRows(!justPrepared)) {
                justPrepared=false;submissions++;return true;
            }
            // The material can select a fallback shader after the prepass, or
            // another draw list may have overwritten a shared table. Never
            // submit the indexed command through an unverified program.
            ownerValid=ownerIndexed=false;
            declinedRows=true;
            if (!prepareOwners(mesh,data,null,eyeX,eyeY,eyeZ,distance,GpuOcclusion.ownerDepth(false))) return false;
        }
        int original=source.handle();
        texture.bind(spill);
        try { ownerKernel.draw(!justPrepared); justPrepared=false; }
        finally { texture.bind(original); }
        submissions++;
        return true;
    }

    boolean drawMasked(ClrwlMeshPool.PooledMesh mesh, TextureBuffer texture, ColorwheelMask mask,
                       long layout, long evaluation) {
        ownerValid=false;
        int original=source.handle(), count=mask.data[5], visible=mask.visible;
        long capacity=source.size(), bytes=(long)visible*stride;
        if (original<=0 || stride<=0 || (stride&15)!=0 || count<=visible || visible<=0
                || count<ColorwheelMask.MIN_ROWS || count>ColorwheelMask.MAX_ROWS
                || (long)count*stride>capacity || capacity>(128L<<20)
                || bytes>MAX_SPILL_BYTES || bytes>16L*TextureBuffer.MAX_TEXELS) return false;
        boolean same=valid && bitmap && previousBuffer==original && previousCapacity==capacity
                && previousCount==count && previousVisible==visible && previousLayout==layout
                && (evaluation==previousEvaluation || mask.matches(previousMask));
        // Sparse writes are cheaper as copies. Rebuild highly fragmented, dirty batches in
        // one dispatch instead of executing one GL copy per visible interval.
        boolean reuse=same;
        if (same && !pending.isEmpty()) {
            if (used==0) {
                spans=mask.expand(spans);
                used=2*mask.runs;
            }
            // Invisible rows do not dirty the compact VBO. A contiguous update to one
            // visible span still costs only one copy, regardless of its length.
            reuse=!ColorwheelMask.fragmented(pending,spans,used);
            if (reuse) patch(original,0L);
        }
        if (reuse) {
            hits++;
        } else {
            if (!ColorwheelIndirect.initialize()) return false;
            valid=false;
            if (!allocateSpill(bytes,16L*TextureBuffer.MAX_TEXELS)) return false;
            if (indirect==null) indirect=new ColorwheelIndirect();
            if (!indirect.gather(original,spill,stride,mask,mesh.indexCount(),mesh.firstIndex(),mesh.baseVertex()))
                return false;
            previousMask=mask.snapshot(previousMask);
            previousBuffer=original;
            previousCapacity=capacity;
            previousCount=count;
            previousVisible=visible;
            previousLayout=layout;
            used=0;
            tail=false;
            pending.clear();
            valid=bitmap=true;
            builds++;
            copiedBytes+=bytes;
        }
        previousEvaluation=evaluation;
        texture.bind(spill);
        try {
            // A different mesh of the same model may share this instancer. Only the fresh
            // gather owns a command for this mesh. Cache hits need no dispatch or GL queries.
            if (reuse) mesh.draw(visible);
            else indirect.draw();
        } finally { texture.bind(original); }
        submissions++;
        spills++;
        saved+=mask.runs-1;
        return true;
    }

    private boolean allocateSpill(long bytes,long textureLimit) {
        if (spillBytes<bytes) {
            if (spill==0) spill=GL45.glCreateBuffers();
            if (spill==0) return false;
            spillBytes=Math.min(MAX_SPILL_BYTES,Math.min(textureLimit,bytes+(bytes>>2)));
            GL45.glNamedBufferData(spill,spillBytes,GL15.GL_DYNAMIC_DRAW);
        }
        return true;
    }

    public boolean draw(ClrwlMeshPool.PooledMesh mesh, TextureBuffer texture, int uniform, int[] runs,
                        int length, int count, int visible, long layout, long evaluation) {
        int original = source.handle();
        ownerValid=false;
        if (!prepare(original, source.size(), runs, length, count, visible, layout, evaluation)) return false;
        if (tail) {
            GL20.glUniform1i(uniform, count);
            try { mesh.draw(visible); }
            finally { GL20.glUniform1i(uniform, 0); }
            tails++;
        } else {
            texture.bind(spill);
            try { mesh.draw(visible); }
            finally { texture.bind(original); }
            spills++;
        }
        submissions++;
        saved += length / 2 - 1;
        return true;
    }

    boolean prepare(int original, long capacity, int[] runs, int length, int count, int visible,
                    long layout, long evaluation) {
        if (original <= 0 || stride <= 0 || (stride & 15) != 0 || count <= visible || visible <= 0
                || length < 2 || (length & 1) != 0 || length > runs.length) return false;
        long sourceBytes = (long) count * stride, bytes = (long) visible * stride;
        long textureLimit = 16L * TextureBuffer.MAX_TEXELS;
        if (sourceBytes > capacity || sourceBytes > textureLimit) return false;
        boolean fits = sourceBytes + bytes <= Math.min(capacity, textureLimit);
        if (valid && !bitmap && original == previousBuffer && capacity == previousCapacity
                && layout == previousLayout && count == previousCount
                && visible == previousVisible && used == length && tail == fits
                && (evaluation == previousEvaluation || Arrays.equals(runs, 0, length, spans, 0, used))) {
            if (!pending.isEmpty()) patch(original, sourceBytes);
            previousEvaluation = evaluation;
            hits++;
            return true;
        }
        var caps=GL.getCapabilities();
        if ((!caps.OpenGL45 && !caps.GL_ARB_direct_state_access) || caps.glCopyNamedBufferSubData==0
                || (!fits && (bytes > MAX_SPILL_BYTES || caps.glCreateBuffers==0 || caps.glNamedBufferData==0))) return false;
        valid = false;
        // The original prefix is reserved for Colorwheel (including shadows, crumbling and updates).
        // Every source interval is disjoint from its destination, including same-name copies.
        int sum = 0, end = 0;
        for (int i = 0; i < length; i += 2) {
            int first = runs[i], n = runs[i+1];
            if (first < end || n <= 0 || first > count - n) return false;
            end = first + n;
            sum += n;
        }
        if (sum != visible) return false;
        if (!fits && !allocateSpill(bytes,textureLimit)) return false;
        bitmap=false;
        int destination = fits ? original : spill;
        long pointer = fits ? sourceBytes : 0L;
        for (int i = 0; i < length; i += 2) {
            long chunk = (long) runs[i+1] * stride;
            GL45.glCopyNamedBufferSubData(original, destination, (long) runs[i] * stride, pointer, chunk);
            pointer += chunk;
        }
        if (spans.length < length) spans = new int[length];
        System.arraycopy(runs, 0, spans, 0, length);
        previousBuffer = original;
        previousCapacity = capacity;
        previousCount = count;
        previousVisible = visible;
        previousLayout = layout;
        previousEvaluation = evaluation;
        used = length;
        tail = fits;
        pending.clear();
        valid = true;
        builds++;
        copiedBytes += bytes;
        return true;
    }

    private void patch(int original, long sourceBytes) {
        int destination = tail ? original : spill;
        long pointer = tail ? sourceBytes : 0L;
        int next = pending.nextSetBit(0);
        boolean copied = false;
        boolean trim=FlywheelKinetics.active();
        for (int i = 0; i < used && next >= 0; i += 2) {
            int first = spans[i], end = first + spans[i+1];
            if (next < first) next = pending.nextSetBit(first);
            if (next < 0) break;
            long chunk = (long) spans[i+1] * stride;
            if (next < end) {
                // Bound each patch by the first and last actual dirty row. Keep a single
                // copy even for sparse changes, but leave clean prefixes and tails intact.
                int from=trim ? next : first;
                int to=trim ? pending.previousSetBit(end-1)+1 : end;
                long patch=(long)(to-from)*stride;
                long offset=(long)(from-first)*stride;
                GL45.glCopyNamedBufferSubData(original,destination,(long)from*stride,pointer+offset,patch);
                copied = true;
                patchCopies++;
                copiedBytes += patch;
                trimmedBytes += chunk-patch;
                next = pending.nextSetBit(end);
            }
            pointer += chunk;
        }
        if (!copied) hiddenUpdates++;
        pending.clear();
    }
}

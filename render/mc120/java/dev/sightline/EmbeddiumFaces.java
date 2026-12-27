package dev.sightline;

import me.jellysquid.mods.sodium.client.gl.arena.GlBufferSegment;
import me.jellysquid.mods.sodium.client.gl.device.MultiDrawBatch;
import me.jellysquid.mods.sodium.client.gl.device.DrawCommandList;
import me.jellysquid.mods.sodium.client.gl.tessellation.GlIndexType;
import me.jellysquid.mods.sodium.client.gl.util.VertexRange;
import me.jellysquid.mods.sodium.client.render.chunk.LocalSectionIndex;
import me.jellysquid.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts;
import me.jellysquid.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import me.jellysquid.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import me.jellysquid.mods.sodium.client.render.chunk.region.RenderRegion;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import me.jellysquid.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import me.jellysquid.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import me.jellysquid.mods.sodium.client.render.chunk.vertex.format.impl.CompactChunkVertex;
import me.jellysquid.mods.sodium.client.util.iterator.ByteIterator;
import me.jellysquid.mods.sodium.client.util.NativeBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Pointer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** Geometry bridge for Embeddium 0.3.31. No native mesh or world reference is
 * passed to a Sightline worker. Retain only conservative, section-local bounds.
 */
public final class EmbeddiumFaces {
    private EmbeddiumFaces() {}

    public interface Source {
        Slice[] sightline$slices(int section);
    }

    public static final class Slice {
        final int section, start;
        final GlBufferSegment allocation;
        final int[] boxes, boundaries;
        final int quads;
        final boolean indexed, extended;
        int[] ordered;
        GlBufferSegment indices;
        final EmbeddiumDistance distance;
        EmbeddiumWall wallBounds;

        Slice(int section, int start, GlBufferSegment allocation, int[] boxes, boolean indexed,
              boolean extended, EmbeddiumDistance distance) {
            this(section, start, allocation, boxes, indexed, extended, distance, null);
        }

        Slice(int section, int start, GlBufferSegment allocation, int[] boxes, boolean indexed,
              boolean extended, EmbeddiumDistance distance, int[] boundaries) {
            this.section = section;
            this.start = start;
            this.allocation = allocation;
            this.boxes = boxes;
            this.boundaries = boundaries;
            this.quads = boundaries == null ? boxes.length : boundaries[boxes.length];
            this.indexed = indexed;
            this.extended = extended;
            this.distance = distance;
        }
    }

    // The build result owns this exact array through upload. Cancelled builds
    // can be collected without an upload callback or an explicit worker lock.
    private record Mesh(int[][] boxes, boolean indexed, boolean extended, EmbeddiumDistance[] distances,
                        int[][] boundaries) {}
    private static final Map<VertexRange[], Mesh> PENDING = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<GlBufferSegment, int[]> ORDERS = Collections.synchronizedMap(new WeakHashMap<>());

    /** Validate each group of two triangles against a single original quad.
     * Only the order is retained. Native memory remains under Embeddium's ownership. */
    public static void captureOrder(GlBufferSegment allocation, NativeBuffer buffer) {
        if (!EmbeddiumSections.SUPPORTED || allocation == null || buffer == null) return;
        int count = allocation.getLength();
        if (count <= 0 || count > 65536 * 6 || count % 6 != 0 || buffer.getLength() != count * 4) return;
        ORDERS.remove(allocation);
        IntBuffer data = buffer.getDirectBuffer().duplicate().order(ByteOrder.nativeOrder()).asIntBuffer();
        if (data.remaining() != count) return;
        int[] order = new int[count / 6];
        long[] seen = new long[(order.length + 63) >>> 6];
        for (int i = 0; i < order.length; i++) {
            int first = data.get(i * 6), quad = first >>> 2;
            if (quad >= order.length || (seen[quad >>> 6] & (1L << quad)) != 0) return;
            int used = 1 << (first & 3);
            for (int j = 1; j < 6; j++) {
                int v = data.get(i * 6 + j);
                if ((v >>> 2) != quad) return;
                used |= 1 << (v & 3);
            }
            if (used != 15) return;
            seen[quad >>> 6] |= 1L << quad;
            order[i] = quad;
        }
        ORDERS.put(allocation, order);
    }

    public static void reorder(Slice[] slices, GlBufferSegment indices) {
        if (slices == null) return;
        int[] order = indices == null ? null : ORDERS.remove(indices);
        for (Slice slice : slices) {
            if (slice == null || !slice.indexed) continue;
            slice.indices = null;
            slice.ordered = null;
            slice.wallBounds = null;
            slice.distance.invalidate();
            if (order == null || order.length != slice.boxes.length || slice.start != 0) continue;
            for (int i = 0; i < order.length; i++) order[i] = slice.boxes[order[i]];
            slice.ordered = order;
            slice.indices = indices;
            break;
        }
    }

    private static boolean supported(TerrainRenderPass pass) {
        return EmbeddiumSections.SUPPORTED
                && (pass == DefaultTerrainRenderPasses.TRANSLUCENT
                || ((pass == DefaultTerrainRenderPasses.SOLID || pass == DefaultTerrainRenderPasses.CUTOUT)
                && !pass.isSorted() && !pass.isReverseOrder()));
    }

    /** Called on the chunk builder while its original buffer is still alive. */
    public static void capture(ChunkVertexType type, TerrainRenderPass pass, BuiltSectionMeshParts parts) {
        if (parts == null || !supported(pass) || parts.getVertexData() == null || type == null) return;
        boolean indexed = pass.isSorted();
        if (indexed != (parts.getIndexData() != null) || (!indexed && parts.getSortState() != null)) return;
        boolean compact = type == ChunkMeshFormats.COMPACT;
        int stride = type.getVertexFormat().getStride();
        boolean extended = !compact && type != ChunkMeshFormats.VANILLA_LIKE;
        if (extended && !EmbeddiumOculus.isExtended(type, stride)) return;
        compact |= extended;
        if (stride < 12 || stride > 256) return;
        VertexRange[] ranges = parts.getVertexRanges();
        if (ranges == null || ranges.length != 7) return;
        int vertices = 0, draws = 0;
        for (VertexRange range : ranges) {
            if (range == null) continue;
            int n = range.vertexCount();
            if (range.vertexStart() != vertices || n <= 0 || n % 4 != 0 || n > 262144 - vertices) return;
            vertices += n;
            draws++;
        }
        // A sorted draw may permute every quad, but must reference the one
        // complete unassigned range. Never interpret its index order as mesh order.
        if (vertices == 0 || (indexed && (draws != 1 || parts.getIndexData().getLength() != vertices * 6))) return;
        ByteBuffer data = parts.getVertexData().getDirectBuffer().duplicate().order(ByteOrder.nativeOrder());
        if ((long)vertices * stride != data.remaining()) return;
        int[][] boxes = new int[ranges.length][];
        int[][] boundaries = null;
        EmbeddiumDistance[] distances = new EmbeddiumDistance[ranges.length];
        for (int i = 0; i < ranges.length; i++) {
            VertexRange range = ranges[i];
            if (range == null) continue;
            int offset = data.position() + range.vertexStart() * stride;
            int[] bounds = boxes[i] = new int[range.vertexCount() / 4];
            int groups = 1;
            for (int q = 0; q < bounds.length; q++, offset += stride * 4) {
                bounds[q] = pack(data, offset, stride, compact);
                if (q > 0 && bounds[q] != bounds[q - 1]) groups++;
            }
            // Detailed models often contain dozens of consecutive quads with
            // identical conservative bounds. All visibility tests consume only
            // those bounds. Test the run once, then translate its endpoints back
            // to the original vertices. Indexed geometry can be resorted later.
            if (!indexed && bounds.length >= 16 && groups * 2 + 1 < bounds.length) {
                if (boundaries == null) boundaries = new int[ranges.length][];
                int[] starts = boundaries[i] = new int[groups + 1];
                int[] compactBounds = new int[groups];
                int j = 0;
                for (int q = 0; q < bounds.length; q++) {
                    if (q != 0 && bounds[q] == bounds[q - 1]) continue;
                    starts[j] = q;
                    compactBounds[j++] = bounds[q];
                }
                starts[groups] = bounds.length;
                bounds = boxes[i] = compactBounds;
            }
            distances[i] = new EmbeddiumDistance(bounds, !indexed);
        }
        PENDING.put(ranges, new Mesh(boxes, indexed, extended, distances, boundaries));
    }

    private static float coordinate(ByteBuffer data, int offset, boolean compact) {
        return compact ? CompactChunkVertex.decodePosition(data.getShort(offset)) : data.getFloat(offset);
    }

    private static int pack(ByteBuffer data, int offset, int stride, boolean compact) {
        int bits = 0;
        for (int axis = 0; axis < 3; axis++) {
            int p = offset + axis * (compact ? 2 : 4);
            float a = coordinate(data, p, compact), b = coordinate(data, p + stride, compact);
            float c = coordinate(data, p + 2 * stride, compact), d = coordinate(data, p + 3 * stride, compact);
            float lo = Math.min(Math.min(a, b), Math.min(c, d));
            float hi = Math.max(Math.max(a, b), Math.max(c, d));
            if (!(lo >= -7 && hi <= 24)) return -1;
            bits |= ((int)Math.floor(lo) + 7) << (axis * 5);
            bits |= ((int)Math.ceil(hi) + 7) << (15 + axis * 5);
        }
        return bits;
    }

    /** Pair the uploaded allocation with its build, never with an older build
     * at the same coordinates. The allocation may move as the arena grows. */
    public static Slice[] attach(int section, GlBufferSegment vertices, GlBufferSegment indices,
            VertexRange[] ranges) {
        if (!EmbeddiumSections.SUPPORTED || vertices == null || ranges == null) return null;
        Mesh mesh = PENDING.remove(ranges);
        if (mesh == null || mesh.indexed != (indices != null)) return null;
        int[][] boxes = mesh.boxes;
        if (boxes.length != ranges.length) return null;
        Slice[] result = new Slice[ranges.length];
        int start = 0;
        for (int i = 0; i < ranges.length; i++) {
            if (ranges[i] == null && boxes[i] == null) continue;
            if (ranges[i] == null || boxes[i] == null || ranges[i].vertexStart() != start) return null;
            result[i] = new Slice(section, start, vertices, boxes[i], mesh.indexed, mesh.extended,
                    mesh.distances[i], mesh.boundaries == null ? null : mesh.boundaries[i]);
            if (ranges[i].vertexCount() != result[i].quads * 4) return null;
            start += ranges[i].vertexCount();
        }
        if (start != vertices.getLength()) return null;
        if (mesh.indexed) reorder(result, indices);
        return result;
    }

    /** Render-thread scratch. Build a complete, capacity-checked replacement in
     * Java before touching any draw command. Never change region storage. */
    private static final class BatchPlan {
        // 256 sections x 7 directions in this renderer version. The input
        // commands normally form an ordered subsequence of these candidates.
        final Slice[] candidates = new Slice[256 * 7];
        final int[] starts = new int[256 * 7];
        final short[] links = new short[256 * 7];
        // The fallback table stores only indices into this submission. A
        // generation change invalidates all slots without retaining a mesh.
        final short[] slots = new short[4096];
        final int[] stamps = new int[4096];
        int generation;
        int candidatesUsed;
        int[] bases = new int[0], counts = new int[0], runs = new int[32];
        long[] pointers = new long[0];
        int size, removed;
        boolean failed;
        MultiDrawBatch overflow;

        void reset(int capacity) {
            if (bases.length < capacity) grow(capacity);
            size = removed = 0;
            failed = false;
        }

        boolean collect(Slice slice, int base) {
            if (candidatesUsed == candidates.length) return false;
            starts[candidatesUsed] = base;
            candidates[candidatesUsed++] = slice;
            return true;
        }

        boolean link(IntBuffer bases, int count, boolean ordered) {
            if (ordered && candidatesUsed >= count) {
                int matched = 0;
                int expected = bases.get(0);
                for (int j = 0; j < candidatesUsed; j++) {
                    if (starts[j] != expected) continue;
                    links[matched++] = (short)j;
                    if (matched == count) return true;
                    expected = bases.get(matched);
                }
            }
            // Unknown formats and other renderer hooks may leave gaps. Match
            // them by exact base vertex, and forward every unmatched command.
            if (++generation == 0) {
                Arrays.fill(stamps, 0);
                generation = 1;
            }
            for (int j = 0; j < candidatesUsed; j++) {
                int key = starts[j], slot = (key * 0x9e3779b9) >>> 20;
                while (stamps[slot] == generation) {
                    if (starts[slots[slot]] == key) { failed = true; return false; }
                    slot = (slot + 1) & 4095;
                }
                stamps[slot] = generation;
                slots[slot] = (short)j;
            }
            return false;
        }

        Slice find(int base) {
            int slot = (base * 0x9e3779b9) >>> 20;
            while (stamps[slot] == generation) {
                int index = slots[slot];
                if (starts[index] == base) return candidates[index];
                slot = (slot + 1) & 4095;
            }
            return null;
        }

        void release() {
            Arrays.fill(candidates, 0, candidatesUsed, null);
            candidatesUsed = 0;
        }

        private void grow(int n) {
            bases = Arrays.copyOf(bases, n);
            counts = Arrays.copyOf(counts, n);
            pointers = Arrays.copyOf(pointers, n);
        }

        void append(int base, int count, long pointer) {
            if (size == bases.length) {
                if (size >= 524288) { failed = true; return; }
                grow(Math.min(524288, size * 2));
            }
            bases[size] = base;
            counts[size] = count;
            pointers[size++] = pointer;
        }

        int synchronous(int[] boxes, int x, int y, int z, boolean wall, EmbeddiumWall bounds, double pad) {
            int n = 0, start = 0;
            for (int i = 0; i < boxes.length; i++) {
                int q = boxes[i];
                int until = i + 1;
                if (wall) {
                    if (bounds != null && i % EmbeddiumWall.GROUP == 0 && bounds.groupOutside(i, x, y, z, pad))
                        until = Math.min(boxes.length, i + EmbeddiumWall.GROUP);
                    else if (!EmbeddiumWall.outside(q, x, y, z, pad)) continue;
                } else if (q < 0 || !Visibility.hideFace(x + (q & 31), y + ((q >>> 5) & 31), z + ((q >>> 10) & 31),
                            x + ((q >>> 15) & 31), y + ((q >>> 20) & 31), z + ((q >>> 25) & 31))) continue;
                if (start < i) {
                    if (n == runs.length) runs = Arrays.copyOf(runs, n * 2);
                    runs[n++] = start;
                    runs[n++] = i;
                }
                start = until;
                i = until - 1;
            }
            if (start == 0) return -1;
            if (start < boxes.length) {
                if (n == runs.length) runs = Arrays.copyOf(runs, n * 2);
                runs[n++] = start;
                runs[n++] = boxes.length;
            }
            return n;
        }

        private static boolean valid(int[] a, int n, int quads) {
            if (n < 0) return true;
            if ((n & 1) != 0 || (n > 0 && (a == null || a.length < n))) return false;
            int end = 0;
            for (int i = 0; i < n; i += 2) {
                if (a[i] < end || a[i + 1] <= a[i] || a[i + 1] > quads) return false;
                end = a[i + 1];
            }
            return true;
        }

        void filter(Slice slice, int base, int count, long pointer, RenderRegion region,
                    double limit, boolean full, boolean wall, int available) {
            if (slice == null || slice.quads * 6 != count) {
                append(base, count, pointer);
                return;
            }
            int i = slice.section;
            int x = ((region.getChunkX() + LocalSectionIndex.unpackX(i)) << 4) - 7;
            int y = ((region.getChunkY() + LocalSectionIndex.unpackY(i)) << 4) - 7;
            int z = ((region.getChunkZ() + LocalSectionIndex.unpackZ(i)) << 4) - 7;
            boolean ordered = slice.indexed && slice.ordered != null && slice.indices != null
                    && slice.indices.getLength() == count && slice.indices.getOffset() >= 0
                    && pointer == 4L * slice.indices.getOffset() && pointer + 4L * count <= Integer.MAX_VALUE;
            int[] boxes = slice.ordered == null ? slice.boxes : slice.ordered;
            // Allow extra space for shader animation. Never project a camera
            // result from another frame onto this one, even when stationary.
            double pad = slice.extended ? 1.0 : 0.015625;
            if (wall && boxes.length >= EmbeddiumWall.GROUP) {
                if (slice.wallBounds == null) slice.wallBounds = new EmbeddiumWall(boxes);
                if (slice.wallBounds.wholeOutside(x, y, z, pad)) { removed += slice.quads; return; }
            }
            int d = Double.isFinite(limit) ? slice.distance.visible(boxes, x, y, z, limit) : -1;
            if (d == 0) { removed += slice.quads; return; }
            int[] visible = null;
            int n = -1;
            if (full && !wall && ParallelCulling.active()) {
                ParallelCulling.Runs result = ParallelCulling.faces(boxes, x, y, z);
                visible = result.ranges;
                if (result.rejected != 0 && (visible.length != 0 || result.rejected == boxes.length))
                    n = visible.length;
            } else if (full) {
                n = synchronous(boxes, x, y, z, wall, slice.wallBounds, pad);
                visible = runs;
            }
            if (!valid(visible, n, boxes.length)) n = -1;
            if (n == 0) { removed += slice.quads; return; }
            // An unverified sorted order only permits removing a complete draw.
            if ((n < 0 && d < 0) || (slice.indexed && !ordered)) {
                append(base, count, pointer);
                return;
            }
            if (!wall && d < 0 && n / 2 > available) {
                // Avoid increasing calls for an optional occlusion-only split.
                append(base, count, pointer);
                return;
            }
            int[] radial = slice.distance.runs;
            // Common path for ordinary blocks and shader packs using just the
            // radius. No intersection, rescaling or index translation is needed.
            if (!ordered && slice.boundaries == null && (n < 0 || d < 0)) {
                int[] list = n < 0 ? radial : visible;
                int end = n < 0 ? d : n;
                int skipped = slice.quads;
                for (int j = 0; j < end; j += 2) {
                    int from = list[j], length = list[j + 1] - from;
                    append(base + from * 4, length * 6, 0L);
                    skipped -= length;
                }
                removed += skipped;
                return;
            }
            int a = 0, b = 0, kept = 0;
            // Intersect two sorted run lists. Never reorder triangles, rewrite
            // an index, or translate the base vertex of a sorted mesh.
            while ((n < 0 || a < n) && (d < 0 || b < d)) {
                int from = Math.max(n < 0 ? 0 : visible[a], d < 0 ? 0 : radial[b]);
                int untilA = n < 0 ? boxes.length : visible[a + 1];
                int untilB = d < 0 ? boxes.length : radial[b + 1];
                int until = Math.min(untilA, untilB);
                if (from < until) {
                    if (slice.boundaries != null) {
                        from = slice.boundaries[from];
                        until = slice.boundaries[until];
                    }
                    if (ordered) append(base, (until - from) * 6, pointer + from * 24L);
                    else append(base + from * 4, (until - from) * 6, 0);
                    kept += until - from;
                }
                if (untilA <= untilB) a += 2;
                if (untilB <= untilA) b += 2;
            }
            removed += slice.quads - kept;
        }

        void write(MultiDrawBatch batch, int from, int n) {
            int capacity = batch.capacity();
            if (n < 0 || n > capacity || from < 0 || from > size - n)
                throw new IllegalArgumentException("Invalid Embeddium sub-batch");
            MemoryUtil.memIntBuffer(batch.pBaseVertex, capacity).put(bases, from, n);
            MemoryUtil.memIntBuffer(batch.pElementCount, capacity).put(counts, from, n);
            PointerBuffer ptr = MemoryUtil.memPointerBuffer(batch.pElementPointer, capacity);
            for (int i = 0; i < n; i++) ptr.put(i, pointers[from + i]);
            batch.size = n;
        }
    }

    private static final ThreadLocal<BatchPlan> SCRATCH = ThreadLocal.withInitial(BatchPlan::new);

    /** Narrow only commands already accepted by the original renderer. */
    public static void refine(MultiDrawBatch batch, RenderRegion region, SectionRenderDataStorage storage,
            ChunkRenderList list, TerrainRenderPass pass) {
        BatchPlan plan = SCRATCH.get();
        plan.overflow = null;
        if (!supported(pass) || VersionBridge.shadowPass() || !((Object)storage instanceof Source source)
                || region != list.getRegion() || Pointer.POINTER_SIZE != 8) return;
        int original = batch.size(), capacity = batch.capacity();
        if (original <= 0 || original > capacity || capacity > 65536
                || batch.pBaseVertex == 0 || batch.pElementCount == 0 || batch.pElementPointer == 0) return;
        double limit = Visibility.terrainLimitSq();
        int permission = EmbeddiumSections.OCULUS ? EmbeddiumOculus.permission() : 2;
        if (permission == 0) return;
        boolean wall = Visibility.wallBoxActive() && Visibility.embeddiumPass();
        boolean full = wall || (permission == 2 && Visibility.facesActive());
        if (!full && !Double.isFinite(limit)) return;
        boolean indexed = pass.isSorted();
        boolean reverse = pass.isReverseOrder();
        EmbeddiumSections.Selection selected = wall ? null : EmbeddiumSections.cached(list, limit, permission);
        if (!full && selected == null && EmbeddiumDistance.inside(region.getChunkX() << 4,
                region.getChunkY() << 4, region.getChunkZ() << 4, 128, 64, 128, limit)) return;
        ByteIterator sections = wall ? EmbeddiumSections.wallSections(list, reverse, limit)
                : selected == null ? list.sectionsWithGeometryIterator(reverse)
                : full ? selected.iterator(reverse) : selected.boundary(reverse);
        if (sections == null) return;
        plan.reset(capacity);
        try {
            boolean checkedShader = false;
            scan: while (sections.hasNext()) {
                int section = sections.nextByteAsInt();
                Slice[] slices = source.sightline$slices(section);
                if (slices == null) continue;
                boolean checkDistance = selected != null ? !full || selected.needsDistance(section)
                        : Double.isFinite(limit) && !EmbeddiumDistance.inside(
                        (region.getChunkX() + LocalSectionIndex.unpackX(section)) << 4,
                        (region.getChunkY() + LocalSectionIndex.unpackY(section)) << 4,
                        (region.getChunkZ() + LocalSectionIndex.unpackZ(section)) << 4, 16, 16, 16, limit);
                if (!full && !checkDistance) continue;
                for (Slice slice : slices) {
                    if (slice == null) continue;
                    if (slice.indexed != indexed) return;
                    if (full && !wall && slice.extended && !checkedShader) {
                        full = EmbeddiumOculus.safeProgram(pass);
                        checkedShader = true;
                        if (!full && !Double.isFinite(limit)) return;
                        if (!full && selected != null) {
                            // A custom terrain program permits only the user's
                            // explicit radius. Skip every interior section and
                            // do not even map its commands or visit its quads.
                            sections = selected.boundary(reverse);
                            if (sections == null) return;
                            plan.release();
                            continue scan;
                        }
                    }
                    if (!full && !checkDistance) break;
                    int offset = slice.allocation.getOffset();
                    long base = (long)offset + slice.start;
                    if (offset < 0 || base + 4L * slice.quads > Integer.MAX_VALUE
                            || !plan.collect(slice, (int)base)) return;
                }
            }
            if (plan.candidatesUsed == 0) return;
            IntBuffer bases = MemoryUtil.memIntBuffer(batch.pBaseVertex, capacity);
            boolean linked = plan.link(bases, original, full || (selected != null && selected.edgeCount == selected.size));
            if (plan.failed) return;
            IntBuffer counts = MemoryUtil.memIntBuffer(batch.pElementCount, capacity);
            PointerBuffer pointers = MemoryUtil.memPointerBuffer(batch.pElementPointer, capacity);
            for (int i = 0; i < original; i++) {
                int base = bases.get(i), count = counts.get(i);
                long pointer = pointers.get(i);
                if (base < 0 || count <= 0 || count % 6 != 0 || (!indexed && pointer != 0)) return;
                Slice slice = linked ? plan.candidates[plan.links[i]] : plan.find(base);
                double cutoff = full && selected != null && slice != null && !selected.needsDistance(slice.section)
                        ? Double.POSITIVE_INFINITY : limit;
                plan.filter(slice, base, count, pointer, region, cutoff, full, wall,
                        capacity - plan.size - (original - i - 1));
                if (plan.failed) return;
            }
            if (plan.removed == 0) return;
            if (plan.size > capacity) {
                // Leave the original batch intact for index-buffer sizing. The
                // draw hook emits smaller batches using the same bounded storage.
                plan.overflow = batch;
                return;
            }
            plan.write(batch, 0, plan.size);
            Visibility.recordFaces(plan.removed);
        } finally {
            plan.release();
        }
    }

    public static void draw(DrawCommandList commands, MultiDrawBatch batch, GlIndexType type) {
        BatchPlan plan = SCRATCH.get();
        boolean split = plan.overflow == batch;
        plan.overflow = null;
        if (!split || type != GlIndexType.UNSIGNED_INT || VersionBridge.shadowPass()) {
            commands.multiDrawElementsBaseVertex(batch, type);
            return;
        }
        for (int i = 0; i < plan.size; i += batch.capacity()) {
            plan.write(batch, i, Math.min(batch.capacity(), plan.size - i));
            commands.multiDrawElementsBaseVertex(batch, type);
        }
        Visibility.recordFaces(plan.removed);
    }
}

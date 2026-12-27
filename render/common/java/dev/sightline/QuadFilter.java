package dev.sightline;

import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.core.BlockPos;
import org.lwjgl.BufferUtils;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL14C;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/** Batch visible runs into the same sequential quad element buffer as vanilla.
 * Byte offsets refer to the currently bound element array, never to CPU vertex memory.
 * Only the world renderer calls draw(), on the GL thread, after binding the VAO.
 */
public final class QuadFilter {
    private static final int BATCH = 512;
    private static final IntBuffer COUNTS = BufferUtils.createIntBuffer(BATCH);
    private static final PointerBuffer OFFSETS = BufferUtils.createPointerBuffer(BATCH);
    private QuadFilter() {}

    // Position is the first three native floats in DefaultVertexFormat.BLOCK.
    public static int[] capture(ByteBuffer vertices, int stride, int n, int indices) {
        if (stride < 12 || n <= 0 || n > 262144 || n % 4 != 0 || n / 4 * 6 != indices
                || (long)n * stride > vertices.remaining()) return null;
        ByteBuffer data = vertices.duplicate().order(ByteOrder.nativeOrder());
        int[] boxes = new int[n / 4];
        int start = data.position();
        for (int i=0; i<boxes.length; i++) {
            int bits = 0;
            for (int axis=0; axis<3; axis++) {
                int offset = start + axis*4;
                float a = data.getFloat(offset), b = data.getFloat(offset+stride);
                float c = data.getFloat(offset+2*stride), d = data.getFloat(offset+3*stride);
                float min = Math.min(Math.min(a,b), Math.min(c,d));
                float max = Math.max(Math.max(a,b), Math.max(c,d));
                if (!(min >= -7 && max <= 24)) { bits = -1; break; }
                bits |= ((int)Math.floor(min)+7) << (axis*5);
                bits |= ((int)Math.ceil(max)+7) << (15+axis*5);
            }
            boxes[i] = bits;
            start += stride*4;
        }
        return boxes;
    }

    public static boolean draw(VertexBuffer buffer, BlockPos origin) {
        if (origin == null || !Visibility.facesActive() || !((Object)buffer instanceof FaceSource source)) return false;
        int[] boxes = source.sightline$boxes();
        if (boxes == null) return false;
        VertexFormat.IndexType type = source.sightline$indexType();
        if (type != VertexFormat.IndexType.SHORT && type != VertexFormat.IndexType.INT) return false;
        int x = origin.getX()-7, y = origin.getY()-7, z = origin.getZ()-7;
        COUNTS.clear();
        OFFSETS.clear();
        if (ParallelCulling.active()) {
            ParallelCulling.Runs plan = ParallelCulling.faces(boxes, x, y, z);
            if (plan.rejected == 0) return false;
            for (int i=0; i<plan.ranges.length; i+=2)
                emit(plan.ranges[i], plan.ranges[i+1], type);
            if (COUNTS.position() != 0) flush(type);
            Visibility.recordFaces(plan.rejected);
            return true;
        }
        int from = 0, rejected = 0;
        for (int i = 0; i < boxes.length; i++) {
            int q = boxes[i];
            if (q < 0 || !Visibility.hideFace(x+(q&31), y+((q>>>5)&31), z+((q>>>10)&31),
                    x+((q>>>15)&31), y+((q>>>20)&31), z+((q>>>25)&31))) continue;
            if (from < i) emit(from, i, type);
            rejected++;
            from = i+1;
        }
        if (rejected == 0) return false;
        if (from < boxes.length) emit(from, boxes.length, type);
        if (COUNTS.position() != 0) flush(type);
        Visibility.recordFaces(rejected);
        return true;
    }

    private static void emit(int from, int until, VertexFormat.IndexType type) {
        COUNTS.put(6*(until-from));
        OFFSETS.put(6L*from*type.bytes);
        if (!COUNTS.hasRemaining()) flush(type);
    }

    private static void flush(VertexFormat.IndexType type) {
        COUNTS.flip();
        OFFSETS.flip();
        GL14C.glMultiDrawElements(GL14C.GL_TRIANGLES, COUNTS, type.asGLType, OFFSETS);
        COUNTS.clear();
        OFFSETS.clear();
    }
}

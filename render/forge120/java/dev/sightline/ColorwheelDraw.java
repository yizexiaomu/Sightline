package dev.sightline;

import dev.djefrey.colorwheel.engine.ClrwlInstanceVisual;
import dev.djefrey.colorwheel.engine.ClrwlMeshPool;
import dev.djefrey.colorwheel.instancing.ClrwlInstancedDraw;
import dev.djefrey.colorwheel.instancing.ClrwlInstancedInstancer;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.visualization.VisualEmbedding;
import dev.engine_room.flywheel.backend.engine.embed.GlobalEnvironment;
import dev.engine_room.flywheel.backend.gl.TextureBuffer;
import dev.engine_room.flywheel.lib.instance.OrientedInstance;
import dev.engine_room.flywheel.lib.instance.PosedInstance;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4fc;
import org.lwjgl.opengl.GL20;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Render-thread only. Colorwheel owns both the instance buffer and the order of its elements. */
public final class ColorwheelDraw {
    public interface Batch {
        Ranges sightline$ranges();
        void sightline$invalidateLayout();
    }
    public interface Entry { ClrwlInstancedInstancer<?> sightline$instancer(); }
    public interface Embedded { Matrix4f sightline$pose(); }
    public interface Positioned {
        float sightline$x();
        float sightline$y();
        float sightline$z();
    }

    private static final Matrix4f MATRIX = new Matrix4f();
    private static final Matrix4f LOCAL = new Matrix4f();
    private static long serial;
    private static long originRevision;
    private static int originX,originY,originZ;
    private static boolean mainPass;
    private static int distance, baseUniform = -1;
    private static double eyeX, eyeY, eyeZ;
    private static long earlyDraws, emptyLists, reuseBatches, fixedScans, layoutResets;

    private ColorwheelDraw() {}

    public static void begin(Vec3i origin, Vec3 camera, boolean shadow) {
        if (!shadow) { Visibility.colorwheelPass(); FlywheelOwners.colorPass(); }
        serial++;
        baseUniform = -1;
        mainPass = !shadow && Visibility.machinesActive();
        if (!mainPass) return;
        if (originX!=origin.getX() || originY!=origin.getY() || originZ!=origin.getZ()) {
            originX=origin.getX(); originY=origin.getY(); originZ=origin.getZ();
            originRevision++;
        }
        FlywheelContraptions.colorFrames++;
        distance = Visibility.gpuDistance();
        eyeX = camera.x - origin.getX();
        eyeY = camera.y - origin.getY();
        eyeZ = camera.z - origin.getZ();
    }

    public static void program(int location) { baseUniform = location; }

    public static String diagnostics() {
        return "earlyDraws=" + earlyDraws + " emptyLists=" + emptyLists + " reuseBatches=" + reuseBatches
                + " fixedScans=" + fixedScans + " layoutResets=" + layoutResets + ColorwheelPacked.diagnostics();
    }

    /** A view for one manager's solid, translucent or OIT pass. Never mutate the renderer's lists. */
    public static final class Filter {
        private final ArrayList<ClrwlInstancedDraw> kept = new ArrayList<>();
        private List<ClrwlInstancedDraw> result;
        private final GpuOwnerKernel.Batch prepass=new GpuOwnerKernel.Batch();
        private int depth;
        private long frame = -1, pass = -1;

        public List<ClrwlInstancedDraw> select(List<ClrwlInstancedDraw> source, long currentPass) {
            if (!mainPass || !Visibility.machinesActive()) return source;
            if (frame == serial && pass == currentPass) return result;
            pass = currentPass;
            frame = serial;
            FlywheelTracker.afterUploads();
            kept.clear();
            result = source;
            int size = source.size();
            depth=FlywheelOwners.active==0 ? 0 : GpuOcclusion.ownerDepth(false);
            for (int i = 0; i < size; i++) {
                ClrwlInstancedDraw draw = source.get(i);
                if (draw instanceof Entry entry && skip(draw, entry.sightline$instancer())) {
                    if (result == source) {
                        // All-visible lists are passed through untouched and allocate nothing.
                        for (int j = 0; j < i; j++) kept.add(source.get(j));
                        result = kept;
                    }
                    earlyDraws++;
                } else if (result == kept) kept.add(draw);
            }
            if (!prepass.empty()) {
                prepass.run(depth,GpuOcclusion.ownerWidth(),GpuOcclusion.ownerHeight(),GpuOcclusion.ownerHistory(),
                        GpuOcclusion.ownerCurrent(),GpuOcclusion.ownerPrevious(),Visibility.cameraX()-originX,
                        Visibility.cameraY()-originY,Visibility.cameraZ()-originZ,distance,GpuOcclusion.revision());
            }
            if (size != 0 && result.isEmpty()) emptyLists++;
            return result;
        }

        private boolean skip(ClrwlInstancedDraw draw, ClrwlInstancedInstancer<?> instancer) {
            if (draw.deleted() || draw.mesh().isInvalid()) return true;
            int size = instancer.instanceCount();
            if (size == 0) return true;
            if (!(instancer instanceof Batch batch)) return false;
            Ranges ranges = batch.sightline$ranges();
            ranges.prepare(instancer, size);
            if (ranges.gpu && instancer instanceof ColorwheelPacked.Source src) {
                ColorwheelPacked packed=src.sightline$packed();
                if (packed!=null) packed.prepareOwners(draw.mesh(),ranges.table,prepass,
                        Visibility.cameraX()-originX,Visibility.cameraY()-originY,Visibility.cameraZ()-originZ,distance,depth);
            }
            if (ranges.visible != 0) return false;
            ranges.record();
            return true;
        }
    }

    public static void draw(ClrwlMeshPool.PooledMesh mesh, int count, ClrwlInstancedInstancer<?> instancer,
                            TextureBuffer texture) {
        // Keep original VBOs and all shadow passes. Only narrow main-camera submissions.
        if (!mainPass || count <= 0 || !(instancer instanceof Batch batch)
                || !Visibility.machinesActive()) {
            mesh.draw(count);
            return;
        }
        Ranges ranges = batch.sightline$ranges();
        ranges.prepare(instancer, count);
        if (ranges.gpu) {
            if (baseUniform>=0 && instancer instanceof ColorwheelPacked.Source source) {
                ColorwheelPacked packed=source.sightline$packed();
                if (packed!=null && packed.drawOwners(mesh,texture,ranges.table,
                        Visibility.cameraX()-originX,Visibility.cameraY()-originY,Visibility.cameraZ()-originZ,distance)) return;
            }
            // A layout change, unavailable buffer or mid-frame invalidation
            // still has to enforce the configured hard distance this frame.
            ranges.evaluate(instancer,count,false);
        }
        if (ranges.visible < count && (ranges.visible == 0 || baseUniform >= 0)) ranges.record();
        if (ranges.visible == count || (ranges.visible > 0 && baseUniform < 0)) {
            mesh.draw(count);
        } else if (ranges.visible > 0) {
            // Both regular Colorwheel render paths bind baseInstance=0 before ClrwlInstancedDraw.render.
            // For many runs, one compact draw replaces the repeated uniform changes and mesh submits.
            if (ranges.bitmap) {
                if (instancer instanceof ColorwheelPacked.Source source) {
                    ColorwheelPacked packed=source.sightline$packed();
                    if (packed!=null && packed.drawMasked(mesh,texture,ranges.mask,ranges.layout,ranges.evaluation)) return;
                }
                ranges.expand();
            }
            if (ranges.used >= 8 && instancer instanceof ColorwheelPacked.Source source) {
                ColorwheelPacked packed = source.sightline$packed();
                if (packed != null && packed.draw(mesh, texture, baseUniform, ranges.runs, ranges.used,
                        count, ranges.visible, ranges.layout, ranges.evaluation)) return;
            }
            FlywheelContraptions.colorSplits++;
            try {
                for (int i = 0; i < ranges.used; i += 2) {
                    GL20.glUniform1i(baseUniform, ranges.runs[i]);
                    mesh.draw(ranges.runs[i+1]);
                }
            } finally {
                GL20.glUniform1i(baseUniform, 0);
            }
        }
    }

    public static final class Ranges {
        private final List<? extends Instance> instances;
        private long serial = -1, recordedFrame = -1, fixedRevision = Long.MIN_VALUE, fixedOrigin;
        private long layout, evaluation;
        private int[] runs = new int[4];
        private int count, visible, used;
        private boolean fixed, bitmap, gpu;
        private long ownerGeneration, ownerLayout=-1, ownerOrigin=-1;
        private int ownerCount;
        private float[] table;
        private boolean bindTable(int size) {
            long key=FlywheelOwners.active;
            if (key==0 || size<128 || size>4096 || !GpuOwnerKernel.available()) return false;
            if (ownerGeneration==key && ownerCount==size && ownerLayout==layout && ownerOrigin==originRevision)
                return table!=null;
            ownerGeneration=key;ownerCount=size;ownerLayout=layout;ownerOrigin=originRevision;
            table=null;
            float[] data=new float[size*12];
            for (int i=0;i<size;i++) {
                FlywheelOwners.Owner owner=FlywheelOwners.current(instances.get(i));
                if (owner==null || !owner.write(data,i*12,originX,originY,originZ)) return false;
            }
            table=data;
            return true;
        }
        private ColorwheelMask mask;
        private volatile boolean layoutChanged;

        public Ranges(List<? extends Instance> instances) { this.instances = instances; }

        /** Flywheel workers only invalidate. Rebuild after Colorwheel has joined its frame jobs. */
        public void invalidate() { layoutChanged = true; }

        private void prepare(ClrwlInstancedInstancer<?> instancer, int size) {
            if (layoutChanged) {
                layoutChanged = false;
                layout++;
                serial = -1;
                fixed = false;
                layoutResets++;
            }
            if (serial == ColorwheelDraw.serial && count == size) return;
            // Only world block instances use FrameHidden marks. Re-evaluate dynamic transforms
            // every frame, even when the camera, marks and the instance count all stayed equal.
            if (!gpu && FlywheelOwners.active==0 && fixed && count == size && instances.size() == size && fixedOrigin==originRevision
                    && fixedRevision == FlywheelTracker.maskRevision) {
                serial = ColorwheelDraw.serial;
                reuseBatches++;
                return;
            }
            evaluate(instancer, size,true);
        }

        private void record() {
            if (!fixed || recordedFrame == serial) return;
            recordedFrame = serial;
            Visibility.addMachineInstances(count-visible);
        }

        private void evaluate(ClrwlInstancedInstancer<?> instancer, int size,boolean allowGpu) {
            evaluation++;
            serial = ColorwheelDraw.serial;
            count = visible = size;
            used = 0;
            fixed = bitmap = gpu = false;
            if (size != instances.size()) return;
            if (instancer.environment == GlobalEnvironment.INSTANCE
                    && instancer.visual.type() == ClrwlInstanceVisual.Type.BLOCKENTITY) {
                if (allowGpu && bindTable(size)) {
                    gpu=true;
                    return;
                }
                fixed = true;
                fixedScans++;
                int from=0;
                fixedRevision=FlywheelTracker.maskRevision;
                fixedOrigin=originRevision;
                long epoch=FlywheelTracker.epoch;
                if (size>=ColorwheelMask.MIN_ROWS && size<=ColorwheelMask.MAX_ROWS
                        && FlywheelKinetics.active() && ColorwheelIndirect.available()) {
                    if (mask==null) mask=new ColorwheelMask();
                    mask.begin(size);
                    for (int i=0;i<size;i++) {
                        if (!FlywheelOwners.hidden(instances.get(i),epoch))
                            mask.show(i);
                    }
                    mask.finish();
                    visible=mask.visible;
                    if (visible>0 && visible<size) {
                        if (mask.runs>=ColorwheelMask.MIN_RUNS) bitmap=true;
                        else expand();
                    }
                    return;
                }
                for (int i=0;i<size;i++) {
                    if (!FlywheelOwners.hidden(instances.get(i),epoch)) continue;
                    if (from<i) add(from,i-from);
                    from=i+1;
                    visible--;
                }
                if (from>0 && from<size) add(from,size-from);
                return;
            }
            Object env = instancer.environment;
            Matrix4f embedding = null;
            if (env instanceof VisualEmbedding) {
                if (!(env instanceof Embedded embedded)) return;
                embedding = embedded.sightline$pose();
                if (embedding == null || !embedding.isFinite() || !embedding.isAffine()) return;
                if (size == 1 && FlywheelContraptions.colorStructure(env, instances.get(0))) {
                    visible = 0;
                    FlywheelContraptions.colorRejected++;
                    return;
                }
            } else if (env != GlobalEnvironment.INSTANCE) return;
            if (distance <= 0) return;
            Vector4fc sphere = instancer.recreate.key().model().boundingSphere();
            if (sphere == null || !sphere.isFinite() || sphere.w() <= 0) return;
            int start = 0;
            for (int i = 0; i < size; i++) {
                if (!far(instances.get(i), sphere, embedding)) continue;
                if (start < i) add(start, i-start);
                start = i+1;
                visible--;
            }
            if (start > 0 && start < size) add(start, size-start);
            FlywheelContraptions.colorRejected += size - visible;
        }

        private void expand() {
            bitmap=false;
            runs=mask.expand(runs);
            used=2*mask.runs;
        }

        private void add(int first, int length) {
            if (used == runs.length) runs = Arrays.copyOf(runs, 2 * runs.length);
            runs[used++] = first;
            runs[used++] = length;
        }
    }

    private static boolean far(Instance instance, Vector4fc sphere, Matrix4f embedding) {
        Matrix4f local;
        double x = sphere.x(), y = sphere.y(), z = sphere.z(), radius = sphere.w();
        if (instance instanceof TransformedInstance i) local = i.pose;
        else if (instance instanceof PosedInstance i) local = i.pose;
        else if (instance instanceof OrientedInstance i) {
            local = LOCAL.translation(i.posX+i.pivotX, i.posY+i.pivotY, i.posZ+i.pivotZ)
                    .rotate(i.rotation).translate(-i.pivotX, -i.pivotY, -i.pivotZ);
        } else if (instance instanceof Positioned i) {
            // Create spins these models about the block center. Bound the full revolution.
            radius += Math.sqrt(square(x-.5) + square(y-.5) + square(z-.5));
            x = y = z = .5;
            local = LOCAL.translation(i.sightline$x(), i.sightline$y(), i.sightline$z());
        } else return false;
        Matrix4f m = embedding == null ? local : embedding.mul(local, MATRIX);
        if (!m.isFinite() || !m.isAffine()) return false;
        FlywheelContraptions.colorTests++;
        double dx = m.m00()*x + m.m10()*y + m.m20()*z + m.m30() - eyeX;
        double dy = m.m01()*x + m.m11()*y + m.m21()*z + m.m31() - eyeY;
        double dz = m.m02()*x + m.m12()*y + m.m22()*z + m.m32() - eyeZ;
        double len2 = square(dx) + square(dy) + square(dz);
        if (len2 <= square(distance)) return false;
        // Support of an affine-transformed sphere along the eye-to-center direction. Exact for
        // rigid or uniformly scaled models, conservative under shear, including diagonal views.
        double projected2 = square(dx*m.m00() + dy*m.m01() + dz*m.m02())
                + square(dx*m.m10() + dy*m.m11() + dz*m.m12())
                + square(dx*m.m20() + dy*m.m21() + dz*m.m22());
        return square(len2 - distance*Math.sqrt(len2)) > square(radius)*projected2;
    }

    private static double square(double value) { return value * value; }
}

package dev.sightline;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.engine_room.flywheel.api.visualization.VisualEmbedding;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.backend.engine.InstanceHandleImpl;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedInstancer;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import net.minecraft.core.Vec3i;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Vector4fc;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** Create's visual may be constructed by a Flywheel task. Only inspect its geometry at draw time. */
public final class FlywheelContraptions {
    private static final WeakHashMap<Object, WeakReference<Owner>> OWNERS = new WeakHashMap<>();
    private static volatile long tested, skipped;
    static long colorTests, colorRejected, colorSplits, colorFrames;

    private FlywheelContraptions() {}

    public static synchronized Owner register(VisualEmbedding embedding, VisualizationContext context,
                                              Entity entity, PoseStack transform) {
        // A nested context needs its parent's composed pose. Do not guess it from an entity position.
        if (context instanceof VisualEmbedding || embedding == null || transform == null) return null;
        Owner owner = new Owner(context, entity, transform);
        OWNERS.put(embedding, new WeakReference<>(owner));
        return owner;
    }

    public static synchronized void remove(VisualEmbedding embedding) {
        OWNERS.remove(embedding);
    }

    public static boolean hidden(Object environment, InstancedInstancer<?> instancer) {
        if (!(environment instanceof VisualEmbedding) || !Visibility.machinesActive()
                || instancer.instanceCount() != 1) return false;
        Owner owner;
        synchronized (FlywheelContraptions.class) {
            WeakReference<Owner> ref = OWNERS.get(environment);
            owner = ref == null ? null : ref.get();
        }
        if (owner == null || owner.structure == null
                || !(owner.structure.handle() instanceof InstanceHandleImpl<?> handle)
                || handle.state != instancer || !owner.hidden()) return false;
        skipped++;
        return true;
    }

    /** Colorwheel owns a separate handle type. Match the actual instance, never the shader ID. */
    static boolean colorStructure(Object environment, Object soleInstance) {
        Owner owner;
        synchronized (FlywheelContraptions.class) {
            WeakReference<Owner> ref = OWNERS.get(environment);
            owner = ref == null ? null : ref.get();
        }
        if (owner == null || owner.structure != soleInstance || !owner.hidden()) return false;
        skipped++;
        return true;
    }

    public static synchronized String diagnostics() {
        return "contraptions=" + OWNERS.size() + " testedDraws=" + tested + " skippedDraws=" + skipped
                + " colorFrames=" + colorFrames + " colorTests=" + colorTests
                + " colorRejected=" + colorRejected + " colorSplits=" + colorSplits;
    }

    public static final class Owner {
        private final VisualizationContext context;
        private final Entity entity;
        private final PoseStack transform;
        private final Matrix4f pose = new Matrix4f();
        private TransformedInstance structure;
        private Vector4fc sphere;

        private Owner(VisualizationContext context, Entity entity, PoseStack transform) {
            this.context = context;
            this.entity = entity;
            this.transform = transform;
        }

        public void model(TransformedInstance structure, Vector4fc sphere) {
            this.structure = structure;
            this.sphere = sphere;
        }

        private boolean hidden() {
            // An embedding also contains actors, drills and other visuals. Never apply the structure's
            // bounds to a different instance or to a mixed draw, even if the embedding is the same.
            if (structure == null || sphere == null || !sphere.isFinite() || sphere.w() <= 0
                    || entity.isRemoved()) return false;
            transform.last().pose().mul(structure.pose, pose);
            if (!pose.isFinite() || !pose.isAffine()) return false;
            Vec3i origin = context.renderOrigin();
            double x = sphere.x(), y = sphere.y(), z = sphere.z();
            double cx = origin.getX() + (double)pose.m30() + pose.m00()*x + pose.m10()*y + pose.m20()*z;
            double cy = origin.getY() + (double)pose.m31() + pose.m01()*x + pose.m11()*y + pose.m21()*z;
            double cz = origin.getZ() + (double)pose.m32() + pose.m02()*x + pose.m12()*y + pose.m22()*z;
            // Row lengths give exact axis extents of an affine-transformed sphere, even with shear.
            double rx = extent(sphere.w(), pose.m00(), pose.m10(), pose.m20());
            double ry = extent(sphere.w(), pose.m01(), pose.m11(), pose.m21());
            double rz = extent(sphere.w(), pose.m02(), pose.m12(), pose.m22());
            AABB box = entity.getBoundingBox();
            tested++;
            return Visibility.hideMachine(Math.min(box.minX, cx-rx), Math.min(box.minY, cy-ry),
                    Math.min(box.minZ, cz-rz), Math.max(box.maxX, cx+rx), Math.max(box.maxY, cy+ry),
                    Math.max(box.maxZ, cz+rz));
        }

        private static double extent(double radius, double x, double y, double z) {
            return radius * Math.sqrt(x*x + y*y + z*z) + 0.5;
        }
    }
}

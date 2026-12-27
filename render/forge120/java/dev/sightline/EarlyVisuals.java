package dev.sightline;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.backend.engine.InstanceHandleImpl;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.extensions.IForgeBlockEntity;

/** The render thread chooses eligible Create poses before Flywheel schedules its frame plan. */
public final class EarlyVisuals {
    public interface Participant {
        Object sightline$poseToken();
    }

    // Only detached identity tokens cross the publication barrier. Even a retained
    // snapshot cannot keep a visual, instance, chunk or previous world alive.
    private static volatile Map<Object, Boolean> published = Map.of();
    private static final LongAdder skipped = new LongAdder(), replaySkipped = new LongAdder();
    private static IdentityHashMap<Object, Boolean> collecting;
    private static double keepSquared;
    private static boolean deep,originMoved,shadowCandidates;
    private static volatile boolean replay;
    private static long builds;

    private EarlyVisuals() {}

    public static void begin(boolean boost,boolean moved) {
        collecting = null;
        deep=boost;
        originMoved=moved;
        shadowCandidates=false;
        int range = Visibility.gpuDistance();
        // Keep a guard band for nearby moving shadows, interpolation and overhangs.
        // The distance setting of zero means no distance limit.
        double keep = Math.max(16.0, range + 4.0);
        keepSquared = range > 0 ? keep * keep : Double.POSITIVE_INFINITY;
    }

    // These methods recalculate their transforms from the current interpolated state
    // on every call. Never throttle a pose that integrates its previous frame.
    private static boolean absolutePose(Object visual) {
        return switch (visual.getClass().getName()) {
            case "com.simibubi.create.content.kinetics.mixer.MixerVisual",
                 "com.simibubi.create.content.kinetics.press.PressVisual",
                 "com.simibubi.create.content.kinetics.mechanicalArm.ArmVisual",
                 "com.simibubi.create.content.contraptions.bearing.BearingVisual",
                 "com.simibubi.create.content.kinetics.crank.HandCrankVisual",
                 "com.simibubi.create.content.kinetics.crank.ValveHandleVisual" -> true;
            default -> false;
        };
    }

    /** Called after the render thread has marked all parts of this invisible owner. */
    public static void consider(Object visual, BlockEntity be, List<? extends Instance> parts,boolean beyond,AABB known) {
        if (originMoved || !(visual instanceof Participant participant) || parts.isEmpty()
                || !((Object) be instanceof IForgeBlockEntity forge)) return;
        boolean absolute=deep && absolutePose(visual);
        if (!absolute && (!beyond || !Double.isFinite(keepSquared))) return;
        Object token = participant.sightline$poseToken();
        if (token == null) return;
        AABB box = known==null ? forge.getRenderBoundingBox() : known;
        if (box == null || !(box.minX < box.maxX && box.minY < box.maxY && box.minZ < box.maxZ)
                || !(box.minX >= -64000000 && box.minY >= -64000000 && box.minZ >= -64000000
                && box.maxX <= 64000000 && box.maxY <= 64000000 && box.maxZ <= 64000000)) return;
        double d = Bounds.distanceSquared(Visibility.cameraX(), Visibility.cameraY(), Visibility.cameraZ(),
                box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
        if (!(d > (absolute ? 8.0*8.0 : keepSquared))) return;
        boolean needsReplay=false;
        for (int i = 0; i < parts.size(); i++) {
            Instance part = parts.get(i);
            if (part == null) return;
            var handle = part.handle();
            if (handle instanceof FrameHidden mark) {
                if (!mark.sightline$marked(FlywheelTracker.epoch)) return;
                needsReplay=true;
            } else if (!(handle instanceof InstanceHandleImpl<?> nativeHandle)
                    || !(nativeHandle.state instanceof InstanceHandleImpl.Hidden<?>)
                    || !(handle instanceof FlywheelOwnership owner) || !owner.sightline$owned()) {
                return;
            }
        }
        if (collecting == null) collecting = new IdentityHashMap<>(Math.max(16, published.size()));
        collecting.put(token, needsReplay);
        shadowCandidates|=needsReplay;
    }

    public static void publish() {
        // Never recycle or mutate a map that a Flywheel worker could still see.
        published = collecting == null ? Map.of() : Collections.unmodifiableMap(collecting);
        collecting = null;
        selectPass();
        builds++;
    }

    /** Re-read the decision even on a reused visibility snapshot. A real shadow
     * refresh must receive today's poses, regardless of the main camera result. */
    static void selectPass() {
        replay=false;
        if (!shadowCandidates) return;
        try { replay=WallShadow.replayingThisFrame(); }
        catch (RuntimeException | LinkageError unavailable) { /* optional provider */ }
    }

    /** Worker entry point. No level, camera, settings, visual state or instance reads. */
    public static boolean skip(Object token) {
        if (token==null) return false;
        Boolean requiresReplay=published.get(token);
        if (requiresReplay==null || (requiresReplay && !replay)) return false;
        if (requiresReplay) replaySkipped.increment();
        skipped.increment();
        return true;
    }

    public static String diagnostics() {
        return "earlyEligible=" + published.size() + " earlySkipped=" + skipped.sum() + " earlyBuilds=" + builds
                +" replayPoses="+replaySkipped.sum();
    }
}

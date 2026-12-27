package dev.sightline;

import com.mojang.blaze3d.pipeline.RenderTarget;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;

/** Asynchronous main-view depth. Only the explicit aggressive mode can include opaque objects. */
public final class GpuOcclusion {
    private static final AtomicLong MUTATIONS = new AtomicLong();
    private static final GpuDepthReader READER = new GpuDepthReader();
    private static final GpuDepthGrid GRID = new GpuDepthGrid();
    private static final Matrix4f MATRIX = new Matrix4f(), PENDING_MATRIX = new Matrix4f();
    private static final int REFRESH_FRAMES = 24, MAX_AGE_FRAMES = 48;
    private static final long REFRESH_NS = 220_000_000L, MAX_AGE_NS = 450_000_000L;
    private static final boolean OCULUS = hasOculus();
    private static long frame = -1, generation, scene, stamp, revision, view, pendingView, pendingFrame, pendingAt;
    private static long liveAt, liveFrame, retryFrame, ownerRequest=-20;
    private static final Matrix4f ACCEPTED_MATRIX=new Matrix4f();
    static int ownerDepth(boolean request) {
        if (request) ownerRequest=frame;
        return live && owner==Thread.currentThread() && frame==Visibility.terrainFrame()
                && stamp==MUTATIONS.get() && !VersionBridge.shadowPass() ? READER.acceptedBuffer() : 0;
    }
    static boolean ownerFrustum() {
        return movingCamera && enabled && !failed && owner==Thread.currentThread()
                && frame==Visibility.terrainFrame() && !VersionBridge.shadowPass();
    }
    static Matrix4f ownerCurrent() { return MATRIX; }
    static Matrix4f ownerPrevious() { return ACCEPTED_MATRIX; }
    static int ownerWidth() { return width; }
    static int ownerHeight() { return height; }
    static boolean ownerHistory() { return reproject; }
    private static boolean late, pendingLate, activeLate, reproject;
    private static long reprojectFrames, reprojectTests, reprojectHits, reprojectDiscard;
    private static long lateIssued,lateHits,lateHook;
    private static final long DYNAMIC_LIFETIME=48_000_000L, DYNAMIC_PERIOD=28_000_000L;
    private static double x, y, z;
    private static int depth, width, height, steady;
    private static boolean enabled, live, requested, failed, movingCamera;
    private static Thread owner;
    private static String mode = "idle";
    private static long submitted, accepted, expired, queries, hits, waits, reuses;
    private static Object pack;

    private GpuOcclusion() {}

    public static void invalidate() { MUTATIONS.incrementAndGet(); }

    public static long revision() {
        // A mesh upload can occur between frame setup and an entity collector.
        return revision + (live && stamp != MUTATIONS.get() ? 1 : 0);
    }

    private static void forget() {
        if (live) revision++;
        live = activeLate = reproject = false;
    }

    public static void begin(long number, long viewGeneration, Matrix4f clip,
                             double cx, double cy, double cz, boolean allow) {
        requested = false;
        if (failed) return;
        owner = Thread.currentThread();
        try {
            long now = System.nanoTime();
            long changes = MUTATIONS.get();
            if (!allow || !clip.isFinite() || Minecraft.getInstance().level == null || VersionBridge.shadowPass()) {
                enabled = false;
                pack = null;
                forget();
                frame = number;
                mode = "inactive";
                return;
            }
            RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
            int texture = main.getDepthTextureId();
            Object currentPack = OCULUS ? GpuOculusProfile.active() : null;
            long currentScene=Visibility.shadowScene();
            boolean changedMatrix=!MATRIX.equals(clip);
            movingCamera=enabled && number==frame+1 && (changedMatrix || cx!=x || cy!=y || cz!=z);
            // The snapshot epoch is narrower than the camera generation: it
            // survives a small rotation, never a changed eye or projection.
            boolean moved = !enabled || number != frame+1 || scene != currentScene || stamp != changes
                    || depth != texture || width != main.width || height != main.height || pack != currentPack
                    || cx != x || cy != y || cz != z
                    || (changedMatrix ? !GpuDepthGrid.rotation(MATRIX,clip) : generation!=viewGeneration);
            frame = number;
            enabled = true;
            generation = viewGeneration;
            scene = currentScene;
            MATRIX.set(clip);
            if (moved) {
                if (live && (changedMatrix || cx!=x || cy!=y || cz!=z)) reprojectDiscard++;
                forget();
                view++;
                steady = 0;
                retryFrame = number;
                stamp = changes;
                x = cx; y = cy; z = cz;
                depth = texture;
                width = main.width;
                height = main.height;
                pack = currentPack;
            } else if (steady < 3) steady++;
            // Only the opt-in aggressive path uses a later depth snapshot. It
            // includes opaque moving geometry and expires within one game tick.
            late=pack!=null && Settings.aggressive && Settings.machineBoost && Settings.machines
                    && lateHook==number-1 && steady>=2;
            if (READER.pending()) {
                boolean usable = pendingView == view && number > pendingFrame
                        && number - pendingFrame <= MAX_AGE_FRAMES && now - pendingAt <= (pendingLate?DYNAMIC_LIFETIME:MAX_AGE_NS) && (!pendingLate || late);
                if (usable && !PENDING_MATRIX.equals(MATRIX)
                        && (now-pendingAt>DYNAMIC_LIFETIME || !GpuDepthGrid.rotation(PENDING_MATRIX,MATRIX))) {
                    usable=false;
                    reprojectDiscard++;
                }
                if (READER.poll(usable ? GRID : null)) {
                    if (usable) {
                        // A zero-timeout fence can complete several frames
                        // later. Samples always belong to their submission pose.
                        GRID.camera(PENDING_MATRIX, x, y, z);
                        ACCEPTED_MATRIX.set(PENDING_MATRIX);
                        liveFrame = pendingFrame;
                        liveAt = pendingAt;
                        live = true;
                        activeLate = pendingLate;
                        revision++;
                        accepted++;
                    } else expired++;
                } else waits++;
            }
            if (activeLate && (!late || now-liveAt>DYNAMIC_LIFETIME)) forget();
            if (live && (number-liveFrame > MAX_AGE_FRAMES || now-liveAt > MAX_AGE_NS)) forget();
            reproject=live && !GRID.sameView(MATRIX);
            if (reproject && (now-liveAt>DYNAMIC_LIFETIME || !GRID.canReproject(MATRIX,x,y,z))) {
                forget();
                reprojectDiscard++;
            }
            if (reproject) reprojectFrames++;
            if (live) reuses++;
            requested = steady >= 2 && !READER.pending() && number >= retryFrame
                    && (!live || number-liveFrame >= REFRESH_FRAMES
                    || now-liveAt >= (late || reproject ? DYNAMIC_PERIOD : REFRESH_NS));
            mode = live ? (reproject ? "reprojected" : "active") : (steady < 2 ? "moving" : READER.status);
        } catch (RuntimeException | LinkageError error) {
            disable(error);
        }
    }

    /** Called after the normal solid layer, before cutouts, entities, block entities or hands. */
    public static void capture() { if (!late) submit(false); }

    // Oculus 1.8.0 calls this before the hand and translucent world passes.
    // This snapshot is never fed back into solid terrain draws.
    public static void beforeHand() {
        if (VersionBridge.shadowPass() || owner!=Thread.currentThread()) return;
        lateHook=Visibility.terrainFrame();
        if (late) submit(true);
    }

    private static void submit(boolean opaque) {
        if (!requested || !enabled || owner != Thread.currentThread()
                || frame != Visibility.terrainFrame() || stamp != MUTATIONS.get()
                || VersionBridge.shadowPass()) return;
        requested = false;
        try {
            RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
            if (depth != main.getDepthTextureId() || width != main.width || height != main.height
                    || main.viewWidth != width || main.viewHeight != height) {
                forget();
                mode = "target-changed";
                return;
            }
            if (pack != null && !GpuOculusProfile.compatible(pack)) {
                forget();
                mode = READER.status = "unsupported-pack";
                retryFrame = frame + REFRESH_FRAMES;
                return;
            }
            READER.resident(frame-ownerRequest<=1);
            if (READER.submit(depth, width, height)) {
                pendingLate=opaque;
                PENDING_MATRIX.set(MATRIX);
                if (opaque) lateIssued++;
                pendingView = view;
                pendingFrame = frame;
                pendingAt = System.nanoTime();
                submitted++;
            } else {
                forget();
                retryFrame = frame + 10;
            }
            mode = READER.status;
        } catch (RuntimeException | LinkageError error) {
            disable(error);
        }
    }

    public static boolean hidden(double x0, double y0, double z0, double x1, double y1, double z1) {
        if (!live || owner != Thread.currentThread() || frame != Visibility.terrainFrame()
                || stamp != MUTATIONS.get() || VersionBridge.shadowPass())
            return false;
        if (!READER.requestCpu()) return false;
        queries++;
        if (reproject) reprojectTests++;
        if (!GRID.cached(x0, y0, z0, x1, y1, z1, reproject)) return false;
        hits++;
        if (reproject) reprojectHits++;
        if (activeLate) lateHits++;
        return true;
    }

    private static boolean hasOculus() {
        try {
            Class.forName("net.irisshaders.iris.Iris", false, GpuOcclusion.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError absent) { return false; }
    }

    private static void disable(Throwable error) {
        forget();
        requested = enabled = false;
        failed = true;
        pack = null;
        mode = "fallback";
        System.getLogger("Sightline").log(System.Logger.Level.WARNING,
                "GPU depth unavailable. Keeping the normal visibility checks.", error);
    }

    public static void close() {
        forget();
        requested=enabled=movingCamera=failed=late=pendingLate=false;
        pack=null;
        owner=null;
        frame=-1;ownerRequest=lateHook=-20;retryFrame=0;
        depth=width=height=steady=0;
        mode="idle";
        // Keep the externally visible revision monotonic across dimensions.
        view++;
        READER.close();
    }

    static long hitCount() { return hits; }
    static String indicator() {
        if (live && stamp==MUTATIONS.get()) return "active";
        return switch(mode) {
            case "moving" -> "motion";
            case "idle","inactive","submitted","pending" -> "waiting";
            default -> "fallback";
        };
    }
    public static String diagnostics() {
        return "gpuDepth=" + mode + " gpuSize=" + width + "x" + height + " gpuIssued=" + submitted
                + " gpuReady=" + accepted + " gpuDiscard=" + expired + " gpuPendingPolls=" + waits
                + " gpuReuse=" + reuses + " gpuTests=" + queries + " gpuHidden=" + hits
                + " gpuRevision=" + revision()+" gpuOpaque="+lateIssued+" gpuOpaqueHits="+lateHits
                +" gpuBoxReuse="+GRID.memoHits()+ " gpuReprojectFrames="+reprojectFrames+" gpuReprojectTests="+reprojectTests
                + " gpuReprojectHits="+reprojectHits+" gpuReprojectDiscard="+reprojectDiscard+READER.diagnostics();
    }
}

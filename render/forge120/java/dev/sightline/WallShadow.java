package dev.sightline;

import java.lang.ref.WeakReference;
import java.util.Set;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gl.image.GlImage;
import net.irisshaders.iris.gl.program.ComputeProgram;
import net.irisshaders.iris.gl.texture.InternalTextureFormat;
import net.irisshaders.iris.gl.texture.TextureType;
import net.irisshaders.iris.shadows.ShadowRenderTargets;
import net.irisshaders.iris.shadows.ShadowRenderer;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL45;

/** One cache per Oculus pipeline. All calls are made on the render thread. */
public final class WallShadow {
    public interface Dimensions {
        int sightline$width();
        int sightline$height();
        int sightline$depth();
        void sightline$alias(int texture);
    }

    private static final long MAX_AGE_NS = 50_000_000L;
    private static WallShadow replay, activeWarp;
    private static long warpDispatchSaved, warpCopySaved, warpWrites, warpSteady, tickShift;
    private boolean sameWarp, warpSeen;
    private long unchangedWarpFrame=Long.MIN_VALUE;

    /** One per linked program. Called after uniforms are applied, at
     * the actual dispatch site, preserving Oculus' own memory barriers. */
    public static final class WarpBinding {
        private int discard=-2, image=-1;
        public boolean skip(int program) {
            WallShadow owner=activeWarp;
            if (owner==null || !owner.enabled || !owner.valid || owner.frame!=Visibility.terrainFrame()
                    || discard==-1) return false;
            if (discard==-2) {
                discard=-1;
                if (org.lwjgl.opengl.GL20.glGetUniformLocation(program,ShadowOffset.WARP_TAG)<0) return false;
                discard=org.lwjgl.opengl.GL20.glGetUniformLocation(program,"rtwDiscardRefresh");
                if (discard<0) return false;
                image=org.lwjgl.opengl.GL20.glGetUniformLocation(program,"img_rtwWarp1D");
            }
            boolean empty=org.lwjgl.opengl.GL20.glGetUniformi(program,discard)!=0;
            if (image>=0) {
                // Only BuildingWarp writes this image. Missing, duplicated or
                // re-bound writers require the regular copy on the next frame.
                owner.unchangedWarpFrame=Long.MIN_VALUE;
                if (empty && !owner.warpSeen) {
                    int unit=org.lwjgl.opengl.GL20.glGetUniformi(program,image);
                    if (unit>=0 && GL30.glGetIntegeri(GL42.GL_IMAGE_BINDING_NAME,unit)==owner.warp) {
                        owner.unchangedWarpFrame=owner.frame;
                        warpSteady++;
                    }
                }
                owner.warpSeen=true;
                if (!empty) warpWrites++;
            }
            if (empty) warpDispatchSaved++;
            return empty;
        }
    }
    private static int matrixHooks;
    private static long refreshes, reused, rejected, copies, refreshNanos;
    private static String status = "idle";
    private static long turned, moved, cut, maxAge;
    private long capturedScene, capturedTick;
    private double px,py,pz,dx,dy,dz;
    private int capturedWall;
    private boolean iteration;
    private final Matrix4f replayView = new Matrix4f();

    public static boolean replayingThisFrame() {
        WallShadow owner=replay;
        return owner!=null && owner.enabled && owner.frame==Visibility.terrainFrame();
    }

    private final Matrix4f view = new Matrix4f(), projection = new Matrix4f();
    private WeakReference<Object> level = new WeakReference<>(null);
    private ShadowRenderTargets previousTargets;
    private GlImage lightA, lightB;
    private Matrix4f before;
    private long frame, generation, started, capturedAt;
    private int width, height, warp, backup, warpWidth;
    private boolean enabled, valid, skip, checked, supported;
    private String unsupported = "unsupported";

    public static String diagnostics() {
        return "shadowRefresh=" + refreshes + " shadowReuse=" + reused + " shadowReject=" + rejected
                + " shadowWarpCopies=" + copies + " shadowCpuNs=" + refreshNanos
                + " shadowHooks=" + matrixHooks + " shadowStatus=" + status
                + " warpDispatchSaved="+warpDispatchSaved+" warpCopySaved="+warpCopySaved
                +" warpWrites="+warpWrites+" warpSteady="+warpSteady+" shadowTickShift="+tickShift
                +" turnReuse="+turned+" moveReuse="+moved+" motionReject="+cut+" maxAgeUs="+maxAge/1000;
    }

    // The exact IRC kernel is the only writer. All subsequent consumers read
    // frameCounter & 1, and the next update samples the opposite slot. Exchange
    // logical names instead of copying millions of RGBA16F texels on a hit.
    static boolean exchangeLight(int a, int b, int size) {
        WallShadow owner = replay;
        if (owner == null || !owner.iteration || !replayingThisFrame()
                || !volume(owner.lightA, a, size) || !volume(owner.lightB, b, size)) return false;
        Dimensions first = (Dimensions)owner.lightA, second = (Dimensions)owner.lightB;
        first.sightline$alias(b);
        second.sightline$alias(a);
        if (owner.lightA.getId() == b && owner.lightB.getId() == a) return true;
        // Optional hooks can be absent in a patched Oculus build.
        first.sightline$alias(a);
        second.sightline$alias(b);
        return false;
    }

    // Called only after a successful exchange on this pipeline: both images
    // are fixed-size 3D RGBA16F allocations and inspect() verified copy-image.
    static void repairLight(int from, int to, int size) {
        GL42.glMemoryBarrier(GL42.GL_TEXTURE_UPDATE_BARRIER_BIT | GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
        GL43.glCopyImageSubData(from, GL43.GL_TEXTURE_3D, 0, 0, 0, 0,
                to, GL43.GL_TEXTURE_3D, 0, 0, 0, 0, size, size, size);
    }

    private static boolean volume(GlImage image, int id, int size) {
        return image instanceof Dimensions d && image.getClass() == GlImage.class
                && image.getId() == id && !image.shouldClear() && image.getTarget() == TextureType.TEXTURE_3D
                && image.getInternalFormat() == InternalTextureFormat.RGBA16F
                && d.sightline$width() == size && d.sightline$height() == size && d.sightline$depth() == size;
    }

    public static Matrix4f uniform(boolean isProjection) {
        matrixHooks |= isProjection ? 2 : 1;
        WallShadow owner = replay;
        if (owner == null || owner.frame != Visibility.terrainFrame()) return null;
        // MatrixUniforms also creates inverse and previous uniforms. Give each caller its own copy.
        return new Matrix4f(isProjection ? owner.projection : owner.replayView);
    }

    public boolean begin(ShadowRenderTargets targets, ShadowRenderer renderer, Set<GlImage> images,
                         ComputeProgram[] computes, boolean hasStorageBuffers) {
        replay = activeWarp = null;
        ShadowOffset.reset();
        skip = enabled = false;
        if (renderer != null && targets != null) Settings.shadowAvailable = true;
        if (renderer == null || targets == null || !Visibility.reuseShadows() || ShadowRenderer.ACTIVE) {
            valid = false;
            status = "inactive";
            return false;
        }
        if (!checked) {
            checked = true;
            try {
                supported = inspect(images, computes, hasStorageBuffers);
            } catch (RuntimeException | LinkageError unavailable) {
                unsupported = "unsupported-gl";
            }
        }
        if (!supported || matrixHooks != 3) {
            valid = false;
            status = supported ? "matrix-hook" : unsupported;
            rejected++;
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        long now = System.nanoTime();
        long nextFrame = Visibility.terrainFrame();
        long nextGeneration = Visibility.staticShadowGeneration();
        int w = mc.getMainRenderTarget().width, h = mc.getMainRenderTarget().height;
        long age = now - capturedAt;
        boolean adjacent=valid && frame + 1 == nextFrame && mc.level != null && level.get() == mc.level
                && previousTargets == targets && width == w && height == h && !targets.isFullClearRequired();
        boolean incremental=iteration && Tune137.shadows() && Settings.pipelineBoost && ShadowOffset.ready();
        sameWarp=incremental && adjacent && unchangedWarpFrame==frame;
        unchangedWarpFrame=Long.MIN_VALUE;
        warpSeen=false;
        if (incremental) activeWarp=this;
        boolean continuous=adjacent && age >= 0 && age < MAX_AGE_NS;
        skip = continuous && generation == nextGeneration;
        replayView.set(view);
        if (continuous && !skip && Settings.dynamicShadows && Settings.stationaryShadows && iteration && ShadowOffset.ready()
                && mc.level.dimension()==net.minecraft.world.level.Level.OVERWORLD
                && capturedScene==Visibility.shadowScene() && capturedWall==Visibility.wallAxis()) {
            long tickDelta=mc.level.getGameTime()-capturedTick;
            double ox=Visibility.cameraX()-px, oy=Visibility.cameraY()-py, oz=Visibility.cameraZ()-pz;
            double distance=ox*ox+oy*oy+oz*oz;
            double dot=dx*Visibility.lookX()+dy*Visibility.lookY()+dz*Visibility.lookZ();
            boolean translating=distance>0;
            // Rotation is measured against the actual capture, never against the last hit.
            // Keep the voxel origin and block cell fixed. Stop at cuts and disocclusions.
            boolean inside=!translating || (ShadowOffset.ready() && distance<=0.0625
                    && Math.floor(px)==Math.floor(Visibility.cameraX())
                    && Math.floor(py)==Math.floor(Visibility.cameraY())
                    && Math.floor(pz)==Math.floor(Visibility.cameraZ()));
            // Decouple full-wall refreshes from the first frame of the
            // client tick, only at an identical camera and unchanged scene.
            boolean stableWall=incremental && capturedWall!=0 && !translating && tickDelta==1
                    && dx==Visibility.lookX() && dy==Visibility.lookY() && dz==Visibility.lookZ();
            if (inside && tickDelta>=0 && tickDelta<=1 && dot>=0.99756 && (capturedWall==0 || stableWall)) {
                if (stableWall) tickShift++;
                skip=true;
                if (translating) {
                    ShadowOffset.x=(float)ox; ShadowOffset.y=(float)oy; ShadowOffset.z=(float)oz;
                    replayView.translate((float)ox,(float)oy,(float)oz);
                    moved++;
                }
                if (dot<0.9999999) turned++;
            } else cut++;
        }
        if (skip) maxAge=Math.max(maxAge,age);
        valid = false; // A missing draw hook, abandoned frame or exception must force a full refresh.
        enabled = true;
        frame = nextFrame;
        if (!skip) generation = nextGeneration;
        previousTargets = targets;
        if (level.get() != mc.level) level = new WeakReference<>(mc.level);
        width = w;
        height = h;
        started = now;
        before = ShadowRenderer.MODELVIEW;
        if (skip) {
            if (backup != 0) { if (sameWarp) warpCopySaved++; else copy(backup, warp); }
            replay = this;
        }
        return skip;
    }

    public boolean skipDraw() {
        if (!skip) return false;
        skip = false;
        valid = true;
        reused++;
        status = "reused";
        return true;
    }

    public void rendered(long elapsed) {
        if (!enabled) return;
        refreshes++;
        refreshNanos += elapsed;
        Matrix4f modelView = ShadowRenderer.MODELVIEW, proj = ShadowRenderer.PROJECTION;
        if (modelView == null || modelView == before || proj == null || !modelView.isFinite()
                || !proj.isFinite() || ShadowRenderer.ACTIVE || previousTargets.isFullClearRequired()) {
            status = "not-rendered";
            return;
        }
        view.set(modelView);
        projection.set(proj);
        if (backup != 0) { if (sameWarp) warpCopySaved++; else copy(warp, backup); }
        // Always measure age from the last real shadow pass, never from a cache hit.
        capturedAt = started;
        capturedScene=Visibility.shadowScene();
        capturedTick=Minecraft.getInstance().level.getGameTime();
        capturedWall=Visibility.wallAxis();
        px=Visibility.cameraX();py=Visibility.cameraY();pz=Visibility.cameraZ();
        dx=Visibility.lookX();dy=Visibility.lookY();dz=Visibility.lookZ();
        valid = true;
        status = "refreshed";
    }

    public void finish() {
        if (activeWarp==this) activeWarp=null;
        if (replay == this) { replay = null; ShadowOffset.reset(); }
        skip = enabled = false;
        before = null;
    }

    public void destroy() {
        finish();
        valid = false;
        if (backup != 0) GL11.glDeleteTextures(backup);
        backup = warp = 0;
        previousTargets = null;
        if (lightA instanceof Dimensions a) a.sightline$alias(0);
        if (lightB instanceof Dimensions b) b.sightline$alias(0);
        lightA = lightB = null;
    }

    private boolean inspect(Set<GlImage> images, ComputeProgram[] computes, boolean hasStorageBuffers) {
        if (computes != null) for (ComputeProgram compute : computes) if (compute != null) {
            unsupported = "shadow-compute";
            return false;
        }
        if (hasStorageBuffers) {
            unsupported = "storage-buffers";
            return false;
        }
        if (images.isEmpty()) return true;
        // iterationRP 0.8.9 writes an updated warp lookup in composite25, AFTER shadow rendering.
        // Keep the matching lookup alongside the cached shadow maps. Unrecognized packs with
        // arbitrary image side effects need their complete shadow pass every frame.
        unsupported = "custom-images";
        if (!"iterationRP Alpha 0.8.9.zip".equals(Iris.getCurrentPackName())) return false;
        GlImage candidate = null;
        for (GlImage image : images) {
            switch (image.getName()) {
                case "img_rtwWarp1D" -> candidate = image;
                case "img_irradianceCache3D" -> lightA = image;
                case "img_irradianceCache3D_Alt" -> lightB = image;
                case "img_pixelData2D", "img_skyBox2D", "img_voxelData3D",
                     "img_rtwImportance2D", "img_prevDepth2D",
                     "img_fsrReconstructDepth2D", "img_waterDepth2D" -> { }
                default -> { return false; }
            }
        }
        unsupported = "warp-layout";
        if (!(candidate instanceof Dimensions size) || candidate.getClass() != GlImage.class
                || candidate.shouldClear() || candidate.getTarget() != TextureType.TEXTURE_2D
                || candidate.getInternalFormat() != InternalTextureFormat.RG16
                || size.sightline$height() != 2 || size.sightline$width() < 1
                || size.sightline$width() > 4096) return false;
        // Minecraft can request a 3.2 context even on a recent GPU. Require all
        // the matching extensions and entry points before using named operations.
        unsupported = "warp-gl";
        var caps = GL.getCapabilities();
        if ((!caps.OpenGL45 && !caps.GL_ARB_direct_state_access)
                || (!caps.OpenGL43 && !caps.GL_ARB_copy_image)
                || (!caps.OpenGL42 && !caps.GL_ARB_shader_image_load_store)
                || caps.glCreateTextures == 0 || caps.glTextureStorage2D == 0
                || caps.glTextureParameteri == 0 || caps.glMemoryBarrier == 0
                || caps.glCopyImageSubData == 0) return false;
        warpWidth = size.sightline$width();
        warp = candidate.getId();
        if (warp <= 0) return false;
        iteration=true;
        backup = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        if (backup == 0) return false;
        GL45.glTextureStorage2D(backup, 1, GL30.GL_RG16, warpWidth, 2);
        GL45.glTextureParameteri(backup, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        return true;
    }

    private void copy(int source, int destination) {
        // Named texture operations do not touch active texture units, framebuffer or program state.
        GL42.glMemoryBarrier(GL42.GL_TEXTURE_UPDATE_BARRIER_BIT | GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
        GL43.glCopyImageSubData(source, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                destination, GL11.GL_TEXTURE_2D, 0, 0, 0, 0, warpWidth, 2, 1);
        copies++;
    }
}

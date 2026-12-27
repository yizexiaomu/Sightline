package dev.sightline;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import java.util.concurrent.atomic.AtomicLong;
import java.lang.ref.WeakReference;

/** Per-world-render snapshot. No alterations to tick state, meshes or chunk visibility. */
public final class Visibility {
    private static final FrameSolids OBJECTS = new FrameSolids();
    private static final FrameSolids TERRAIN = new FrameSolids();
    private static final FrameSolids MACHINES = new FrameSolids();
    private static final FrontWall.Probe WALL_PROBE = new FrontWall.Probe();
    private static FrontWall front = FrontWall.NONE;
    private static final Long2ByteOpenHashMap SECTIONS = new Long2ByteOpenHashMap(1024);
    private static final Matrix4f CLIP = new Matrix4f();
    private static final FrustumIntersection FRUSTUM = new FrustumIntersection();
    private static Thread rendering;
    private static double cx, cy, cz, fx, fy, fz, limitSq;
    private static boolean checkWalls, aggressive, exhaustive;
    private static int sections, entities, blockEntities, faces;
    private static int lastSections, lastEntities, lastBlocks, lastFaces;
    private static boolean embeddium;
    private static boolean flywheel, colorwheel;
    private static int machineTests, machineHidden, machineInstances;
    private static int lastMachineTests, lastMachineHidden, lastMachineInstances;
    private static final AtomicLong CHANGES = new AtomicLong();
    private static final Matrix4f PRIOR_CLIP = new Matrix4f();
    private static WeakReference<Level> previousWorld = new WeakReference<>(null);
    private static long frame, generation, priorTick, priorChanges, priorFlags, previousActive, wallFrames;
    private static long blockViewGeneration, depthView, shadowScene;
    private static final Matrix4f PRIOR_PROJECTION=new Matrix4f();
    private static double priorX,priorY,priorZ, priorFx,priorFy,priorFz;
    private static int priorPlayerTick;
    private static FrontWall priorWall=FrontWall.NONE;
    private static long arrayHits, arrayVisits, earlyBlocks;

    private Visibility() {}

    public static void begin(Camera camera, GameRenderer renderer, Matrix4f view, Matrix4f projection) {
        frame++;
        rendering = null;
        front = FrontWall.NONE;
        sections = entities = blockEntities = faces = 0;
        machineTests = machineHidden = machineInstances = 0;
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        if (!Settings.enabled || level == null || !camera.isInitialized() || renderer.isPanoramicMode()) {
            ParallelCulling.stop();
            GpuOcclusion.begin(frame,depthView,CLIP,cx,cy,cz,false);
            AdaptiveCulling.reset();
            Tune137.reset();
            return;
        }
        Vec3 pos = camera.getPosition();
        cx = pos.x; cy = pos.y; cz = pos.z;
        Vector3f f = camera.getLookVector();
        fx = f.x; fy = f.y; fz = f.z;
        projection.mul(view, CLIP);
        FRUSTUM.set(CLIP);
        int limit = Settings.distance;
        limitSq = limit == 0 ? Double.POSITIVE_INFINITY : (double)limit * limit;
        Entity player = mc.player;
        checkWalls = Settings.occlusion && !level.isDebug() && (player == null || !player.isSpectator());
        aggressive = Settings.aggressive;
        exhaustive = Settings.exhaustive;
        OBJECTS.reset(exhaustive);
        TERRAIN.reset(exhaustive);
        MACHINES.reset(exhaustive);
        long tick=level.getGameTime(), changes=CHANGES.get();
        int playerTick=player==null ? -1 : player.tickCount;
        long flags=((long)limit<<16) | ((Settings.workers+1)<<8) | (aggressive?1:0) | (exhaustive?2:0)
                | (checkWalls?4:0) | (Settings.machines?8:0) | (Settings.blockEntities?16:0)
                | (Settings.terrain?32:0) | (Settings.entities?64:0) | (Settings.wallBoost?128:0)
                | (Settings.stationaryShadows?4096:0) | (Settings.dynamicShadows?8192:0)
                | (Settings.adaptive?16384:0) | (Settings.gpuOcclusion?32768:0)
                | (Settings.machineBoost?1L<<34:0) | (Settings.pipelineBoost?1L<<35:0) | (Settings.lightReuse?1L<<36:0);
        boolean scene=previousActive+1!=frame || previousWorld.get()!=level
                || priorChanges!=changes || priorFlags!=flags || !PRIOR_PROJECTION.equals(projection);
        if (scene) { shadowScene++; PRIOR_PROJECTION.set(projection); }
        // A block update invalidates visibility immediately. It need not reset
        // an entire timing trial at a fixed camera (e.g. a ticking factory).
        boolean viewpointChanged=previousActive+1!=frame || previousWorld.get()!=level
                || priorFlags!=flags || cx!=priorX || cy!=priorY || cz!=priorZ
                || fx!=priorFx || fy!=priorFy || fz!=priorFz || !PRIOR_CLIP.equals(CLIP);
        boolean changed=viewpointChanged || priorChanges!=changes;
        boolean newTick=tick!=priorTick || playerTick!=priorPlayerTick;
        if (checkWalls && !VersionBridge.shadowPass()) {
            front=!changed && !newTick ? priorWall : WALL_PROBE.find(CLIP,cx,cy,cz,fx,fy,fz,TERRAIN);
        }
        if (Tune137.begin(front.axis()!=0,viewpointChanged || !front.equals(priorWall),previousWorld.get()!=level,
                mc.screen==null && mc.getOverlay()==null && checkWalls && !VersionBridge.shadowPass())) {
            changed=scene=true;
            shadowScene++;
        }
        AdaptiveCulling.begin(scene,checkWalls && front.axis()==0 && Settings.adaptive,
                cx,cy,cz,fx,fy,fz);
        if (exhaustive && checkWalls && Settings.workers >= 0) {
            if (front.axis()!=0) ParallelCulling.park();
            else ParallelCulling.begin(level, Settings.workers, cx,cy,cz,fx,fy,fz,limitSq,CLIP,cx,cy,cz,front);
        }
        else ParallelCulling.stop();
        if (front.axis()!=0) wallFrames++;
        if (changed || !priorWall.equals(front)) { changed=true; depthView++; blockViewGeneration++; }
        GpuOcclusion.begin(frame,depthView,CLIP,cx,cy,cz,checkWalls && front.axis()==0 && Settings.gpuOcclusion
                && (Settings.entities || Settings.blockEntities || Settings.machines));
        if (scene) changed=true;
        if (changed || newTick) {
            generation++;
            if (previousWorld.get()!=level) previousWorld=new WeakReference<>(level);
            priorTick=tick;priorPlayerTick=playerTick;priorChanges=changes;priorFlags=flags;priorWall=front;
            priorX=cx;priorY=cy;priorZ=cz;priorFx=fx;priorFy=fy;priorFz=fz;PRIOR_CLIP.set(CLIP);
        }
        previousActive=frame;
        SECTIONS.clear();
        rendering = Thread.currentThread();
    }

    public static void end() {
        if (rendering==Thread.currentThread()) AdaptiveCulling.end();
        rendering = null;
        lastSections = sections;
        lastEntities = entities;
        lastBlocks = blockEntities;
        lastFaces = faces;
        lastMachineTests=machineTests;
        lastMachineHidden=machineHidden;
        lastMachineInstances=machineInstances;
    }

    public static String stats() {
        if (flywheel) return I18n.get("sightline.stats.flywheel", lastSections, lastFaces, lastEntities, lastBlocks, lastMachineInstances);
        if (embeddium) return I18n.get("sightline.stats.embeddium", lastSections, lastEntities, lastBlocks, lastFaces);
        return I18n.get("sightline.stats", lastSections, lastEntities, lastBlocks, lastFaces);
    }

    public static String rendererLabel() {
        String backend = colorwheel ? "Colorwheel" : "Flywheel";
        return embeddium ? (flywheel ? "Embeddium + "+backend : "Embeddium") : (flywheel ? backend : "");
    }

    public static String diagnostics() {
        return "terrain="+embeddium+" flywheel="+flywheel+" sections="+lastSections+" faces="+lastFaces+
                " entities="+lastEntities+" blockEntities="+lastBlocks+" tested="+lastMachineTests+
                " hidden="+lastMachineHidden+" instances="+lastMachineInstances+" wallAxis="+front.axis()
                +" "+Tune137.diagnostics()+" terrainHits137="+terrainHits+" wallFrames="+wallFrames+" earlyBlocks="+earlyBlocks+" arrayVisits="+arrayVisits+" arrayHits="+arrayHits;
    }
    public static void sceneChanged() { CHANGES.incrementAndGet(); GpuOcclusion.invalidate(); }
    public static long terrainFrame() { return frame; }
    public static long visibilityGeneration() { return generation + GpuOcclusion.revision(); }
    private static long terrainHits;
    static void terrainReuse(int count) { terrainHits+=count; }
    static long terrainGeneration(){return generation;}
    static boolean terrainSnapshotValid(){return rendering==Thread.currentThread() && priorChanges==CHANGES.get();}
    static long staticShadowGeneration() { return generation; }
    static long shadowScene() { return shadowScene; }
    static int wallAxis() { return front.axis(); }
    static double lookX() { return fx; }
    static double lookY() { return fy; }
    static double lookZ() { return fz; }
    static long blockViewGeneration() { return blockViewGeneration + GpuOcclusion.revision(); }
    static boolean blockOcclusionActive() {
        return rendering==Thread.currentThread() && Settings.enabled && Settings.blockEntities
                && checkWalls && !VersionBridge.shadowPass();
    }
    static boolean blockOutsideFrustum(double x0,double y0,double z0,double x1,double y1,double z1) {
        return !FRUSTUM.testAab((float)(x0-cx),(float)(y0-cy),(float)(z0-cz),
                (float)(x1-cx),(float)(y1-cy),(float)(z1-cz))
                || (checkWalls && WALL_PROBE.masked(x0,y0,z0,x1,y1,z1));
    }
    static boolean reuseShadows() {
        return rendering==Thread.currentThread() && Settings.enabled && checkWalls && Settings.occlusion
                && Settings.wallBoost && (front.axis()!=0 || Settings.stationaryShadows);
    }
    public static boolean wallBoost() {
        return rendering==Thread.currentThread() && front.axis()!=0 && Settings.enabled
                && Settings.wallBoost && Settings.occlusion && checkWalls;
    }
    static double wallMin(int axis) { return WALL_PROBE.min(axis); }
    static double wallMax(int axis) { return WALL_PROBE.max(axis); }
    public static boolean wallBoxActive() {
        return rendering==Thread.currentThread() && front.axis()!=0 && Settings.enabled && !VersionBridge.shadowPass();
    }
    public static boolean wallBoxOutside(double x0,double y0,double z0,double x1,double y1,double z1) {
        return front.axis()!=0 && (front.covers(x0,y0,z0,x1,y1,z1) || WALL_PROBE.outside(x0,y0,z0,x1,y1,z1)
                || front.axis()==4 && WALL_PROBE.masked(x0,y0,z0,x1,y1,z1));
    }
    public static boolean earlyBlocksActive() {
        return rendering==Thread.currentThread() && Settings.enabled && Settings.blockEntities
                && (front.axis()!=0 || Double.isFinite(limitSq)) && !VersionBridge.shadowPass();
    }
    public static void countEarlyBlocks(int n,boolean reused) {
        if (reused) arrayHits++; else arrayVisits++;
        earlyBlocks+=n;blockEntities+=n;
    }
    public static boolean beyondLimit(Vec3i p) { return outsideBlock(p); }
    static int machineTestCount() { return machineTests; }
    static int machineHideCount() { return machineHidden; }
    static void carryMachineStats(int checked,int hidden) { machineTests+=checked; machineHidden+=hidden; }
    public static boolean flywheelSeen() { return flywheel; }
    public static void machinePass() { flywheel=true; colorwheel=false; }
    public static void colorwheelPass() { colorwheel=true; }
    static double cameraX() { return cx; }
    static double cameraY() { return cy; }
    static double cameraZ() { return cz; }
    static double terrainLimitSq() {
        return rendering==Thread.currentThread() && Settings.enabled && Settings.terrain
                && !VersionBridge.shadowPass() ? limitSq : Double.POSITIVE_INFINITY;
    }
    static void recordSections(int n) {
        if (n>0 && rendering==Thread.currentThread()) sections+=n;
    }
    private static boolean outsideBlock(Vec3i pos) {
        if (!Double.isFinite(limitSq)) return false;
        double dx=pos.getX()+0.5-cx, dy=pos.getY()+0.5-cy, dz=pos.getZ()+0.5-cz;
        return dx*dx+dy*dy+dz*dz>limitSq;
    }
    // Only called by the owning frame's active visual collector. Forge permits
    // unbounded render boxes, which must not override an explicit block cutoff.
    static boolean outsideMachine(Vec3i pos) {
        if (!outsideBlock(pos)) return false;
        machineTests++;
        machineHidden++;
        return true;
    }
    public static boolean machinesActive() {
        return rendering==Thread.currentThread() && Settings.enabled && Settings.machines && !VersionBridge.shadowPass();
    }
    public static int gpuDistance() {
        return machinesActive() ? Settings.distance : 0;
    }
    public static int gpuWallAxis() { return machinesActive() && Math.abs(front.axis())<=3 ? front.axis() : 0; }
    public static int gpuWallBack() { return front.back(); }
    public static void addMachineInstances(int n) {
        if (rendering==Thread.currentThread() && n>0) machineInstances+=n;
    }
    public static boolean hideMachine(double x0,double y0,double z0,double x1,double y1,double z1) {
        if (!machinesActive() || !(x0<x1 && y0<y1 && z0<z1)
                || x0 < -64000000 || x1 > 64000000 || y0 < -64000000 || y1 > 64000000
                || z0 < -64000000 || z1 > 64000000) return false;
        machineTests++;
        // A single visual can own several very different shapes. Never use sparse
        // corner sampling for these instances, even when enabled for small entities.
        if (!hide(x0,y0,z0,x1,y1,z1,MACHINES,true)) return false;
        machineHidden++;
        return true;
    }

    static boolean embeddiumPass() {
        embeddium=true;
        return rendering==Thread.currentThread() && Settings.terrain;
    }

    public static boolean facesActive() {
        return rendering == Thread.currentThread() && exhaustive && Settings.enabled
                && Settings.terrain && Settings.exhaustive && !VersionBridge.shadowPass();
    }

    public static void recordFaces(int n) {
        if (n > 0 && rendering == Thread.currentThread()) faces += n;
    }

    /** Invoked only inside a facesActive() pass. Never use sparse sampling on terrain. */
    public static boolean hideFace(int x0, int y0, int z0, int x1, int y1, int z1) {
        if (rendering != Thread.currentThread() || !exhaustive) return false;
        if (wallBoxOutside(x0,y0,z0,x1,y1,z1)) return true;
        double d = Bounds.distanceSquared(cx, cy, cz, x0, y0, z0, x1, y1, z1);
        if (d <= 0.01) return false;
        if (d > limitSq || Bounds.behind(cx, cy, cz, fx, fy, fz, x0, y0, z0, x1, y1, z1)) return true;
        if (!FRUSTUM.testAab((float)(x0-cx), (float)(y0-cy), (float)(z0-cz),
                (float)(x1-cx), (float)(y1-cy), (float)(z1-cz))) return true;
        if (!checkWalls || front.axis()!=0 || TERRAIN.clearToFace(cx, cy, cz, (x0+x1)*0.5, (y0+y1)*0.5, (z0+z1)*0.5)) return false;
        return Occlusion.hiddenFull(TERRAIN, cx, cy, cz, x0-0.001, y0-0.001, z0-0.001,
                x1+0.001, y1+0.001, z1+0.001, false);
    }

    public static boolean hideSection(BlockPos origin) {
        return hideSection(origin.getX(),origin.getY(),origin.getZ());
    }

    static boolean hideSection(int x,int y,int z) {
        if (rendering != Thread.currentThread() || !Settings.terrain) return false;
        // Each layer traverses the same sections. Always reuse the exact result within
        // a frame, including in full-scan mode, but never across two camera snapshots.
        long key = BlockPos.asLong(x,y,z);
        byte prior = SECTIONS.get(key);
        if (prior != 0) return prior == 2;
        boolean hidden = hide(x - 0.5, y - 0.5, z - 0.5, x + 16.5, y + 16.5, z + 16.5, TERRAIN, true);
        SECTIONS.put(key, (byte)(hidden ? 2 : 1));
        if (hidden) sections++;
        return hidden;
    }

    public static boolean hideEntity(Entity entity) {
        if (rendering != Thread.currentThread() || !Settings.entities || entity.noCulling || VersionBridge.shadowPass()) return false;
        Minecraft mc = Minecraft.getInstance();
        if (entity == mc.getCameraEntity() || entity == mc.player || entity.level() != mc.level
                || mc.shouldEntityAppearGlowing(entity) || VersionBridge.leashed(entity)) return false;
        AABB box = entity.getBoundingBoxForCulling();
        if (box == null || box.hasNaN() || box.getSize() <= 0) return false;
        double dx = entity.tickCount == 0 ? 0 : entity.xOld - entity.getX();
        double dy = entity.tickCount == 0 ? 0 : entity.yOld - entity.getY();
        double dz = entity.tickCount == 0 ? 0 : entity.zOld - entity.getZ();
        // Protect player labels and connected geometry such as mounts and passengers.
        boolean walls = !(entity instanceof Player) && !entity.hasCustomName()
                && !entity.isPassenger() && !entity.isVehicle();
        if (!hide(box.minX + Math.min(0, dx) - 0.5, box.minY + Math.min(0, dy) - 0.5,
                box.minZ + Math.min(0, dz) - 0.5, box.maxX + Math.max(0, dx) + 0.5,
                box.maxY + Math.max(0, dy) + 0.5, box.maxZ + Math.max(0, dz) + 0.5, OBJECTS, walls)) return false;
        entities++;
        return true;
    }

    public static boolean hideBlockEntity(BlockEntity be) {
        if (rendering != Thread.currentThread() || !Settings.blockEntities || VersionBridge.shadowPass()) return false;
        if (BlockBatch.prechecked(be)) return false;
        Minecraft mc = Minecraft.getInstance();
        if (be.getLevel() != mc.level || be.isRemoved()) return false;
        if (outsideBlock(be.getBlockPos())) { blockEntities++; return true; }
        BlockEntityType<?> type = be.getType();
        if (type == BlockEntityType.BEACON || type == BlockEntityType.END_GATEWAY
                || type == BlockEntityType.STRUCTURE_BLOCK || type == BlockEntityType.PISTON) return false;
        BlockEntityRenderer<BlockEntity> renderer = mc.getBlockEntityRenderDispatcher().getRenderer(be);
        if (renderer == null || renderer.shouldRenderOffScreen(be)) return false;
        Vec3i p = be.getBlockPos();
        double pad = type == BlockEntityType.CHEST || type == BlockEntityType.TRAPPED_CHEST
                || type == BlockEntityType.BED || type == BlockEntityType.BANNER ? 1.05 : 0.55;
        if (!hide(p.getX()-pad, p.getY()-pad, p.getZ()-pad, p.getX()+1+pad, p.getY()+1+pad,
                p.getZ()+1+pad, OBJECTS, true)) return false;
        blockEntities++;
        return true;
    }

    private static boolean hide(double x0, double y0, double z0, double x1, double y1, double z1,
                                FrameSolids solids, boolean walls) {
        if (walls && wallBoxOutside(x0,y0,z0,x1,y1,z1)) return true;
        double d = Bounds.distanceSquared(cx, cy, cz, x0, y0, z0, x1, y1, z1);
        if (d <= 0.01) return false;
        if (d > limitSq || Bounds.behind(cx, cy, cz, fx, fy, fz, x0, y0, z0, x1, y1, z1)) return true;
        if (!FRUSTUM.testAab((float)(x0-cx), (float)(y0-cy), (float)(z0-cz),
                (float)(x1-cx), (float)(y1-cy), (float)(z1-cz))) return true;
        if (!walls || !checkWalls || front.axis()!=0 || !solids.available()) return false;
        if (WALL_PROBE.masked(x0,y0,z0,x1,y1,z1)) return true;
        if (solids!=TERRAIN && Settings.gpuOcclusion && GpuOcclusion.hidden(x0,y0,z0,x1,y1,z1)) return true;
        return objectProof(solids,exhaustive,exhaustive && Settings.workers>=0,aggressive && solids==OBJECTS,x0,y0,z0,x1,y1,z1);
    }

    static boolean objectProof(FrameSolids solids,boolean full,boolean threaded,boolean sample,
                               double x0,double y0,double z0,double x1,double y1,double z1) {
        if (!AdaptiveCulling.allow()) return false;
        long timing=AdaptiveCulling.start();
        boolean hidden=threaded ? ParallelCulling.hidden(x0,y0,z0,x1,y1,z1,sample)
                : full ? Occlusion.hiddenFull(solids, cx, cy, cz, x0, y0, z0, x1, y1, z1, sample)
                : Occlusion.hidden(solids, cx, cy, cz, x0, y0, z0, x1, y1, z1, sample);
        return AdaptiveCulling.finish(timing,hidden);
    }
}


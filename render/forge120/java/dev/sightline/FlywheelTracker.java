package dev.sightline;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.visual.BlockEntityVisual;
import dev.engine_room.flywheel.impl.visualization.VisualManagerImpl;
import dev.engine_room.flywheel.impl.visualization.VisualizationManagerImpl;
import dev.sightline.mixin.FlywheelStorageAccess;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.extensions.IForgeBlockEntity;

/** One per visualization manager. No world objects or handles in static caches. */
public final class FlywheelTracker implements Consumer<Instance>, BiConsumer<Object, Object> {
    private IdentityHashMap<FlywheelOwnership, Boolean> previous = new IdentityHashMap<>();
    private IdentityHashMap<FlywheelOwnership, Boolean> current = new IdentityHashMap<>();
    private final ArrayList<Instance> parts = new ArrayList<>(8);
    private final Consumer<Instance> collect = parts::add;
    static long epoch, maskRevision;
    private static final AtomicLong CHANGES=new AtomicLong();
    private static long scans, hits, tickHits;
    private int oldTests,oldHidden,oldSize;
    private long oldEpoch=-1, oldVersion, oldView, oldBlockView;
    private int originX,originY,originZ,oldMarked,marked;
    private boolean nativeSeen,originKnown,boost,oldBoost,addedMark,oldIndex,oldGpu,oldCovered;
    private final FlywheelOwners owners=new FlywheelOwners();
    private long lastEpoch=-1;
    private static WeakReference<FlywheelTracker> latest=new WeakReference<>(null);
    private final ArrayList<BlockEntityVisual<?>> dynamicHidden=new ArrayList<>();
    private static volatile boolean watching;
    private static final AtomicLong MEMBERSHIP=new AtomicLong();
    private long membership,postFrame=-1;
    private static long postUpdates;
    // Workers only signal a membership change. Collectors run after the
    // renderer has joined the frame plan and uploaded the final instance list.
    public static void membershipChanged() { if (watching) MEMBERSHIP.incrementAndGet(); }
    static void afterUploads() {
        if (!watching || !Visibility.machinesActive()) return;
        FlywheelTracker tracker=latest.get();
        if (tracker==null || tracker.lastEpoch!=epoch || tracker.postFrame==Visibility.terrainFrame()) return;
        tracker.postFrame=Visibility.terrainFrame();
        if (tracker.membership==MEMBERSHIP.get()) return;
        int before=tracker.marked;
        for (int i=0;i<tracker.dynamicHidden.size();i++) {
            BlockEntityVisual<?> visual=tracker.dynamicHidden.get(i);
            try {
                visual.collectCrumblingInstances(tracker.collect);
                FlywheelExtraParts.collect(visual,tracker.collect);
                for (int k=0;k<tracker.parts.size();k++) {
                    Instance part=tracker.parts.get(k);
                    if (part!=null && part.handle() instanceof FrameHidden h) tracker.mark(h);
                }
            } catch (RuntimeException | LinkageError unavailable) {
                // An unrecognized visual keeps its original draw submission.
            } finally { tracker.parts.clear(); }
        }
        if (tracker.marked!=before) {
            tracker.oldMarked=tracker.marked;
            maskRevision++;
            postUpdates+=tracker.marked-before;
        }
    }
    public void discard() {
        previous.clear();current.clear();parts.clear();dynamicHidden.clear();
        owners.reset();level=null;originKnown=false;oldEpoch=-1;
        if (lastEpoch==epoch && RenderSystem.isOnRenderThread()) {
            epoch++;maskRevision++;watching=false;
            latest.clear();FlywheelOwners.detach();
            EarlyVisuals.begin(false,true);EarlyVisuals.publish();
        }
    }
    public static void invalidate() { CHANGES.incrementAndGet(); }
    public static String diagnostics() {
        return "visualScans="+scans+" visualReuse="+hits+" fixedTickReuse="+tickHits+" lateModelParts="+postUpdates+" "+EarlyVisuals.diagnostics()+" "+FlywheelKinetics.diagnostics()+FlywheelOwners.diagnostics();
    }
    private ClientLevel level;
    private boolean warned;

    public void begin() {
        if (!current.isEmpty()) current.clear();
    }

    @Override public void accept(Instance instance) {
        if (instance == null) return;
        var owner=instance.handle();
        if (owner instanceof FrameHidden mark) {
            mark(mark);
        } else if (owner instanceof FlywheelOwnership handle) {
            nativeSeen=true;
            if (handle.sightline$hide()) current.put(handle, Boolean.TRUE);
        }
    }

    void mark(FrameHidden mark) {
        if (mark.sightline$marked(epoch)) return;
        if (!mark.sightline$marked(epoch-1)) addedMark=true;
        marked++;
        mark.sightline$mark(epoch);
    }

    public void finish() {
        if (!previous.isEmpty()) {
            for (FlywheelOwnership handle : previous.keySet()) {
                if (!current.containsKey(handle)) handle.sightline$restore();
            }
            previous.clear();
        }
        Visibility.addMachineInstances(current.size());
        IdentityHashMap<FlywheelOwnership, Boolean> swap = previous;
        previous = current;
        current = swap;
    }

    public void update(VisualizationManagerImpl manager, RenderContext context) {
        if (!RenderSystem.isOnRenderThread() || context.level() != Minecraft.getInstance().level) return;
        Visibility.machinePass();
        FlywheelStorageAccess storage=null;
        if (Visibility.machinesActive() && manager.blockEntities() instanceof VisualManagerImpl<?,?> blocks
                && blocks.getStorage() instanceof FlywheelStorageAccess s) storage=s;
        long version=CHANGES.get(), view=Visibility.visibilityGeneration();
        Vec3i origin=manager.renderOrigin();
        boolean moved=!originKnown || origin==null || origin.getX()!=originX || origin.getY()!=originY || origin.getZ()!=originZ;
        originKnown=origin!=null;
        if (origin!=null) { originX=origin.getX();originY=origin.getY();originZ=origin.getZ(); }
        boost=storage!=null && Settings.machineBoost;
        boolean wantsGpu=boost && Settings.occlusion && Settings.gpuOcclusion && Tune137.gpu();
        boolean indexed=boost && FlywheelOwners.colorActive() && (Tune137.mechanics() || wantsGpu)
                && storage.sightline$visuals().size()>=FlywheelOwners.MIN_VISUALS;
        FlywheelOwners.active=FlywheelOwners.covered=0;
        boolean gpu=false,covered=false;
        if (indexed) {
            owners.refresh(storage.sightline$visuals(),version,context.level(),moved || (oldEpoch>=0 && oldEpoch!=epoch));
            covered=owners.coveredByWall();
            gpu=!covered && owners.select(wantsGpu);
        } else owners.reset();
        boolean sameOwner=oldIndex==indexed && oldGpu==gpu && oldCovered==covered && !moved && storage!=null && oldEpoch==epoch && oldVersion==version
                && oldBoost==boost && oldSize==storage.sightline$visuals().size() && previous.isEmpty();
        long blockView=Visibility.blockViewGeneration();
        // The full-wall test uses only the current mask, eye, fixed bounds and
        // frustum. No worker results or per-tick animated poses enter it. The
        // GPU path likewise consumes dirty VBOs separately at draw time.
        boolean acrossTick=indexed && owners.onlyFixed() && (gpu || Visibility.wallBoxActive())
                && oldBlockView==blockView;
        if (sameOwner && dynamicHidden.isEmpty() && (oldView==view || acrossTick)) {
            if (oldView!=view) { oldView=view; tickHits++; }
            hits++;
            EarlyVisuals.selectPass();
            Visibility.carryMachineStats(oldTests,oldHidden);
            return;
        }
        lastEpoch=++epoch;
        dynamicHidden.clear();watching=false;
        if (latest.get()!=this) latest=new WeakReference<>(this);
        oldEpoch=-1;
        nativeSeen=false;
        marked=0;
        addedMark=false;
        oldBoost=boost; oldIndex=indexed; oldGpu=gpu; oldCovered=covered;
        begin();
        EarlyVisuals.begin(boost,moved);
        try {
            if (storage==null) return;
            scans++;
            level = context.level();
            int tests=Visibility.machineTestCount(), hidden=Visibility.machineHideCount();
            if (indexed) owners.visit(this,gpu);
            else storage.sightline$visuals().forEach(this);
            // Only frame marks can be reused. Native visibility handles must still
            // process ownership changes and restore handles every frame.
            if (!nativeSeen && !warned && version==CHANGES.get()) {
                oldTests=Visibility.machineTestCount()-tests;
                oldHidden=Visibility.machineHideCount()-hidden;
                oldSize=storage.sightline$visuals().size();
                oldVersion=version;oldView=view;oldBlockView=blockView;oldEpoch=epoch;
            }
        } finally {
            level = null;
            // Every new member was present last epoch, and the number of distinct
            // members is unchanged. This proves equality, even for a same-size swap
            // or a collector that yields the same model more than once.
            boolean sameMask=boost && sameOwner && oldEpoch==epoch && !addedMark && marked==oldMarked;
            if (!sameMask) maskRevision++;
            if (storage!=null) FlywheelKinetics.layout(sameMask,moved);
            oldMarked=marked;
            membership=MEMBERSHIP.get();
            watching=!dynamicHidden.isEmpty();
            EarlyVisuals.publish();
            // Also runs on a disabled frame, so switching off restores hidden instances.
            finish();
        }
    }

    @Override public void accept(Object key, Object value) {
        if (!(key instanceof BlockEntity be) || !(value instanceof BlockEntityVisual<?> visual)
                || be.isRemoved() || be.getLevel() != level || !(key instanceof IForgeBlockEntity forge)) return;
        try {
            BlockPos p = be.getBlockPos();
            boolean beyond = Visibility.outsideMachine(p);
            AABB box = beyond ? null : forge.getRenderBoundingBox();
            if (!beyond && box == null) return;
            // Keep the entire owner, including overhanging cog teeth and axle ends.
            // Infinite Forge boxes are deliberately rejected by hideMachine.
            if (beyond || Visibility.hideMachine(
                    Math.min(box.minX, p.getX() - 0.5), Math.min(box.minY, p.getY() - 0.5),
                    Math.min(box.minZ, p.getZ() - 0.5), Math.max(box.maxX, p.getX() + 1.5),
                    Math.max(box.maxY, p.getY() + 1.5), Math.max(box.maxZ, p.getZ() + 1.5))) {
                if (boost && visual instanceof FlywheelKinetics.Rotor rotor) {
                    Instance model=rotor.sightline$singleRotor();
                    if (model!=null) {
                        accept(model);
                        FlywheelKinetics.rotor();
                        return;
                    }
                }
                // Stage the collector so a failing addon cannot leave half a model hidden.
                visual.collectCrumblingInstances(collect);
                FlywheelExtraParts.collect(visual, collect);
                for (int i = 0; i < parts.size(); i++) accept(parts.get(i));
                if (oldIndex && visual instanceof dev.engine_room.flywheel.api.visual.DynamicVisual)
                    dynamicHidden.add(visual);
                if (beyond || boost) EarlyVisuals.consider(visual,be,parts,beyond,box);
            }
        } catch (RuntimeException | LinkageError incompatibleVisual) {
            if (!warned) {
                warned = true;
                System.getLogger("Sightline").log(System.Logger.Level.WARNING,
                        "Could not inspect Flywheel visual " + value.getClass().getName(), incompatibleVisual);
            }
        } finally {
            if (!parts.isEmpty()) parts.clear();
        }
    }
}

package dev.sightline;

import java.lang.ref.WeakReference;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.extensions.IForgeBlockEntity;

/** Conservative prepass for Embeddium's local block-entity render arrays. */
public final class BlockBatch {
    private static final FrameSolids SOLIDS=new FrameSolids();
    private static final String KINETICS="com.simibubi.create.content.kinetics.";
    private static final double GROUP_PAD=1.25;
    static final int FALLBACK=0, KEEP=1, DROP=2;
    private static long solidsFrame=-1,dispatchFrame=-1;
    private static WeakReference<BlockEntity[]> dispatched;
    private static long[] accepted;
    private static int cursor;
    private static boolean wall,grouped,parallel,full;
    private static int sx,sy,sz,checkedMask,blockedMask;
    private static long tested,frustum,occluded,groupTests,groupRejected,reuse,unknown,stableHits;
    private BlockBatch() {}

    public static String diagnostics() {
        return "batchTests="+tested+" batchFrustum="+frustum+" batchOccluded="+occluded
                +" batchGroups="+groupTests+" batchGroupRejected="+groupRejected
                +" batchReuse="+reuse+" batchUnknown="+unknown+" batchStable="+stableHits;
    }

    static void prepare(int size) {
        wall=Visibility.wallBoxActive();
        full=Settings.exhaustive;
        parallel=full && Settings.workers>=0;
        grouped=size>=32;
        checkedMask=blockedMask=0;
        long frame=Visibility.terrainFrame();
        if (!parallel && !wall && solidsFrame!=frame) {
            SOLIDS.reset(full);
            solidsFrame=frame;
        }
    }

    static void dispatched(WeakReference<BlockEntity[]> output,long[] eligible) {
        dispatched=output;
        accepted=eligible;
        dispatchFrame=Visibility.terrainFrame();
        cursor=0;
    }

    // Only a homogeneous array of exact vanilla chest owners can enter here.
    // A renderer reload, removal, level switch or new outline must be visible on
    // the next tick even if the camera and all solid voxel data stayed unchanged.
    static boolean revalidate(BlockEntity[] input,int[] dropped,int count) {
        Minecraft mc=Minecraft.getInstance();
        if (mc.level==null || mc.player==null || input[0].getLevel()!=mc.level) return false;
        var renderer=mc.getBlockEntityRenderDispatcher().getRenderer(input[0]);
        if (renderer==null || renderer.getClass()!=ChestRenderer.class) return false;
        for (int i=0;i<count;i++) {
            BlockEntity be=input[dropped[i]];
            if (be.isRemoved() || be.getLevel()!=mc.level || !((Object)be instanceof IForgeBlockEntity forge)
                    || forge.hasCustomOutlineRendering(mc.player)) return false;
        }
        stableHits+=input.length;
        return true;
    }

    // The Embeddium loop visits this array in order. Its viewport check may skip
    // entries between dispatcher calls. A missed match always uses the normal path.
    // Neither the weak cache key nor a previous level is retained here.
    public static boolean prechecked(BlockEntity be) {
        if (dispatched==null || dispatchFrame!=Visibility.terrainFrame()) return false;
        BlockEntity[] source=dispatched.get();
        if (source==null) return false;
        for (int i=cursor;i<source.length;i++) if (source[i]==be) {
            cursor=i+1;
            if (cursor==source.length) dispatched=null;
            if (accepted!=null && (accepted[i>>>6]&(1L<<(i&63)))==0) return false;
            reuse++;
            return true;
        }
        dispatched=null;
        return false;
    }

    // Whitelist exact owner AND renderer classes. Custom models, unbounded
    // emitters and outlines keep the original Embeddium/Forge render checks.
    static int classify(BlockEntity be) {
        if (!((Object)be instanceof IForgeBlockEntity forge) || be.isRemoved()) return FALLBACK;
        Class<?> type=be.getClass();
        boolean chest=type==ChestBlockEntity.class || type==TrappedChestBlockEntity.class
                || type==EnderChestBlockEntity.class;
        if (!chest && !kineticOwner(type)) { unknown++; return FALLBACK; }
        Minecraft mc=Minecraft.getInstance();
        if (mc.level==null || be.getLevel()!=mc.level || mc.player==null) return FALLBACK;
        var renderer=mc.getBlockEntityRenderDispatcher().getRenderer(be);
        if (renderer==null || (chest ? renderer.getClass()!=ChestRenderer.class : !kineticRenderer(renderer.getClass()))
                || renderer.shouldRenderOffScreen(be) || forge.hasCustomOutlineRendering(mc.player)) return FALLBACK;
        AABB b=forge.getRenderBoundingBox();
        if (b==null || !(b.minX<b.maxX && b.minY<b.maxY && b.minZ<b.maxZ
                && b.minX>=-64000000 && b.minY>=-64000000 && b.minZ>=-64000000
                && b.maxX<=64000000 && b.maxY<=64000000 && b.maxZ<=64000000)) return FALLBACK;
        BlockPos p=be.getBlockPos();
        double x=p.getX(),y=p.getY(),z=p.getZ();
        // Include the open lid, the other chest half and protruding cog teeth.
        // Never shrink Forge's actual render box, even when it is asymmetric.
        double pad=chest ? 1.05 : 0.625;
        double x0=Math.min(b.minX-0.03125,x-pad),y0=Math.min(b.minY-0.03125,y-pad),z0=Math.min(b.minZ-0.03125,z-pad);
        double x1=Math.max(b.maxX+0.03125,x+1+pad),y1=Math.max(b.maxY+0.03125,y+1+pad),z1=Math.max(b.maxZ+0.03125,z+1+pad);
        tested++;
        if (wall) {
            if (!Visibility.wallBoxOutside(x0,y0,z0,x1,y1,z1)) return KEEP;
            occluded++;
            return DROP;
        }
        if (Visibility.blockOutsideFrustum(x0,y0,z0,x1,y1,z1)) { frustum++; return DROP; }
        if (grouped && groupHidden(p,x0,y0,z0,x1,y1,z1)) { groupRejected++; occluded++; return DROP; }
        if (!covered(x0,y0,z0,x1,y1,z1)) return KEEP;
        occluded++;
        return DROP;
    }

    private static boolean kineticOwner(Class<?> type) {
        return switch(type.getName()) {
            case KINETICS+"simpleRelays.BracketedKineticBlockEntity", KINETICS+"simpleRelays.SimpleKineticBlockEntity",
                 KINETICS+"gearbox.GearboxBlockEntity", KINETICS+"transmission.ClutchBlockEntity",
                 KINETICS+"transmission.GearshiftBlockEntity" -> true;
            default -> false;
        };
    }

    private static boolean kineticRenderer(Class<?> type) {
        return switch(type.getName()) {
            case KINETICS+"simpleRelays.BracketedKineticBlockEntityRenderer", KINETICS+"base.ShaftRenderer",
                 KINETICS+"base.KineticBlockEntityRenderer", KINETICS+"simpleRelays.encased.EncasedCogRenderer",
                 KINETICS+"gearbox.GearboxRenderer", KINETICS+"transmission.SplitShaftRenderer" -> true;
            default -> false;
        };
    }

    private static boolean groupHidden(BlockPos p,double x0,double y0,double z0,double x1,double y1,double z1) {
        int gx=p.getX()&~7,gy=p.getY()&~7,gz=p.getZ()&~7;
        if (x0<gx-GROUP_PAD || y0<gy-GROUP_PAD || z0<gz-GROUP_PAD
                || x1>gx+8+GROUP_PAD || y1>gy+8+GROUP_PAD || z1>gz+8+GROUP_PAD) return false;
        // Embeddium normally supplies one 16-cube section per array. Verify its
        // coordinates nevertheless, so a replacement list cannot alias any group.
        if (sx!=(gx>>4) || sy!=(gy>>4) || sz!=(gz>>4)) {
            sx=gx>>4;sy=gy>>4;sz=gz>>4;
            checkedMask=blockedMask=0;
        }
        int bit=1<<(((gx&8)>>3)|((gy&8)>>2)|((gz&8)>>1));
        if ((checkedMask&bit)==0) {
            groupTests++;
            if (covered(gx-GROUP_PAD,gy-GROUP_PAD,gz-GROUP_PAD,gx+8+GROUP_PAD,gy+8+GROUP_PAD,gz+8+GROUP_PAD))
                blockedMask|=bit;
            checkedMask|=bit;
        }
        return (blockedMask&bit)!=0;
    }

    private static boolean covered(double x0,double y0,double z0,double x1,double y1,double z1) {
        // The existing worker path only receives bounds and immutable masks of
        // opaque model cubes. No chest or machine render box becomes a blocker.
        if (Settings.gpuOcclusion && GpuOcclusion.hidden(x0,y0,z0,x1,y1,z1)) return true;
        if (!parallel && !SOLIDS.available()) return false;
        return Visibility.objectProof(SOLIDS,full,parallel,false,x0,y0,z0,x1,y1,z1);
    }
}

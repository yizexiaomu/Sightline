package dev.sightline;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity;
import org.joml.Matrix4f;

/** Only the Oculus 1.8.0 hook can open this scope. No optional types in this class. */
public final class WallCaster {
    private static final WallCasterPlane PLANE=new WallCasterPlane();
    private static final BlockEntity[] EMPTY=new BlockEntity[0];
    private static Thread owner;
    private static long passes,tested,skipped,retained,rebuilt;
    private static final WeakHashMap<BlockEntity[],Section> SECTIONS=new WeakHashMap<>();
    // No retained world or renderer references. Embeddium may release an array
    // at any time, and a changed position in the same slot fails validation.
    private static final class Section {
        final WallCasterPlane.Certificate sun=new WallCasterPlane.Certificate();
        final int[] rejected;
        final long[] positions;
        int count;
        long generation, built;
        WeakReference<BlockEntity[]> result;
        Section(BlockEntity[] array) {
            rejected=new int[array.length];positions=new long[array.length];
        }
        BlockEntity[] reuse(BlockEntity[] input) {
            if (result==null || generation!=Visibility.blockViewGeneration() || passes-built>=12
                    || !sun.covers(PLANE)) return null;
            BlockEntity[] kept=result.get();
            if (kept==null) return null;
            Minecraft mc=Minecraft.getInstance();
            int drop=0;
            for (int i=0;i<input.length;i++) {
                BlockEntity be=input[i];
                if (drop<count && rejected[drop]==i) {
                    if (be==null || be.getClass()!=ChestBlockEntity.class || be.getType()!=BlockEntityType.CHEST || be.isRemoved()
                            || be.getLevel()!=mc.level || be.getBlockPos().asLong()!=positions[drop]) return null;
                    // The dispatcher is indexed by BlockEntityType. All cached
                    // omissions have the same exact vanilla type and renderer.
                    if (drop==0) {
                        var renderer=mc.getBlockEntityRenderDispatcher().getRenderer(be);
                        if (renderer==null || renderer.getClass()!=ChestRenderer.class) return null;
                    }
                    drop++;
                } else if (kept[i-drop]!=be) return null;
            }
            retained+=drop;
            skipped+=drop;
            tested+=drop;
            return kept;
        }
        BlockEntity[] rebuild(BlockEntity[] input) {
            rebuilt++;
            result=null;
            count=0;
            sun.begin(PLANE);
            boolean cacheable=true;
            for(int i=0;i<input.length;i++) {
                BlockEntity be=input[i];
                if (!skip(be)) continue;
                rejected[count]=i;
                if (be.getClass()!=ChestBlockEntity.class || be.getType()!=BlockEntityType.CHEST) cacheable=false;
                BlockPos pos=be.getBlockPos();
                positions[count++]=pos.asLong();
                sun.add(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5);
            }
            if (count==0) return input;
            BlockEntity[] out=count==input.length ? EMPTY : new BlockEntity[input.length-count];
            if (out!=EMPTY) {
                int from=0;
                for(int k=0;k<count;k++) {
                    int end=rejected[k];
                    if (end>from) System.arraycopy(input,from,out,from-k,end-from);
                    from=end+1;
                }
                if (from<input.length) System.arraycopy(input,from,out,from-count,input.length-from);
            }
            if (cacheable) {
                generation=Visibility.blockViewGeneration();
                built=passes;
                result=new WeakReference<>(out);
            }
            return out;
        }
    }
    private static String status="idle";
    private WallCaster() {}

    public static String diagnostics() {
        return "casterPasses="+passes+" casterTested="+tested+" casterSkipped="+skipped+" casterStatus="+status
                +" casterRetained="+retained+" casterRebuilt="+rebuilt;
    }

    public static void begin() {
        owner=null;
        if (!Visibility.wallBoost() || !Settings.blockEntities) { status="inactive"; return; }
        try {
            var level=Minecraft.getInstance().level;
            if (level==null || level.dimension()!=Level.OVERWORLD) { status="dimension"; return; }
            if (!Oculus.prepare()) return;
            owner=Thread.currentThread();
            passes++;
            status="projected";
        } catch (RuntimeException | LinkageError incompatible) {
            status="unsupported";
        }
    }

    public static void end() { owner=null; }

    static boolean active() {
        return owner==Thread.currentThread() && Settings.blockEntities && Visibility.wallBoost();
    }

    // Loaded only by the version-gated mixin during an actual block-entity shadow pass.
    private static final class Oculus {
        static boolean prepare() {
            status="shader";
            if (!net.irisshaders.iris.shadows.ShadowRenderer.ACTIVE
                    || !"iterationRP Alpha 0.8.9.zip".equals(net.irisshaders.iris.Iris.getCurrentPackName())) return false;
            var pack=net.irisshaders.iris.Iris.getCurrentPack().orElse(null);
            if (pack==null) return false;
            // Default iterationRP rotates and uniformly scales the shadow plane. A custom
            // sunrise rotation would change the light direction and invalidate this test.
            status="sun-rotation";
            var values=pack.getShaderPackOptions().getOptionValues();
            if (!"0".equals(values.getStringValueOrDefault("SUNRISE_ROTATION"))) return false;
            status="matrix";
            Matrix4f p=net.irisshaders.iris.shadows.ShadowRenderer.PROJECTION;
            if (p==null || !p.isFinite() || p.m03()!=0 || p.m13()!=0 || p.m23()!=0
                    || p.m33()!=1 || p.m20()!=0 || p.m21()!=0 || p.m00()==0 || p.m11()==0) return false;
            Matrix4f m=net.irisshaders.iris.shadows.ShadowRenderer.MODELVIEW;
            return m!=null && m.isFinite() && PLANE.set(m.m00(),m.m10(),m.m20(),m.m01(),m.m11(),m.m21(),
                    Visibility.wallMin(0),Visibility.wallMin(1),Visibility.wallMin(2),
                    Visibility.wallMax(0),Visibility.wallMax(1),Visibility.wallMax(2));
        }
    }

    /** Embeddium owns the input. The renderer treats a null or empty array as no entries. */
    static BlockEntity[] filter(BlockEntity[] input) {
        if (input==null || input.length==0) return input;
        if (input.length>=24 && input.length<=4096 && Tune137.shadows() && Math.abs(Visibility.wallAxis())<=3
                && input[0]!=null && input[0].getClass()==ChestBlockEntity.class) {
            Section cache=SECTIONS.computeIfAbsent(input,Section::new);
            BlockEntity[] previous=cache.reuse(input);
            return previous==null ? cache.rebuild(input) : previous;
        }
        BlockEntity[] out=null;
        int kept=0;
        for (int i=0;i<input.length;i++) {
            BlockEntity be=input[i];
            if (skip(be)) continue;
            if (kept!=i && out==null) out=Arrays.copyOf(input,input.length-1);
            if (out!=null) out[kept]=be;
            kept++;
        }
        if (kept==input.length) return input;
        if (kept==0) return EMPTY;
        if (out==null) return Arrays.copyOf(input,kept);
        return kept==out.length ? out : Arrays.copyOf(out,kept);
    }

    /** Oculus' default renderer uses a list instead of Embeddium's section arrays. */
    public static Iterator<BlockEntity> iterator(List<BlockEntity> input) {
        if (!active()) return input.iterator();
        ArrayList<BlockEntity> out=null;
        int i=0;
        for (BlockEntity be:input) {
            if (skip(be)) {
                if (out==null) {
                    out=new ArrayList<>(input.size()-1);
                    out.addAll(input.subList(0,i));
                }
            } else if (out!=null) out.add(be);
            i++;
        }
        return out==null ? input.iterator() : out.iterator();
    }

    private static boolean skip(BlockEntity be) {
        if (be==null) return false;
        Class<?> type=be.getClass();
        if (type!=ChestBlockEntity.class && type!=TrappedChestBlockEntity.class
                && type!=EnderChestBlockEntity.class) return false;
        Minecraft mc=Minecraft.getInstance();
        if (be.isRemoved() || be.getLevel()!=mc.level) return false;
        tested++;
        BlockPos p=be.getBlockPos();
        double x=p.getX()+0.5,y=p.getY()+0.5,z=p.getZ()+0.5;
        double dx=x-Visibility.cameraX(),dy=y-Visibility.cameraY(),dz=z-Visibility.cameraZ();
        if (dx*dx+dy*dy+dz*dz<64 || !PLANE.separated(x,y,z)
                || !Visibility.wallBoxOutside(x-2.5,y-2.5,z-2.5,x+2.5,y+2.5,z+2.5)) return false;
        var renderer=mc.getBlockEntityRenderDispatcher().getRenderer(be);
        if (renderer==null || renderer.getClass()!=ChestRenderer.class) return false;
        skipped++;
        return true;
    }
}

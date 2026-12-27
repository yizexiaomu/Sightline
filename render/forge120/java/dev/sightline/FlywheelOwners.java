package dev.sightline;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.visual.BlockEntityVisual;
import java.util.ArrayList;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.extensions.IForgeBlockEntity;

/** Per-manager mapping for audited world visuals with a fixed owning block. */
public final class FlywheelOwners implements BiConsumer<Object,Object> {
    public interface Handle extends FrameHidden {
        void sightline$bindOwner(Owner value);
        Owner sightline$owner();
    }
    public static final class Owner {
        final long id;
        final BlockPos pos;
        final double x0,y0,z0,x1,y1,z1;
        private long fallbackFrame=-1;
        private boolean fallback;
        Owner(long id,BlockPos p,AABB box) {
            this.id=id;pos=p.immutable();
            x0=Math.min(box.minX,p.getX()-.5); y0=Math.min(box.minY,p.getY()-.5); z0=Math.min(box.minZ,p.getZ()-.5);
            x1=Math.max(box.maxX,p.getX()+1.5); y1=Math.max(box.maxY,p.getY()+1.5); z1=Math.max(box.maxZ,p.getZ()+1.5);
        }
        boolean hidden() {
            if (fallbackFrame!=Visibility.terrainFrame()) {
                fallbackFrame=Visibility.terrainFrame();
                fallback=Visibility.outsideMachine(pos) || Visibility.hideMachine(x0,y0,z0,x1,y1,z1);
            }
            return fallback;
        }
        boolean write(float[] data,int i,int x,int y,int z) {
            double cx=pos.getX()+.5-x,cy=pos.getY()+.5-y,cz=pos.getZ()+.5-z;
            if (!(Math.abs(cx)<8192 && Math.abs(cy)<8192 && Math.abs(cz)<8192)) return false;
            data[i]=(float)cx;data[i+1]=(float)cy;data[i+2]=(float)cz;
            data[i+4]=Math.nextDown((float)(x0-x));data[i+5]=Math.nextDown((float)(y0-y));data[i+6]=Math.nextDown((float)(z0-z));
            data[i+8]=Math.nextUp((float)(x1-x));data[i+9]=Math.nextUp((float)(y1-y));data[i+10]=Math.nextUp((float)(z1-z));
            return true;
        }
    }
    static final int MIN_VISUALS=512;
    private record Bound(Owner owner,Handle[] handles) {}
    private static final String RELAY="com.simibubi.create.content.kinetics.simpleRelays.";
    private static long sequence,builds,retained,submitted,matched,misses;
    static long active,covered;
    private double minX,minY,minZ,maxX,maxY,maxZ;
    private static long groupProofs,groupRejected;
    // A native Flywheel renderer can have thousands of the same visual
    // classes and none of the Colorwheel handles. Never index those worlds.
    private static long colorFrame=-10;
    static void colorPass() { colorFrame=Visibility.terrainFrame(); }
    static void detach() { active=covered=0;colorFrame=-10; }
    private static final class Vanillin {
        static final boolean SUPPORTED=check();
        private static boolean check() {
            try {
                return net.minecraftforge.fml.ModList.get().getModContainerById("vanillin")
                        .map(mod->"1.1.3".equals(mod.getModInfo().getVersion().toString())).orElse(false);
            } catch (RuntimeException | LinkageError unavailable) { return false; }
        }
    }
    static boolean colorActive() { return colorFrame>=Visibility.terrainFrame()-1; }
    private final ArrayList<Bound> fixed=new ArrayList<>();
    private final ArrayList<Object> others=new ArrayList<>();
    private final ArrayList<Instance> parts=new ArrayList<>(4);
    private final Consumer<Instance> collect=parts::add;
    private long version=Long.MIN_VALUE, id;
    private int size;
    private ClientLevel level;
    void reset() {
        if (id==0) return;
        fixed.clear();others.clear();id=0;
        version=Long.MIN_VALUE;
    }
    void refresh(Map<?,?> map,long revision,ClientLevel world,boolean changed) {
        if (!changed && version==revision && id!=0 && map.size()==size) { retained++; return; }
        reset();
        id=++sequence;
        minX=minY=minZ=Double.POSITIVE_INFINITY;
        maxX=maxY=maxZ=Double.NEGATIVE_INFINITY;
        level=world;
        try { map.forEach(this); }
        finally { level=null;parts.clear(); }
        version=revision;
        size=map.size();
        builds++;
    }
    @Override public void accept(Object key,Object value) {
        try {
            if (key instanceof BlockEntity be && value instanceof BlockEntityVisual<?> visual
                    && !be.isRemoved() && be.getLevel()==level && (key instanceof IForgeBlockEntity forge)
                    && bind(be,visual,forge)) return;
        } catch (RuntimeException | LinkageError unavailable) { /* Ordinary per-frame collector handles addons. */ }
        finally { parts.clear(); }
        others.add(key);others.add(value);
    }
    private boolean bind(BlockEntity be,BlockEntityVisual<?> visual,IForgeBlockEntity forge) {
        if (visual instanceof FlywheelKinetics.Rotor rotor) {
            String owner=be.getClass().getName();
            if (!owner.equals(RELAY+"BracketedKineticBlockEntity") && !owner.equals(RELAY+"SimpleKineticBlockEntity")) return false;
            Instance model=rotor.sightline$singleRotor();
            if (model==null) return false;
            parts.add(model);
        } else if (be.getClass()==ChestBlockEntity.class && Vanillin.SUPPORTED
                && visual.getClass().getName().equals("dev.engine_room.vanillin.visuals.ChestVisual")) {
            // ChestVisual's three model parts all belong to the same owner.
            // Its animated lid remains in the original VBO, and dirty uploads
            // force a new compact gather even with an unchanged camera.
            visual.collectCrumblingInstances(collect);
        } else return false;
        if (parts.isEmpty() || parts.size()>8) return false;
        AABB b=forge.getRenderBoundingBox();
        BlockPos pos=be.getBlockPos();
        if (b==null || !(b.minX<b.maxX && b.minY<b.maxY && b.minZ<b.maxZ
                && b.minX>=pos.getX()-4 && b.minY>=pos.getY()-4 && b.minZ>=pos.getZ()-4
                && b.maxX<=pos.getX()+5 && b.maxY<=pos.getY()+5 && b.maxZ<=pos.getZ()+5)) return false;
        Handle[] handles=new Handle[parts.size()];
        for (int i=0;i<handles.length;i++) {
            Instance model=parts.get(i);
            if (model==null || !(model.handle() instanceof Handle h)) return false;
            handles[i]=h;
        }
        Owner entry=new Owner(id,pos,b);
        for (Handle h:handles) h.sightline$bindOwner(entry);
        fixed.add(new Bound(entry,handles));
        minX=Math.min(minX,entry.x0);minY=Math.min(minY,entry.y0);minZ=Math.min(minZ,entry.z0);
        maxX=Math.max(maxX,entry.x1);maxY=Math.max(maxY,entry.y1);maxZ=Math.max(maxZ,entry.z1);
        matched++;
        return true;
    }
    boolean onlyFixed() { return !fixed.isEmpty() && others.isEmpty(); }
    boolean coveredByWall() {
        // A complete proof for the union implies every contained owner is
        // hidden. Do not stamp thousands of handles, even in mixed factories.
        if (fixed.isEmpty() || !Visibility.wallBoxActive()
                || !Visibility.wallBoxOutside(minX,minY,minZ,maxX,maxY,maxZ)) return false;
        covered=id;
        groupProofs++;
        groupRejected+=fixed.size();
        return true;
    }
    boolean select(boolean request) {
        boolean ready=request && fixed.size()>=128 && GpuOwnerKernel.available()
                && (GpuOcclusion.ownerDepth(true)>0 || Settings.adaptive && GpuOcclusion.ownerFrustum());
        active=ready ? id : 0;
        return ready;
    }
    void visit(FlywheelTracker tracker,boolean gpu) {
        if (covered==id) {
            Visibility.carryMachineStats(fixed.size(),fixed.size());
        } else if (gpu) {
            submitted+=fixed.size();
            // The exact survivor count is GPU-only. Never report an estimate.
            Visibility.carryMachineStats(fixed.size(),0);
        } else for (int i=0;i<fixed.size();i++) {
            Bound item=fixed.get(i);
            if (item.owner.hidden()) for (Handle handle:item.handles) tracker.mark(handle);
        }
        for (int i=0;i<others.size();i+=2) tracker.accept(others.get(i),others.get(i+1));
    }
    static Owner current(Instance instance) {
        if (active==0 || !(instance.handle() instanceof Handle h)) return null;
        Owner o=h.sightline$owner();
        return o!=null && o.id==active ? o : null;
    }
    static boolean hidden(Instance i,long epoch) {
        var handle=i.handle();
        if (handle instanceof FrameHidden h && h.sightline$marked(epoch)) return true;
        if ((covered==0 && active==0) || !(handle instanceof Handle h)) return false;
        Owner o=h.sightline$owner();
        if (o==null) return false;
        if (o.id==covered) return true;
        if (o.id!=active) return false;
        misses++;
        return o.hidden();
    }
    static String diagnostics() {
        return " ownerBuilds="+builds+" ownerRetained="+retained+" ownerMatched="+matched
                +" ownerWallGroups="+groupProofs+" ownerWallRejected="+groupRejected
                +" gpuOwnerCandidates="+submitted+" gpuOwnerFallbackRows="+misses;
    }
}

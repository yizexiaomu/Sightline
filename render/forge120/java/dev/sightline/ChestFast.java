package dev.sightline;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.nio.ByteBuffer;
import me.jellysquid.mods.sodium.client.render.immediate.model.EntityRenderer;
import me.jellysquid.mods.sodium.client.render.immediate.model.ModelCuboid;
import me.jellysquid.mods.sodium.client.render.immediate.model.ModelPartData;
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter;
import net.caffeinemc.mods.sodium.api.vertex.format.VertexFormatDescription;
import net.caffeinemc.mods.sodium.api.vertex.format.common.ModelVertex;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.SpriteCoordinateExpander;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * Cache only Embeddium's standard MODEL stream, before the sprite expander.
 * The normal renderer still selects the texture, sprite, outline, block ID,
 * shader, light and overlay. Iris extends the fresh copy of the stream as usual.
 * There are no retained world or block entity references.
 */
public final class ChestFast implements VertexBufferWriter {
    private static final int COUNT=72, BYTES=36*COUNT, LIMIT=4096, PER_FRAME=128;
    private static long hits, builds, rejects, unsupported;
    private final Slot[] slots=new Slot[LIMIT];
    private final ByteBuffer[] pages=new ByteBuffer[LIMIT/32];
    private long frame=-1, view=-1, owner;
    private int intakes, allocated, written;
    private boolean ready, steady, broken;
    private long writeAddress;
    private final ModelPart[] parts=new ModelPart[3];
    private final ModelCuboid[] cubes=new ModelCuboid[3];

    private static final class Slot {
        final Matrix4f model=new Matrix4f();
        final Matrix3f normal=new Matrix3f();
        final int index;
        long key;
        int light, overlay;
        boolean valid;
        Slot(int index) { this.index=index; }
    }

    public static String diagnostics() {
        return "chestFastHits="+hits+" chestFastBuilds="+builds+" chestFastRejects="+rejects
                +" chestFastUnsupported="+unsupported;
    }

    public void begin(BlockEntity be) {
        ready=false;
        if (broken || !Settings.enabled || !Settings.adaptive || !Settings.blockEntities
                || !Visibility.blockOcclusionActive() || be==null || be.getClass()!=ChestBlockEntity.class) return;
        long now=Visibility.terrainFrame();
        if (frame!=now) {
            long current=Visibility.blockViewGeneration();
            steady=now==frame+1 && current==view;
            view=current;
            frame=now;
            intakes=0;
        }
        if (!steady || be.isRemoved() || be.getLevel()==null) return;
        var state=be.getBlockState();
        if (state.getBlock()!=Blocks.CHEST || state.getValue(ChestBlock.TYPE)!=ChestType.SINGLE) return;
        owner=be.getBlockPos().asLong();
        ready=true;
    }

    private boolean compatible(ModelPart p, int part) {
        if (!p.visible || p.skipDraw || p.xScale!=1 || p.yScale!=1 || p.zScale!=1
                || p.yRot!=0 || p.zRot!=0 || p.x!=0 || p.y!=(part==2 ? 0 : 9)
                || p.z!=(part==2 ? 0 : 1) || (part==2 && p.xRot!=0)
                || !((Object)p instanceof ModelPartData data)) return false;
        ModelCuboid[] all=data.getCuboids();
        if (all==null || all.length!=1 || all[0]==null || data.getChildren()==null
                || data.getChildren().length!=0) return false;
        if (parts[part]==null) { parts[part]=p; cubes[part]=all[0]; }
        return parts[part]==p && cubes[part]==all[0];
    }

    public boolean draw(PoseStack pose, VertexConsumer target, ModelPart lid, ModelPart lock,
                        ModelPart bottom, float openness, int light, int overlay) {
        if (!ready) return false;
        ready=false;
        if (openness!=0 || target.getClass()!=SpriteCoordinateExpander.class || !compatible(lid,0)
                || !compatible(lock,1) || !compatible(bottom,2)) { rejects++; return false; }
        var writer=VertexBufferWriter.tryOf(target);
        if (writer==null || ModelVertex.FORMAT.stride()!=36) { unsupported++; return false; }
        // The position is an index only. A collision never authorizes reuse.
        long hash=owner*0x9E3779B97F4A7C15L;
        int bucket=(int)((hash^(hash>>>24))>>>52);
        Slot s=null;
        for (int probe=0;probe<8;probe++) {
            int idx=(bucket+probe)&(LIMIT-1);
            s=slots[idx];
            if (s==null) {
                if (intakes>=PER_FRAME) return false;
                s=new Slot(allocated++);
                slots[idx]=s;
                break;
            }
            if (s.key==owner) break;
        }
        PoseStack.Pose matrix=pose.last();
        boolean match=s.valid && s.key==owner && s.light==light && s.overlay==overlay
                && s.model.equals(matrix.pose()) && s.normal.equals(matrix.normal());
        if (!match && intakes>=PER_FRAME) return false;
        int page=s.index>>>5;
        if (pages[page]==null) pages[page]=ByteBuffer.allocateDirect(BYTES*32);
        ByteBuffer memory=pages[page];
        long address=MemoryUtil.memAddress(memory)+(s.index&31)*BYTES;
        try {
            // ChestRenderer writes these even on a closed chest. Keep that side effect.
            lid.xRot=lock.xRot=-(openness*1.5707964f);
            if (!match) {
                intakes++;
                s.valid=false;
                written=0;
                writeAddress=address;
                EntityRenderer.render(pose,this,lid,light,overlay,-1);
                EntityRenderer.render(pose,this,lock,light,overlay,-1);
                EntityRenderer.render(pose,this,bottom,light,overlay,-1);
                writeAddress=0;
                if (written!=COUNT) {
                    broken=true;
                    unsupported++;
                    return false;
                }
                s.model.set(matrix.pose()); s.normal.set(matrix.normal());
                s.light=light; s.overlay=overlay; s.key=owner; s.valid=true;
                builds++;
            } else hits++;
            // SpriteCoordinateExpander mutates the incoming UVs. Never give it
            // the cache itself. Push through the original writer, in model order.
            try (MemoryStack stack=MemoryStack.stackPush()) {
                VertexBufferWriter.copyInto(writer,stack,address,COUNT,ModelVertex.FORMAT);
            }
            return true;
        } finally {
            writeAddress=0;
            java.lang.ref.Reference.reachabilityFence(memory);
        }
    }

    @Override public void push(MemoryStack stack, long source, int count, VertexFormatDescription format) {
        if (writeAddress==0 || source==0 || format!=ModelVertex.FORMAT || count!=24
                || written<0 || written>COUNT-count) { written=-1; return; }
        MemoryUtil.memCopy(source,writeAddress+written*36L,count*36L);
        written+=count;
    }
}

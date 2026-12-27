package dev.sightline.mixin;

import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.sightline.QuadFilter;
import dev.sightline.Visibility;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher.CompiledChunk;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher.RenderChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = LevelRenderer.class, priority = 1100)
abstract class TerrainMixin {
    // Substitute a local empty mesh only for the layer's draw predicate. Never
    // replace the stored mesh, the sorting queue, or the graph's section list.
    @Redirect(method = "renderChunkLayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/ChunkRenderDispatcher$RenderChunk;getCompiledChunk()Lnet/minecraft/client/renderer/chunk/ChunkRenderDispatcher$CompiledChunk;"),
            require = 0, expect = 0)
    private CompiledChunk sightline$terrain(RenderChunk section) {
        CompiledChunk mesh = section.getCompiledChunk();
        return !mesh.hasNoRenderableLayers() && Visibility.hideSection(section.getOrigin())
                ? CompiledChunk.UNCOMPILED : mesh;
    }

    @Unique private VertexBuffer sightline$pending;
    @Unique private BlockPos sightline$origin;

    // For a supported layer the following bind/draw pair uses exactly this buffer.
    // If another renderer replaces either call, preserve the original draw.
    @Redirect(method = "renderChunkLayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/ChunkRenderDispatcher$RenderChunk;getBuffer(Lnet/minecraft/client/renderer/RenderType;)Lcom/mojang/blaze3d/vertex/VertexBuffer;"),
            require = 0, expect = 0)
    private VertexBuffer sightline$mark(RenderChunk section, RenderType layer) {
        VertexBuffer buffer = section.getBuffer(layer);
        sightline$pending = null;
        sightline$origin = null;
        if (Visibility.facesActive() && (layer == RenderType.solid() || layer == RenderType.cutout()
                || layer == RenderType.cutoutMipped())) {
            sightline$pending = buffer;
            sightline$origin = section.getOrigin();
        }
        return buffer;
    }

    @Redirect(method = "renderChunkLayer", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;draw()V"), require = 0, expect = 0)
    private void sightline$submit(VertexBuffer buffer) {
        BlockPos origin = buffer == sightline$pending ? sightline$origin : null;
        sightline$pending = null;
        sightline$origin = null;
        if (origin == null || !QuadFilter.draw(buffer, origin)) buffer.draw();
    }
}

package dev.sightline.mixin;

import dev.sightline.EmbeddiumFaces;
import dev.sightline.EmbeddiumSections;
import me.jellysquid.mods.sodium.client.gl.device.MultiDrawBatch;
import me.jellysquid.mods.sodium.client.gl.device.DrawCommandList;
import me.jellysquid.mods.sodium.client.gl.tessellation.GlIndexType;
import me.jellysquid.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import me.jellysquid.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import me.jellysquid.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import me.jellysquid.mods.sodium.client.render.chunk.region.RenderRegion;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import me.jellysquid.mods.sodium.client.render.viewport.CameraTransform;
import me.jellysquid.mods.sodium.client.util.iterator.ByteIterator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Iterator;

/** Optional geometry-only bridge for Embeddium's 1.20.1 command builder. */
@Pseudo
@Mixin(targets = "me.jellysquid.mods.sodium.client.render.chunk.DefaultChunkRenderer", remap = false)
abstract class EmbeddiumTerrainMixin {
    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lme/jellysquid/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;iterator(Z)Ljava/util/Iterator;"),
            require = 0, expect = 0, remap = false)
    private Iterator<ChunkRenderList> sightline$regions(ChunkRenderListIterable lists, boolean reverse) {
        return EmbeddiumSections.regions(lists.iterator(reverse));
    }

    @Redirect(method = "fillCommandBuffer", at = @At(value = "INVOKE",
            target = "Lme/jellysquid/mods/sodium/client/render/chunk/lists/ChunkRenderList;sectionsWithGeometryIterator(Z)Lme/jellysquid/mods/sodium/client/util/iterator/ByteIterator;"),
            require = 0, expect = 0, remap = false)
    private static ByteIterator sightline$filter(ChunkRenderList list, boolean reverse) {
        return EmbeddiumSections.filter(list, reverse);
    }

    @Inject(method = "fillCommandBuffer", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private static void sightline$refine(MultiDrawBatch batch, RenderRegion region,
            SectionRenderDataStorage storage, ChunkRenderList list, CameraTransform camera,
            TerrainRenderPass pass, boolean cull, CallbackInfo ci) {
        EmbeddiumFaces.refine(batch, region, storage, list, pass);
    }

    @Redirect(method = "executeDrawBatch", at = @At(value = "INVOKE",
            target = "Lme/jellysquid/mods/sodium/client/gl/device/DrawCommandList;multiDrawElementsBaseVertex(Lme/jellysquid/mods/sodium/client/gl/device/MultiDrawBatch;Lme/jellysquid/mods/sodium/client/gl/tessellation/GlIndexType;)V"),
            require = 0, expect = 0, remap = false)
    private static void sightline$draw(DrawCommandList commands, MultiDrawBatch batch, GlIndexType type) {
        EmbeddiumFaces.draw(commands, batch, type);
    }
}

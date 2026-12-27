package dev.sightline.mixin;

import dev.sightline.EmbeddiumFaces;
import me.jellysquid.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers;
import me.jellysquid.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts;
import me.jellysquid.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "me.jellysquid.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers", remap = false)
abstract class EmbeddiumMeshMixin {
    @Inject(method = "createMesh", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private void sightline$capture(TerrainRenderPass pass, CallbackInfoReturnable<BuiltSectionMeshParts> cir) {
        EmbeddiumFaces.capture(((ChunkBuildBuffers)(Object)this).getVertexType(), pass, cir.getReturnValue());
    }
}

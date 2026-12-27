package dev.sightline.mixin;

import dev.sightline.ParallelCulling;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
abstract class ColumnMutationMixin {
    // Both initial and replacement chunk packets finish here. The latter
    // can replace every block in place without firing a block update.
    @Inject(method = "onChunkLoaded", at = @At("HEAD"))
    private void sightline$received(ChunkPos pos, CallbackInfo ci) {
        ParallelCulling.dirtyColumn(pos.x, pos.z);
    }

    // Also covers a cache slot overwritten by a different chunk.
    @Inject(method = "unload", at = @At("HEAD"))
    private void sightline$evicted(LevelChunk chunk, CallbackInfo ci) {
        ChunkPos pos = chunk.getPos();
        ParallelCulling.dirtyColumn(pos.x, pos.z);
    }
}

package dev.sightline.mixin;

import dev.sightline.ParallelCulling;
import net.minecraft.client.multiplayer.ClientChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientChunkCache.class)
abstract class CacheMutationMixin {
    // A drop for a column outside the new view can bypass ClientLevel.unload.
    @Inject(method = "drop", at = @At("HEAD"))
    private void sightline$drop(int x, int z, CallbackInfo ci) {
        ParallelCulling.dirtyColumn(x, z);
    }

    // Resizing storage can discard columns without a drop notification.
    @Inject(method = "updateViewRadius", at = @At("HEAD"))
    private void sightline$resize(CallbackInfo ci) {
        ParallelCulling.clearWorld();
    }
}

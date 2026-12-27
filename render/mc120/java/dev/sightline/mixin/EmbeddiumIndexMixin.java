package dev.sightline.mixin;

import dev.sightline.EmbeddiumFaces;
import me.jellysquid.mods.sodium.client.gl.arena.GlBufferSegment;
import me.jellysquid.mods.sodium.client.gl.arena.PendingUpload;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** This callback sees the actual index payload, including index-only resorts,
 * immediately after the staging copy while the upload still owns its data. */
@Pseudo
@Mixin(targets = "me.jellysquid.mods.sodium.client.gl.arena.PendingUpload", remap = false)
abstract class EmbeddiumIndexMixin {
    @Inject(method = "setResult", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private void sightline$indices(GlBufferSegment allocation, CallbackInfo ci) {
        EmbeddiumFaces.captureOrder(allocation, ((PendingUpload)(Object)this).getDataBuffer());
    }
}

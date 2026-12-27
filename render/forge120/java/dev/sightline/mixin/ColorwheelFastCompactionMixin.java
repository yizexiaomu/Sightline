package dev.sightline.mixin;

import dev.sightline.ColorwheelDraw;
import dev.sightline.ColorwheelPacked;
import dev.engine_room.flywheel.backend.gl.buffer.GlBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.djefrey.colorwheel.instancing.ClrwlInstancedInstancer", remap = false)
abstract class ColorwheelFastCompactionMixin implements ColorwheelPacked.Source {
    @Shadow @Final private int instanceStride;
    @Shadow private GlBuffer vbo;
    @Unique private boolean sightline$uploaded;
    @Unique private ColorwheelPacked sightline$packed;

    @Override public ColorwheelPacked sightline$packed() {
        // An unavailable upload hook must leave the original segmented path in use.
        if (!sightline$uploaded || vbo == null) return null;
        if (sightline$packed == null) sightline$packed = new ColorwheelPacked(vbo, instanceStride);
        return sightline$packed;
    }

    // Both a full allocation and partial uploads reach this point. Empty updates return before it.
    @Inject(method = "updateBuffer", at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/backend/util/AtomicBitSet;clear()V"),
            require = 0, expect = 0, remap = false)
    private void sightline$sourceChanged(CallbackInfo ci) {
        sightline$uploaded = true;
        if (sightline$packed == null) return;
        if (this instanceof ColorwheelPacked.DirtySource dirty) sightline$packed.changed(dirty.sightline$changedRows());
        else sightline$packed.changed();
    }

    @Inject(method = "delete", at = @At("HEAD"), require = 0, expect = 0, remap = false)
    private void sightline$release(CallbackInfo ci) {
        if (sightline$packed != null) sightline$packed.close();
        sightline$packed = null;
        sightline$uploaded = false;
    }

    // 1.2.1 compacts instances and handles into new indices, then trims their tails. An unchanged
    // frame exits before the first List.clear. A completely emptied batch uses the base clear hook.
    @Inject(method = "parallelUpdate", at = @At(value = "INVOKE",
            target = "Ljava/util/List;clear()V", ordinal = 0), require = 0, expect = 0, remap = false)
    private void sightline$compacted(CallbackInfo ci) {
        if (this instanceof ColorwheelDraw.Batch batch) batch.sightline$invalidateLayout();
    }
}

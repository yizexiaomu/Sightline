package dev.sightline.mixin;

import dev.sightline.SrCapture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The efd1e28 presentation ring supports real frames with only finalColor.
 * beginFrame first retires the previous submission, then clears resource validity.
 * Stop before copyFrom creates any GL/VK work. The ring builds both semaphore
 * lists from valid resources, so every signal still has its matching wait.
 * Keep all frame setup, writable checks, final color and borrowed inputs intact.
 */
@Pseudo
@Mixin(targets="io.homo.superresolution.common.presentation.capture.FrameResources",remap=false)
abstract class SuperResolutionCaptureMixin {
    @Inject(method="copyHudlessColor(Lio/homo/superresolution/core/graphics/impl/texture/ITexture;)V",
            at=@At(value="INVOKE",shift=At.Shift.AFTER,
                    target="Lio/homo/superresolution/common/presentation/capture/FrameResources;requireWritable()V"),
            cancellable=true,require=0,remap=false)
    private void sightline$hudless(CallbackInfo ci) {
        if (SrCapture.omit(0)) ci.cancel();
    }

    @Inject(method="copyDepth(Lio/homo/superresolution/core/graphics/impl/texture/ITexture;)V",
            at=@At(value="INVOKE",shift=At.Shift.AFTER,
                    target="Lio/homo/superresolution/common/presentation/capture/FrameResources;requireWritable()V"),
            cancellable=true,require=0,remap=false)
    private void sightline$depth(CallbackInfo ci) {
        if (SrCapture.omit(1)) ci.cancel();
    }

    @Inject(method="copyMotionVector(Lio/homo/superresolution/core/graphics/impl/texture/ITexture;)V",
            at=@At(value="INVOKE",shift=At.Shift.AFTER,
                    target="Lio/homo/superresolution/common/presentation/capture/FrameResources;requireWritable()V"),
            cancellable=true,require=0,remap=false)
    private void sightline$motion(CallbackInfo ci) {
        if (SrCapture.omit(2)) ci.cancel();
    }
}

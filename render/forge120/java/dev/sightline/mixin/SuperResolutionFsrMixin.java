package dev.sightline.mixin;

import dev.sightline.SrCapture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets="io.homo.superresolution.thirdparty.fsr2.common.Fsr2Context",remap=false)
abstract class SuperResolutionFsrMixin {
    @Inject(method="dispatch(Lio/homo/superresolution/thirdparty/fsr2/common/Fsr2DispatchDescription;)V",
            at=@At(value="INVOKE",ordinal=2,
                    target="Lio/homo/superresolution/core/graphics/impl/command/ICommandBuffer;writeToBuffer(Lio/homo/superresolution/core/graphics/impl/buffer/IBuffer;JLio/homo/superresolution/core/graphics/impl/buffer/IBufferData;)V"),
            require=0,remap=false)
    private void sightline$beforeRcas(@Coerce Object description,CallbackInfo ci) {
        dev.sightline.FsrPaths.use();
        SrCapture.beforeRcas(this,description);
    }

    @Inject(method="dispatch(Lio/homo/superresolution/thirdparty/fsr2/common/Fsr2DispatchDescription;)V",
            at=@At("RETURN"),require=0,remap=false)
    private void sightline$afterRcas(CallbackInfo ci) { SrCapture.endRcas(); }
}

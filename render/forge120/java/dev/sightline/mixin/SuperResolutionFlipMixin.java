package dev.sightline.mixin;

import dev.sightline.SrCapture;
import java.lang.invoke.MethodHandles;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets="io.homo.superresolution.common.presentation.capture.FrameTextureResource",remap=false)
abstract class SuperResolutionFlipMixin {
    @Shadow @Final private String label;
    @Unique private boolean sightline$warmFlip;

    @Unique private boolean sightline$reuseFlip;

    // Consume the previous successful copy before any allocation or wait.
    // An exception at any point forces a full snapshot on the next attempt.
    @Inject(method="copyFrom(Lio/homo/superresolution/core/graphics/impl/texture/ITexture;Z)V",
            at=@At("HEAD"),require=0,remap=false)
    private void sightline$beginFlip(@Coerce Object texture,boolean vector,CallbackInfo ci) {
        sightline$reuseFlip=sightline$warmFlip && !vector && label!=null
                && label.startsWith("SRPresentationFinalColor-");
        sightline$warmFlip=false;
    }

    @Coerce
    @Redirect(method="copyFrom(Lio/homo/superresolution/core/graphics/impl/texture/ITexture;Z)V",
            at=@At(value="NEW",target="()Lio/homo/superresolution/core/graphics/opengl/GlState;"),
            require=0,remap=false)
    private Object sightline$flipState() throws Throwable {
        boolean reuse=sightline$reuseFlip;
        sightline$reuseFlip=false;
        return SrCapture.flipState(MethodHandles.lookup(),reuse);
    }

    @Inject(method="copyFrom(Lio/homo/superresolution/core/graphics/impl/texture/ITexture;Z)V",
            at=@At("RETURN"),require=0,remap=false)
    private void sightline$afterFlip(@Coerce Object texture,boolean vector,CallbackInfo ci) {
        sightline$warmFlip=!vector;
        sightline$reuseFlip=false;
    }

    @Inject(method="destroyOwned()V",at=@At("HEAD"),require=0,remap=false)
    private void sightline$reset(CallbackInfo ci) {
        sightline$warmFlip=false;
        sightline$reuseFlip=false;
    }
}

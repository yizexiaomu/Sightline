package dev.sightline.mixin;

import dev.sightline.ScaleBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets="io.homo.superresolution.common.minecraft.handler.RenderHandlerManager",remap=false)
abstract class SuperResolutionScaleMixin {
    @Inject(method="getScaleFactor()F",at=@At("RETURN"),cancellable=true,require=0,remap=false)
    private static void sightline$localScale(CallbackInfoReturnable<Float> result) {
        float original = result.getReturnValueF();
        float value = ScaleBridge.apply(original);
        if (value != original) result.setReturnValue(value);
    }
}

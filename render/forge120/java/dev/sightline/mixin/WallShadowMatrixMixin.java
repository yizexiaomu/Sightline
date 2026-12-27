package dev.sightline.mixin;

import dev.sightline.WallShadow;
import dev.sightline.ShadowOffset;
import net.irisshaders.iris.gl.uniform.UniformHolder;
import net.irisshaders.iris.gl.uniform.UniformUpdateFrequency;
import net.irisshaders.iris.shaderpack.properties.PackDirectives;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.MatrixUniforms", remap = false)
abstract class WallShadowMatrixMixin {
    @Inject(method = "addMatrixUniforms", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private static void sightline$offset(UniformHolder uniforms, PackDirectives directives, CallbackInfo ci) {
        uniforms.uniform3f(UniformUpdateFrequency.PER_FRAME, ShadowOffset.KEY, ShadowOffset::delta);
        ShadowOffset.registered();
    }

    // Oculus computes fresh matrices from the sun angle even when no shadow pass is invoked.
    @Inject(method = "lambda$addMatrixUniforms$0", at = @At("HEAD"), cancellable = true,
            require = 0, expect = 0, remap = false)
    private static void sightline$view(CallbackInfoReturnable<Matrix4f> cir) {
        Matrix4f saved = WallShadow.uniform(false);
        if (saved != null) cir.setReturnValue(saved);
    }

    @Inject(method = "lambda$addMatrixUniforms$1", at = @At("HEAD"), cancellable = true,
            require = 0, expect = 0, remap = false)
    private static void sightline$projection(CallbackInfoReturnable<Matrix4f> cir) {
        Matrix4f saved = WallShadow.uniform(true);
        if (saved != null) cir.setReturnValue(saved);
    }
}

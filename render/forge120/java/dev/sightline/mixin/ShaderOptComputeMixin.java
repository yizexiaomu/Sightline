package dev.sightline.mixin;

import dev.sightline.ShaderOpt;
import net.irisshaders.iris.gl.IrisRenderSystem;
import net.irisshaders.iris.gl.program.ComputeProgram;
import org.joml.Vector3i;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.gl.program.ComputeProgram", remap = false)
abstract class ShaderOptComputeMixin {
    @Unique private final dev.sightline.WallShadow.WarpBinding sightline$warp = new dev.sightline.WallShadow.WarpBinding();
    @Unique private final dev.sightline.IndirectLight.Binding sightline$light = new dev.sightline.IndirectLight.Binding();
    @Unique private final dev.sightline.ScreenPrograms.Binding sightline$atlas = new dev.sightline.ScreenPrograms.Binding();
    @Unique private final ShaderOpt.Binding sightline$pipeline = new ShaderOpt.Binding();

    @Inject(method = "use", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private void sightline$select(CallbackInfo ci) {
        sightline$pipeline.use(((ComputeProgram)(Object)this).getProgramId());
    }

    // Keep Oculus's original barriers, binding and indirect-dispatch behavior.
    @Redirect(method = "dispatch(FF)V", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/gl/IrisRenderSystem;dispatchCompute(Lorg/joml/Vector3i;)V"),
            require = 0, expect = 0, remap = false)
    private void sightline$dispatch(Vector3i groups) {
        int id = ((ComputeProgram)(Object)this).getProgramId();
        if (sightline$warp.skip(id)) return;
        if (sightline$light.skip(id, groups.x, groups.y, groups.z)) return;
        if (sightline$pipeline.skip(id, groups.x, groups.y, groups.z)) return;
        IrisRenderSystem.dispatchCompute(sightline$atlas.atlas(id,groups));
        sightline$pipeline.submitted();
    }
}

package dev.sightline.mixin;

import dev.sightline.FsrPaths;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets="io.homo.superresolution.core.graphics.opengl.shader.GlShaderProgram",remap=false)
abstract class SuperResolutionProgramMixin {
    @Shadow private int handle;
    @Inject(method="compile(Z)V",at=@At("RETURN"),require=0,remap=false)
    private void sightline$program(CallbackInfo ci) { FsrPaths.linked(this,handle); }
    @Inject(method="destroy()V",at=@At("HEAD"),require=0,remap=false)
    private void sightline$release(CallbackInfo ci) { FsrPaths.remove(handle); }
}

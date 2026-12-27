package dev.sightline.mixin;

import dev.sightline.ScreenPrograms;
import net.irisshaders.iris.gl.program.Program;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets="net.irisshaders.iris.gl.program.Program",remap=false)
abstract class ShaderOptProgramMixin {
    @Unique private final ScreenPrograms.Binding sightline$filter=new ScreenPrograms.Binding();

    @Inject(method="use()V",at=@At("RETURN"),require=0,expect=0,remap=false)
    private void sightline$lightFilter(CallbackInfo ci) {
        sightline$filter.filter(((Program)(Object)this).getProgramId());
    }
}
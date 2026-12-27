package dev.sightline.mixin;

import dev.sightline.ShaderOpt;
import dev.sightline.ShadowOffset;
import java.nio.file.Path;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.shaderpack.include.IncludeGraph", remap = false)
abstract class ShaderOptIncludeMixin {
    @Inject(method = "readFile(Ljava/nio/file/Path;)Ljava/lang/String;", at = @At("RETURN"),
            cancellable = true, require = 0, expect = 0, remap = false)
    private static void sightline$source(Path file, CallbackInfoReturnable<String> cir) {
        String source = cir.getReturnValue();
        String patched = ShaderOpt.include(file, source);
        patched = dev.sightline.IndirectLight.patch(file,patched);
        String beforeScreen = patched;
        patched = dev.sightline.ScreenPrograms.patch(file, patched);
        patched = dev.sightline.FilterKernel.patch(file,beforeScreen,patched);
        patched = ShadowOffset.patch(file, patched);
        if (source != patched) cir.setReturnValue(patched);
    }
}

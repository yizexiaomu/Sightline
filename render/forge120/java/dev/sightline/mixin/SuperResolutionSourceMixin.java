package dev.sightline.mixin;

import dev.sightline.FsrPaths;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets="io.homo.superresolution.core.graphics.impl.shader.ShaderSource",remap=false)
abstract class SuperResolutionSourceMixin {
    @Shadow @Final private String source;
    @ModifyArg(method="updateSource()V",at=@At(value="INVOKE",
            target="Lio/homo/superresolution/core/graphics/impl/shader/ShaderSource;addCustomDefines(Ljava/lang/String;Ljava/util/Map;)Ljava/lang/String;"),
            index=0,require=0,expect=0,remap=false)
    private String sightline$fsrHeader(String shader) {
        return FsrPaths.patch(getClass(),source,shader);
    }
}

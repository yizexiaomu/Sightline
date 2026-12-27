package dev.sightline.mixin;

import dev.sightline.SrCapture;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets="io.homo.superresolution.core.graphics.opengl.command.GlCommandDecoder",remap=false)
abstract class SuperResolutionUploadMixin {
    @Inject(method="writeToBuffer(Lio/homo/superresolution/core/graphics/impl/command/ICommandBuffer;Lio/homo/superresolution/core/graphics/impl/buffer/IBuffer;JJLjava/nio/ByteBuffer;)V",
            at=@At("HEAD"),cancellable=true,require=0,remap=false)
    private void sightline$unusedRcas(@Coerce Object command,@Coerce Object buffer,long offset,long size,
                                      ByteBuffer bytes,CallbackInfo ci) {
        if (SrCapture.omitRcas(command,buffer,offset,size,bytes)) ci.cancel();
    }
}

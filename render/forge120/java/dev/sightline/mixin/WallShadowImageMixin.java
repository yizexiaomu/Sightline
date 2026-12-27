package dev.sightline.mixin;

import dev.sightline.WallShadow;
import net.irisshaders.iris.gl.texture.InternalTextureFormat;
import net.irisshaders.iris.gl.texture.PixelFormat;
import net.irisshaders.iris.gl.texture.PixelType;
import net.irisshaders.iris.gl.texture.TextureType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.gl.image.GlImage", remap = false)
abstract class WallShadowImageMixin implements WallShadow.Dimensions {
    @Unique private int sightline$width;
    @Unique private int sightline$height;
    @Unique private int sightline$depth;
    @Unique private int sightline$alias;

    // Capture fixed-size allocations from the constructor, without querying the GPU.
    @Inject(method = "<init>", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private void sightline$dimensions(String name, String samplerName, TextureType target,
            PixelFormat format, InternalTextureFormat internalFormat, PixelType type,
            boolean clear, int width, int height, int depth, CallbackInfo ci) {
        sightline$width = width;
        sightline$height = height;
        sightline$depth = depth;
    }

    // Both Oculus 1.8.0 samplers and images resolve a GlImage::getId
    // supplier at use(). Leave GlResource.getGlId and destruction untouched.
    @Inject(method = "getId()I", at = @At("HEAD"), cancellable = true, require = 0, expect = 0, remap = false)
    private void sightline$aliasId(CallbackInfoReturnable<Integer> cir) {
        if (sightline$alias != 0) cir.setReturnValue(sightline$alias);
    }

    @Override public int sightline$depth() { return sightline$depth; }
    @Override public void sightline$alias(int id) { sightline$alias = id; }
    @Override public int sightline$width() { return sightline$width; }
    @Override public int sightline$height() { return sightline$height; }
}

package dev.sightline.mixin;

import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * In the pinned efd1e28 build, the second parameter call initializes MAG_FILTER
 * using a minification-only mipmap enum. This happens at startup and on each
 * resize of the FSR2 mip chain. Keep the requested base filter, never the LOD.
 */
@Pseudo
@Mixin(targets="io.homo.superresolution.core.graphics.opengl.texture.GlTexture2D",remap=false)
abstract class SuperResolutionFilterMixin {
    @ModifyArg(method="configureTextureParameters()V", index=2, require=0, remap=false,
            at=@At(value="INVOKE", ordinal=1,
                    target="Lio/homo/superresolution/core/graphics/opengl/dsa/IGlDirectStateAccess;textureParameteri(III)V"))
    private int sightline$validMagnification(int texture, int pname, int parameter) {
        if (pname!=GL11.GL_TEXTURE_MAG_FILTER) return parameter;
        return switch (parameter) {
            case GL11.GL_LINEAR_MIPMAP_NEAREST, GL11.GL_LINEAR_MIPMAP_LINEAR -> GL11.GL_LINEAR;
            case GL11.GL_NEAREST_MIPMAP_NEAREST, GL11.GL_NEAREST_MIPMAP_LINEAR -> GL11.GL_NEAREST;
            default -> parameter;
        };
    }
}

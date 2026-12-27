package dev.sightline.mixin;

import dev.sightline.GpuOcclusion;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = LevelRenderer.class, priority = 1350, remap = false)
abstract class GpuDepthMixin {
    @Inject(method = "m_109599_", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/client/renderer/LevelRenderer;m_172993_(Lnet/minecraft/client/renderer/RenderType;Lcom/mojang/blaze3d/vertex/PoseStack;DDDLorg/joml/Matrix4f;)V",
            shift = At.Shift.AFTER), require = 0, expect = 0, remap = false)
    private void sightline$solidDepth(CallbackInfo ci) { GpuOcclusion.capture(); }

    // LevelRenderer is reused across disconnects and dimension changes.
    @Inject(method = {"close","m_109701_(Lnet/minecraft/client/multiplayer/ClientLevel;)V"},
            at = @At("HEAD"), require = 0, expect = 0, remap = false)
    private void sightline$releaseDepth(CallbackInfo ci) { GpuOcclusion.close(); }
}

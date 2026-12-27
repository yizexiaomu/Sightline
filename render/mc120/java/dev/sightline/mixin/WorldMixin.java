package dev.sightline.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.sightline.Visibility;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = LevelRenderer.class, priority = 1300)
abstract class WorldMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void sightline$begin(PoseStack pose, float delta, long finishTime, boolean outline, Camera camera,
                                 GameRenderer renderer, LightTexture lights, Matrix4f projection, CallbackInfo ci) {
        Visibility.begin(camera, renderer, pose.last().pose(), projection);
    }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void sightline$end(CallbackInfo ci) { Visibility.end(); }
}

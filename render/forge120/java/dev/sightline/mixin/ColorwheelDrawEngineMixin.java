package dev.sightline.mixin;

import dev.djefrey.colorwheel.engine.ShadowRenderContext;
import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.sightline.ColorwheelDraw;
import net.minecraft.core.Vec3i;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.djefrey.colorwheel.engine.ClrwlEngine", remap = false)
abstract class ColorwheelDrawEngineMixin {
    @Shadow public abstract Vec3i renderOrigin();

    @Inject(method = "render", at = @At("HEAD"), require = 0, expect = 0, remap = false)
    private void sightline$begin(RenderContext context, CallbackInfo ci) {
        // The normal translucent pass can run after ClrwlEngine.render returns.
        ColorwheelDraw.begin(renderOrigin(), context.camera().getPosition(), context instanceof ShadowRenderContext);
    }
}

package dev.sightline.mixin;

import dev.sightline.Visibility;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderDispatcher.class)
abstract class EntityMixin {
    @Inject(method = "shouldRender", at = @At("RETURN"), cancellable = true)
    private void sightline$entity(Entity entity, Frustum frustum, double x, double y, double z,
                                  CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && Visibility.hideEntity(entity)) cir.setReturnValue(false);
    }
}

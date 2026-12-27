package dev.sightline.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.impl.visualization.VisualizationManagerImpl;
import dev.sightline.FlywheelTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.engine_room.flywheel.impl.visualization.VisualizationManagerImpl", remap = false)
abstract class FlywheelFrameMixin {
    @Unique private FlywheelTracker sightline$blocks;

    // Flywheel joins worker jobs, invalidates visuals and deletes the engine
    // first. Never call setVisible on an instance which is being destroyed.
    @Inject(method="delete",at=@At("RETURN"),remap=false,require=0)
    private void sightline$detach(CallbackInfo ci) {
        if (sightline$blocks!=null) sightline$blocks.discard();
        sightline$blocks=null;
    }

    // After the tick plan has joined and before any frame jobs or GPU uploads.
    @Inject(method = "beginFrame", at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/impl/task/Flag;lower()V", remap = false),
            remap = false, require = 0)
    private void sightline$beforeFrame(RenderContext context, CallbackInfo ci) {
        if (!RenderSystem.isOnRenderThread()) return;
        if (sightline$blocks == null) sightline$blocks = new FlywheelTracker();
        sightline$blocks.update((VisualizationManagerImpl) (Object) this, context);
    }
}

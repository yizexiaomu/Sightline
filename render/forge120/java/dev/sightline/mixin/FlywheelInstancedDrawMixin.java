package dev.sightline.mixin;

import dev.engine_room.flywheel.backend.engine.GroupKey;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedInstancer;
import dev.sightline.FlywheelContraptions;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.engine_room.flywheel.backend.engine.instancing.InstancedDraw", remap = false)
abstract class FlywheelInstancedDrawMixin {
    @Shadow @Final public GroupKey<?> groupKey;
    @Shadow @Final private InstancedInstancer<?> instancer;

    // Leave renderOne() (crumbling/overlay pass) alone.
    @Inject(method = "render", at = @At("HEAD"), cancellable = true,
            require = 0, expect = 0, remap = false)
    private void sightline$structure(CallbackInfo ci) {
        if (FlywheelContraptions.hidden(groupKey.environment(), instancer)) ci.cancel();
    }
}

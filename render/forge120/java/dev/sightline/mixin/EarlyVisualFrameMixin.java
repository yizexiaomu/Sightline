package dev.sightline.mixin;

import dev.sightline.EarlyVisuals;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Only Create 6.0.8 poses that can be evaluated from the current state on the
 * first visible frame. Never intercept ticks, light updates, rebuilds, instance
 * recyclers, model switches, visibility ownership changes or embedded actors.
 */
@Pseudo
@Mixin(targets = {
        "com.simibubi.create.content.contraptions.actors.psi.PSIVisual",
        "com.simibubi.create.content.contraptions.bearing.BearingVisual",
        "com.simibubi.create.content.contraptions.chassis.StickerVisual",
        "com.simibubi.create.content.equipment.toolbox.ToolBoxVisual",
        "com.simibubi.create.content.kinetics.crank.HandCrankVisual",
        "com.simibubi.create.content.kinetics.crank.ValveHandleVisual",
        "com.simibubi.create.content.kinetics.deployer.DeployerVisual",
        "com.simibubi.create.content.kinetics.flywheel.FlywheelVisual",
        "com.simibubi.create.content.kinetics.mechanicalArm.ArmVisual",
        "com.simibubi.create.content.kinetics.mixer.MixerVisual",
        "com.simibubi.create.content.kinetics.press.PressVisual",
        "com.simibubi.create.content.logistics.depot.EjectorVisual",
        "com.simibubi.create.content.logistics.funnel.FunnelVisual",
        "com.simibubi.create.content.logistics.tunnel.BeltTunnelVisual",
        "com.simibubi.create.content.schematics.cannon.SchematicannonVisual"
}, remap = false)
abstract class EarlyVisualFrameMixin implements EarlyVisuals.Participant {
    @Unique private final Object sightline$poseId = new Object();

    @Override public Object sightline$poseToken() {
        return sightline$poseId;
    }

    @Inject(method = "beginFrame(Ldev/engine_room/flywheel/api/visual/DynamicVisual$Context;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0, expect = 0)
    private void sightline$skipDistantPose(CallbackInfo ci) {
        if (EarlyVisuals.skip(sightline$poseId)) ci.cancel();
    }
}

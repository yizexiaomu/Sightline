package dev.sightline.mixin;

import dev.sightline.FlywheelTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets="dev.engine_room.flywheel.impl.visualization.storage.Storage",remap=false)
abstract class FlywheelStorageRevisionMixin {
    @Inject(method={"add","remove","update","invalidate","recreateAll"},at=@At("HEAD"),require=0,remap=false)
    private void sightline$change(CallbackInfo ci) {
        // Entity and effect storage cannot own Colorwheel world-block rows.
        if ((Object)this instanceof dev.engine_room.flywheel.impl.visualization.storage.BlockEntityStorage)
            FlywheelTracker.invalidate();
    }
}

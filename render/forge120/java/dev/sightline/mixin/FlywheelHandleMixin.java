package dev.sightline.mixin;

import dev.engine_room.flywheel.backend.engine.InstanceHandleImpl;
import dev.sightline.FlywheelOwnership;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.engine_room.flywheel.backend.engine.InstanceHandleImpl", remap = false)
abstract class FlywheelHandleMixin implements FlywheelOwnership {
    @Unique private volatile boolean sightline$owned;

    @Override public boolean sightline$owned() { return sightline$owned; }

    @Override public boolean sightline$hide() {
        InstanceHandleImpl<?> self = (InstanceHandleImpl<?>) (Object) this;
        // isVisible() in Flywheel 1.0.5 does not recognize indirect instance pages.
        // A pre-existing Hidden belongs to the visual and must never be revealed here.
        if (self.state instanceof InstanceHandleImpl.Hidden<?>) return sightline$owned;
        sightline$owned = false;
        if (self.index < 0 || self.state == null || self.state instanceof InstanceHandleImpl.Deleted<?>) return false;
        self.setVisible(false);
        return sightline$owned = self.state instanceof InstanceHandleImpl.Hidden<?>;
    }

    @Override public void sightline$restore() {
        if (!sightline$owned) return;
        sightline$owned = false;
        InstanceHandleImpl<?> self = (InstanceHandleImpl<?>) (Object) this;
        if (self.state instanceof InstanceHandleImpl.Hidden<?>) self.setVisible(true);
    }

    // Visual updates may run on Flywheel workers. These callbacks only record
    // ownership. They never inspect the camera, world, or render-thread tracker.
    @Inject(method = "setVisible(Z)V", at = @At("HEAD"), remap = false, cancellable = true, require = 0)
    private void sightline$ownerVisibility(boolean visible, CallbackInfo ci) {
        if (!sightline$owned) return;
        if (visible) ci.cancel();
        else sightline$owned = false;
    }

    @Inject(method = "setDeleted()V", at = @At("HEAD"), remap = false, require = 0)
    private void sightline$ownerDeleted(CallbackInfo ci) {
        sightline$owned = false;
    }
}

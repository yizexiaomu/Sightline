package dev.sightline.mixin;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.backend.util.AtomicBitSet;
import dev.sightline.ColorwheelDraw;
import dev.sightline.FlywheelTracker;
import dev.sightline.ColorwheelPacked;
import java.util.ArrayList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.djefrey.colorwheel.engine.ClrwlBaseInstancer", remap = false)
abstract class ColorwheelDrawInstancesMixin implements ColorwheelDraw.Batch, ColorwheelPacked.DirtySource {
    @Shadow @Final protected ArrayList<? extends Instance> instances;
    @Shadow @Final protected AtomicBitSet changed;
    @Unique private volatile ColorwheelDraw.Ranges sightline$drawRanges;

    @Override public AtomicBitSet sightline$changedRows() { return changed; }

    @Override public ColorwheelDraw.Ranges sightline$ranges() {
        ColorwheelDraw.Ranges ranges = sightline$drawRanges;
        if (ranges == null) sightline$drawRanges = ranges = new ColorwheelDraw.Ranges(instances);
        return ranges;
    }

    @Override public void sightline$invalidateLayout() {
        FlywheelTracker.membershipChanged();
        ColorwheelDraw.Ranges ranges = sightline$drawRanges;
        if (ranges != null) ranges.invalidate();
    }

    // Creation, reveal and transfer all go through addLocked. Deletion, hiding and the source
    // of a transfer go through notifyRemoval. Same-size replace operations must invalidate too.
    @Inject(method = {"addLocked", "notifyRemoval", "clear"}, at = @At("RETURN"),
            require = 0, expect = 0, remap = false)
    private void sightline$membershipChanged(CallbackInfo ci) {
        sightline$invalidateLayout();
    }
}

package dev.sightline.mixin;

import dev.sightline.ColorwheelDraw;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

@Pseudo
@Mixin(targets = {"com.simibubi.create.content.kinetics.base.RotatingInstance",
        "com.simibubi.create.content.processing.burner.ScrollInstance"}, remap = false)
abstract class ColorwheelDrawPositionMixin implements ColorwheelDraw.Positioned {
    @Shadow(remap = false) public float x;
    @Shadow(remap = false) public float y;
    @Shadow(remap = false) public float z;
    @Override public float sightline$x() { return x; }
    @Override public float sightline$y() { return y; }
    @Override public float sightline$z() { return z; }
}

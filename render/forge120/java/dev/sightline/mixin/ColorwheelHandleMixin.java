package dev.sightline.mixin;

import dev.sightline.FlywheelOwners;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

@Pseudo
@Mixin(targets = "dev.djefrey.colorwheel.engine.ClrwlInstanceHandle", remap = false)
abstract class ColorwheelHandleMixin implements FlywheelOwners.Handle {
    @Unique private FlywheelOwners.Owner sightline$owner;
    @Override public void sightline$bindOwner(FlywheelOwners.Owner value) { sightline$owner=value; }
    @Override public FlywheelOwners.Owner sightline$owner() { return sightline$owner; }
    @Unique private long sightline$hiddenEpoch = Long.MIN_VALUE;
    @Override public void sightline$mark(long epoch) { sightline$hiddenEpoch = epoch; }
    @Override public boolean sightline$marked(long epoch) { return sightline$hiddenEpoch == epoch; }
}

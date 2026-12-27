package dev.sightline.mixin;

import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

@Pseudo
@Mixin(targets = "dev.engine_room.flywheel.impl.visualization.storage.Storage", remap = false)
public interface FlywheelStorageAccess {
    @Accessor(value = "visuals", remap = false)
    Map<?, ?> sightline$visuals();
}

package dev.sightline.mixin;

import dev.sightline.ColorwheelDraw;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

@Pseudo
@Mixin(targets = "dev.djefrey.colorwheel.engine.embed.EmbeddedEnvironment", remap = false)
abstract class ColorwheelDrawEmbeddingAccess implements ColorwheelDraw.Embedded {
    @Shadow @Final private Matrix4f poseComposed;
    @Override public Matrix4f sightline$pose() { return poseComposed; }
}

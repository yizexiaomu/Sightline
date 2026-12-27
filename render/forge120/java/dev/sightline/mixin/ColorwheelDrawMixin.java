package dev.sightline.mixin;

import dev.djefrey.colorwheel.engine.ClrwlMeshPool;
import dev.djefrey.colorwheel.instancing.ClrwlInstancedInstancer;
import dev.engine_room.flywheel.backend.gl.TextureBuffer;
import dev.sightline.ColorwheelDraw;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Pseudo
@Mixin(targets = "dev.djefrey.colorwheel.instancing.ClrwlInstancedDraw", remap = false)
abstract class ColorwheelDrawMixin implements ColorwheelDraw.Entry {
    @Shadow @Final private ClrwlInstancedInstancer<?> instancer;

    @Override public ClrwlInstancedInstancer<?> sightline$instancer() { return instancer; }

    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Ldev/djefrey/colorwheel/engine/ClrwlMeshPool$PooledMesh;draw(I)V"),
            require = 0, expect = 0, remap = false)
    private void sightline$draw(ClrwlMeshPool.PooledMesh mesh, int count, TextureBuffer texture) {
        ColorwheelDraw.draw(mesh, count, instancer, texture);
    }
}

package dev.sightline.mixin;

import dev.engine_room.flywheel.backend.gl.shader.GlProgram;
import dev.sightline.FlywheelGpu;
import dev.sightline.Visibility;
import org.lwjgl.opengl.GL20;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Pseudo
@Mixin(targets = "dev.engine_room.flywheel.backend.engine.indirect.IndirectCullingGroup", remap = false)
abstract class FlywheelGpuDispatchMixin {
    @Redirect(method = "dispatchCull", at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/backend/gl/shader/GlProgram;bind()V"),
            require = 0, expect = 0, remap = false)
    private void sightline$indirectDistance(GlProgram program) {
        program.bind();
        int location = program.getUniformLocation(FlywheelGpu.UNIFORM);
        if (location < 0) return;
        // GL uniforms persist across frames. Explicitly upload zero on disabled or special passes.
        int distance = Visibility.gpuDistance();
        GL20.glUniform1f(location, distance);
        int plane = program.getUniformLocation(FlywheelGpu.WALL);
        if (plane >= 0) {
            int axis = Visibility.gpuWallAxis();
            GL20.glUniform2i(plane, axis, axis == 0 ? 0 : Visibility.gpuWallBack());
            if (axis != 0) FlywheelGpu.wallBound();
        }
        FlywheelGpu.dispatched(distance);
    }
}

package dev.sightline.mixin;

import dev.engine_room.flywheel.backend.gl.GlCompat;
import dev.sightline.FlywheelGpu;
import org.lwjgl.opengl.GL20;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Pseudo
@Mixin(targets = "dev.engine_room.flywheel.backend.compile.core.Compilation", remap = false)
abstract class FlywheelGpuSourceMixin {
    @Redirect(method = "compile", at = @At(value = "INVOKE",
            target = "Ldev/engine_room/flywheel/backend/gl/GlCompat;safeShaderSource(ILjava/lang/CharSequence;)V"),
            require = 0, expect = 0, remap = false)
    private void sightline$indirectSource(int shader, CharSequence source) {
        String original = source.toString();
        String patched = FlywheelGpu.patch(original);
        if (patched != original) {
            // Keep validation and fallback in one optional hook. Flywheel still owns final compilation.
            try {
                GlCompat.safeShaderSource(shader, patched);
                GL20.glCompileShader(shader);
                if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) != 0) {
                    FlywheelGpu.compiled(true);
                    return;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Restore the original source below, including on unsupported driver paths.
            }
            FlywheelGpu.compiled(false);
        }
        GlCompat.safeShaderSource(shader, source);
    }
}

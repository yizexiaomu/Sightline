package dev.sightline.mixin;

import dev.sightline.WallShadow;
import java.util.Set;
import net.irisshaders.iris.gl.buffer.ShaderStorageBufferHolder;
import net.irisshaders.iris.gl.image.GlImage;
import net.irisshaders.iris.gl.program.ComputeProgram;
import net.irisshaders.iris.mixin.LevelRendererAccessor;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.shadows.ShadowRenderTargets;
import net.irisshaders.iris.shadows.ShadowRenderer;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.IrisRenderingPipeline", remap = false)
abstract class WallShadowPipelineMixin {
    @Shadow private ShadowRenderTargets shadowRenderTargets;
    @Shadow @Final private ShadowRenderer shadowRenderer;
    @Shadow @Final private Set<GlImage> customImages;
    @Shadow @Final private ComputeProgram[] shadowComputes;
    @Shadow private ShaderStorageBufferHolder shaderStorageBufferHolder;
    @Unique private WallShadow sightline$shadow;

    // Oculus 1.8.0: GETFIELD at bytecode 79 is the guard around the entire shadow clear block.
    // Return null to this guard only. The real field, normal clear passes and setup remain intact.
    @Redirect(method = "beginLevelRendering", at = @At(value = "FIELD", ordinal = 0,
            target = "Lnet/irisshaders/iris/pipeline/IrisRenderingPipeline;shadowRenderTargets:Lnet/irisshaders/iris/shadows/ShadowRenderTargets;"),
            require = 0, expect = 0, remap = false)
    private ShadowRenderTargets sightline$guardClear(IrisRenderingPipeline pipeline) {
        if (sightline$shadow == null) sightline$shadow = new WallShadow();
        return sightline$shadow.begin(shadowRenderTargets, shadowRenderer, customImages, shadowComputes,
                shaderStorageBufferHolder != null) ? null : shadowRenderTargets;
    }

    // Leave prepareRenderer.renderAll() and all downstream pipeline operations in place.
    @Redirect(method = "renderShadows", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/shadows/ShadowRenderer;renderShadows(Lnet/irisshaders/iris/mixin/LevelRendererAccessor;Lnet/minecraft/client/Camera;)V"),
            require = 0, expect = 0, remap = false)
    private void sightline$guardDraw(ShadowRenderer renderer, LevelRendererAccessor level, Camera camera) {
        WallShadow cache = sightline$shadow;
        if (cache != null && cache.skipDraw()) return;
        long start = System.nanoTime();
        renderer.renderShadows(level, camera);
        if (cache != null) cache.rendered(System.nanoTime() - start);
    }

    @Inject(method = "beginHand", at = @At("HEAD"), require = 0, expect = 0, remap = false)
    private void sightline$beforeHand(CallbackInfo ci) { dev.sightline.GpuOcclusion.beforeHand(); }

    @Inject(method = "finalizeLevelRendering", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private void sightline$finish(CallbackInfo ci) {
        if (sightline$shadow != null) sightline$shadow.finish();
    }

    @Inject(method = "destroy", at = @At("HEAD"), require = 0, expect = 0, remap = false)
    private void sightline$release(CallbackInfo ci) {
        if (sightline$shadow != null) sightline$shadow.destroy();
        sightline$shadow = null;
    }
}

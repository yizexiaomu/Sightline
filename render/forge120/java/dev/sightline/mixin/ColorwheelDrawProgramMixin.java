package dev.sightline.mixin;

import dev.sightline.ColorwheelDraw;
import dev.sightline.GpuRowIndex;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.djefrey.colorwheel.compile.ClrwlProgram", remap = false)
abstract class ColorwheelDrawProgramMixin {
    @Shadow @Final public int baseInstanceUniform;
    @Shadow @Final private int handle;
    @Unique private boolean sightline$verified;
    @Unique private GpuRowIndex.Link sightline$link;

    // The first GlShader created by Colorwheel 1.2.1 is always the vertex stage.
    @ModifyArg(method="<init>",at=@At(value="INVOKE",ordinal=0,
            target="Lnet/irisshaders/iris/gl/shader/GlShader;<init>(Lnet/irisshaders/iris/gl/shader/ShaderType;Ljava/lang/String;Ljava/lang/String;)V",
            remap=false),index=2,require=0,expect=0,remap=false)
    private String sightline$vertexSource(String source) {
        return GpuRowIndex.ENABLED ? GpuRowIndex.patch(source) : source;
    }

    @Inject(method = "bind", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private void sightline$bind(CallbackInfo ci) {
        ColorwheelDraw.program(baseInstanceUniform);
        if (!GpuRowIndex.ENABLED) return;
        if (!sightline$verified) {
            sightline$verified=true;
            sightline$link=GpuRowIndex.verify(handle,baseInstanceUniform);
        }
        GpuRowIndex.bind(sightline$link);
    }

    @Inject(method = "unbind", at = @At("HEAD"), require = 0, expect = 0, remap = false)
    private void sightline$unbind(CallbackInfo ci) {
        ColorwheelDraw.program(-1);
        if (GpuRowIndex.ENABLED) GpuRowIndex.bind(null);
    }

    @Inject(method="free",at=@At("HEAD"),require=0,expect=0,remap=false)
    private void sightline$releaseRows(CallbackInfo ci) {
        if (GpuRowIndex.ENABLED) GpuRowIndex.release(sightline$link);
        sightline$link=null;
    }
}

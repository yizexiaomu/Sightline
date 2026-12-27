package dev.sightline.mixin;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.BufferBuilder.RenderedBuffer;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.sightline.FaceSource;
import dev.sightline.QuadFilter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VertexBuffer.class)
abstract class BufferMixin implements FaceSource {
    @Unique private int[] sightline$faces;

    @Inject(method = "upload", at = @At("HEAD"), require = 0, expect = 0)
    private void sightline$capture(RenderedBuffer mesh, CallbackInfo ci) {
        sightline$faces = null;
        var state = mesh.drawState();
        if (state.format() != DefaultVertexFormat.BLOCK || state.mode() != VertexFormat.Mode.QUADS
                || state.indexOnly() || !state.sequentialIndex()) return;
        dev.sightline.GpuOcclusion.invalidate();
        sightline$faces = QuadFilter.capture(mesh.vertexBuffer(), state.format().getVertexSize(),
                state.vertexCount(), state.indexCount());
    }

    @Inject(method = "close", at = @At("HEAD"), require = 0, expect = 0)
    private void sightline$clear(CallbackInfo ci) { sightline$faces = null; }

    @Override public int[] sightline$boxes() { return sightline$faces; }
    @Override @Invoker("getIndexType") public abstract VertexFormat.IndexType sightline$indexType();
}

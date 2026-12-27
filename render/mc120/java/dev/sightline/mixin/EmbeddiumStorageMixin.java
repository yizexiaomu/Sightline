package dev.sightline.mixin;

import dev.sightline.EmbeddiumFaces;
import dev.sightline.GpuOcclusion;
import me.jellysquid.mods.sodium.client.gl.arena.GlBufferSegment;
import me.jellysquid.mods.sodium.client.gl.util.VertexRange;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Same lifetime as the renderer's own per-pass region allocations. */
@Pseudo
@Mixin(targets = "me.jellysquid.mods.sodium.client.render.chunk.data.SectionRenderDataStorage", remap = false)
abstract class EmbeddiumStorageMixin implements EmbeddiumFaces.Source {
    @Unique private final EmbeddiumFaces.Slice[][] sightline$faces = new EmbeddiumFaces.Slice[256][];

    @Override public EmbeddiumFaces.Slice[] sightline$slices(int section) {
        return section >= 0 && section < sightline$faces.length ? sightline$faces[section] : null;
    }

    @Inject(method = "setMeshes", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private void sightline$attach(int section, GlBufferSegment vertices, GlBufferSegment indices,
            VertexRange[] ranges, CallbackInfo ci) {
        GpuOcclusion.invalidate();
        if (section >= 0 && section < sightline$faces.length)
            sightline$faces[section] = EmbeddiumFaces.attach(section, vertices, indices, ranges);
    }

    @Inject(method = "removeMeshes", at = @At("HEAD"), require = 0, expect = 0, remap = false)
    private void sightline$detach(int section, CallbackInfo ci) {
        GpuOcclusion.invalidate();
        if (section >= 0 && section < sightline$faces.length) sightline$faces[section] = null;
    }

    @Inject(method = "removeIndexBuffer", at = @At("HEAD"), require = 0, expect = 0, remap = false)
    private void sightline$forgetOrder(int section, CallbackInfo ci) {
        EmbeddiumFaces.reorder(sightline$slices(section), null);
    }

    @Inject(method = "replaceIndexBuffer", at = @At("RETURN"), require = 0, expect = 0, remap = false)
    private void sightline$resort(int section, GlBufferSegment indices, CallbackInfo ci) {
        EmbeddiumFaces.reorder(sightline$slices(section), indices);
    }
}

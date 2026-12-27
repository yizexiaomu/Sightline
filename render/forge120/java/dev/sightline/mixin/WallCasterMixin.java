package dev.sightline.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.sightline.WallCaster;
import java.util.Iterator;
import java.util.List;
import net.irisshaders.iris.shadows.ShadowRenderer;
import net.irisshaders.iris.shadows.ShadowRenderingState;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Pseudo
@Mixin(targets="net.irisshaders.iris.shadows.ShadowRenderer",remap=false)
abstract class WallCasterMixin {
    // The callback may be Oculus' default renderer or Embeddium's replacement. It is
    // the only scope in which the light projection may filter the section arrays.
    @Redirect(method="renderShadows",at=@At(value="INVOKE",
            target="Lnet/irisshaders/iris/shadows/ShadowRenderingState;renderBlockEntities(Lnet/irisshaders/iris/shadows/ShadowRenderer;Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/Camera;DDDFZZ)I"),
            require=0,expect=0,remap=false)
    private int sightline$casters(ShadowRenderer renderer, MultiBufferSource.BufferSource buffers,
                                  PoseStack poses, Camera camera, double x, double y, double z,
                                  float partialTick, boolean limit, boolean lightsOnly) {
        WallCaster.begin();
        try {
            return ShadowRenderingState.renderBlockEntities(renderer,buffers,poses,camera,x,y,z,
                    partialTick,limit,lightsOnly);
        } finally {
            WallCaster.end();
        }
    }

    @Redirect(method="renderBlockEntities",at=@At(value="INVOKE",ordinal=0,
            target="Ljava/util/List;iterator()Ljava/util/Iterator;"),require=0,expect=0,remap=false)
    private Iterator<BlockEntity> sightline$casterList(List<BlockEntity> original) {
        return WallCaster.iterator(original);
    }
}

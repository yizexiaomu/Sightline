package dev.sightline.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.sightline.ChestFast;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=ChestRenderer.class,remap=false)
abstract class ChestFastMixin {
    @Unique private final ChestFast sightline$chests=new ChestFast();

    @Inject(method="m_6922_",at=@At("HEAD"),require=0,expect=0,remap=false)
    private void sightline$single(BlockEntity be,float delta,PoseStack pose,MultiBufferSource buffers,
                                  int light,int overlay,CallbackInfo ci) {
        if (((Object)this).getClass()==ChestRenderer.class) sightline$chests.begin(be);
    }

    @Inject(method="m_112369_",at=@At("HEAD"),cancellable=true,require=0,expect=0,remap=false)
    private void sightline$staticModel(PoseStack pose,VertexConsumer target,ModelPart lid,ModelPart lock,
                                       ModelPart bottom,float openness,int light,int overlay,CallbackInfo ci) {
        if (sightline$chests.draw(pose,target,lid,lock,bottom,openness,light,overlay)) ci.cancel();
    }
}

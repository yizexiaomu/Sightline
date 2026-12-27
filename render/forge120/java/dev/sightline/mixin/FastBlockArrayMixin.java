package dev.sightline.mixin;

import dev.sightline.FastBlockArrays;
import me.jellysquid.mods.sodium.client.render.chunk.RenderSection;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Local render loop and explicit global distance limit. Leave mod queries and shadow lists alone. */
@Pseudo
@Mixin(targets="me.jellysquid.mods.sodium.client.render.SodiumWorldRenderer",remap=false)
abstract class FastBlockArrayMixin {
    @Redirect(method="renderBlockEntities(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/RenderBuffers;Lit/unimi/dsi/fastutil/longs/Long2ObjectMap;FLnet/minecraft/client/renderer/MultiBufferSource$BufferSource;DDDLnet/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher;)V",at=@At(value="INVOKE",
        target="Lme/jellysquid/mods/sodium/client/render/chunk/RenderSection;getCulledBlockEntities()[Lnet/minecraft/world/level/block/entity/BlockEntity;"),
        require=0,expect=0,remap=false)
    private BlockEntity[] sightline$earlyList(RenderSection section) {
        return FastBlockArrays.filter(section.getCulledBlockEntities(),false);
    }
    @Redirect(method="renderGlobalBlockEntities",at=@At(value="INVOKE",
        target="Lme/jellysquid/mods/sodium/client/render/chunk/RenderSection;getGlobalBlockEntities()[Lnet/minecraft/world/level/block/entity/BlockEntity;"),
        require=0,expect=0,remap=false)
    private BlockEntity[] sightline$limitedGlobal(RenderSection section) {
        return FastBlockArrays.filter(section.getGlobalBlockEntities(),true);
    }
}

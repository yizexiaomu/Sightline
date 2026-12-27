package dev.sightline.mixin;

import dev.sightline.ParallelCulling;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
abstract class ChunkMutationMixin {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void sightline$changed(BlockPos pos, BlockState next, boolean moving,
                                    CallbackInfoReturnable<BlockState> ci) {
        // LevelChunk is also used by the integrated server. Its changes belong
        // to the server thread and must not touch the client's snapshot cache.
        if (((LevelChunk)(Object)this).getLevel() instanceof ClientLevel) {
            ParallelCulling.dirty(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
        }
    }
}

package physicsbruhh.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import physicsbruhh.WaterDrain;

/** Invalidate cached paths even when a player dams a remote part of the ocean. */
@Mixin(LevelChunk.class)
abstract class DrainChangeMixin {
    @Inject(method="setBlockState",at=@At("RETURN"))
    private void physicsbruhh$changed(BlockPos pos,BlockState next,int flags,CallbackInfoReturnable<BlockState> result) {
        var old=result.getReturnValue();
        if (old==null || old==next || !(old.is(Blocks.WATER) || next.is(Blocks.WATER) || old.isAir()!=next.isAir())) return;
        if (((LevelChunk)(Object)this).getLevel() instanceof ServerLevel level && level.getServer().isSameThread())
            WaterDrain.changed(level,pos,old,next);
    }
}

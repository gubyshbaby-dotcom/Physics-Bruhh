package physicsbruhh.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import physicsbruhh.LavaFlow;

/** Defer until the end of the placement tick so water reactions and bulk fills
 * have finished before deciding whether a new source has room to pour. */
@Mixin(LiquidBlock.class)
public abstract class LavaPlacementMixin {
    @Inject(method="onPlace", at=@At("TAIL"))
    private void physicsbruhh$pour(BlockState state, Level level, BlockPos pos, BlockState old,
                                   boolean moved, CallbackInfo info) {
        if (level instanceof ServerLevel server && !moved && old.getFluidState().isEmpty())
            LavaFlow.placed(server, pos, state);
    }
}

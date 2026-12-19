package physicsbruhh.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.WaterFluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import physicsbruhh.WaterDrain;

@Mixin(FlowingFluid.class)
abstract class DrainMixin {
    @Inject(method="tick",at=@At("HEAD"),cancellable=true)
    private void physicsbruhh$finite(ServerLevel level, BlockPos p, BlockState state,
                                    FluidState fluid, CallbackInfo info) {
        if (state.getBlock() instanceof physicsbruhh.BasinWater) info.cancel();
    }

    @Inject(method="spreadTo",at=@At("HEAD"),cancellable=true)
    private void physicsbruhh$drain(LevelAccessor access, BlockPos p, BlockState state,
                                      Direction dir, FluidState target, CallbackInfo info) {
        if ((Object)this instanceof WaterFluid && access instanceof ServerLevel level && (state.getBlock() instanceof physicsbruhh.BasinWater
                || state.isAir() && WaterDrain.open(level,p,dir))) info.cancel();
    }
}

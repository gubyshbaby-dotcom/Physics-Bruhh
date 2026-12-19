package physicsbruhh;

import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BucketPickup;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import physicsbruhh.sim.NativeBasin;

/** Saved finite water. The FluidState is for swimming, buckets and mod
 * compatibility. Only the finite-volume solver changes the amount. */
public final class BasinWater extends Block implements BucketPickup, LiquidBlockContainer {
    public static final int FULL=NativeBasin.FULL;
    public static final IntegerProperty AMOUNT=IntegerProperty.create("amount",1,FULL);
    public BasinWater(Properties properties) {super(properties);}

    public static int amount(BlockState state) {
        return state.getBlock() instanceof BasinWater ? state.getValue(AMOUNT) : 0;
    }
    static BlockState state(int amount) {
        return amount==0 ? Blocks.AIR.defaultBlockState()
                : PhysicsBruhh.BASIN.get().defaultBlockState().setValue(AMOUNT,amount);
    }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder) {
        builder.add(AMOUNT);
    }
    @Override protected RenderShape getRenderShape(BlockState state) {return RenderShape.INVISIBLE;}
    @Override protected FluidState getFluidState(BlockState state) {
        int n=state.getValue(AMOUNT);
        return n==FULL ? Fluids.WATER.getSource(false)
                : Fluids.WATER.getFlowing(Math.clamp((n*9+FULL/2)/FULL,1,8),false);
    }
    @Override protected void onPlace(BlockState state,Level level,BlockPos pos,BlockState old,boolean moved) {
        if (level instanceof ServerLevel server) server.scheduleTick(pos,this,1);
    }
    @Override protected BlockState updateShape(BlockState state,LevelReader level,ScheduledTickAccess ticks,
            BlockPos pos,Direction direction,BlockPos neighbor,BlockState other,RandomSource random) {
        ticks.scheduleTick(pos,this,1);
        return state;
    }
    @Override protected void tick(BlockState state,ServerLevel level,BlockPos pos,RandomSource random) {
        WaterDrain.wake(level,pos);
    }
    // A second bucket adds one full cell above the existing film.
    // Replacing a fractional cell in place would destroy its contents.
    @Override protected boolean canBeReplaced(BlockState state,Fluid fluid) {
        return !fluid.isSame(Fluids.WATER) && super.canBeReplaced(state,fluid);
    }
    @Override public boolean canPlaceLiquid(LivingEntity user,BlockGetter level,BlockPos pos,BlockState state,Fluid type) {
        return type==Fluids.WATER && !level.isOutsideBuildHeight(pos.above())
                && level.getBlockState(pos.above()).isAir();
    }
    @Override public boolean placeLiquid(LevelAccessor level,BlockPos pos,BlockState state,FluidState liquid) {
        if (!canPlaceLiquid(null,level,pos,state,liquid.getType())) return false;
        return level.isClientSide() || level.setBlock(pos.above(),state(FULL),UPDATE_ALL);
    }
    @Override public ItemStack pickupBlock(LivingEntity user,LevelAccessor level,BlockPos pos,BlockState state) {
        if (amount(state)!=FULL || !level.setBlock(pos,Blocks.AIR.defaultBlockState(),UPDATE_ALL))
            return ItemStack.EMPTY;
        return new ItemStack(Items.WATER_BUCKET);
    }
    @Override public Optional<SoundEvent> getPickupSound() {return Fluids.WATER.getPickupSound();}
}

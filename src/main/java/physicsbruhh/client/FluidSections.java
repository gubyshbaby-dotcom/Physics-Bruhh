package physicsbruhh.client;

import java.lang.reflect.Field;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.client.event.RegisterFluidModelsEvent;
import net.neoforged.neoforge.client.fluid.CustomFluidRenderer;

/** The two places where a client switches between a custom surface and vanilla chunk geometry. */
final class FluidSections {
    private FluidSections() {}

    // RegisterFluidModelsEvent exposes registration of new models, but no replacement API.
    @SuppressWarnings("unchecked")
    static int wrap(RegisterFluidModelsEvent event, CustomFluidRenderer effect, Fluid... fluids) throws IllegalAccessException {
        Map<Fluid, FluidModel> models = null;
        for (Field field : RegisterFluidModelsEvent.class.getDeclaredFields()) {
            if (!Map.class.isAssignableFrom(field.getType())) continue;
            field.setAccessible(true);
            models = (Map<Fluid, FluidModel>) field.get(event);
        }
        if (models == null) throw new IllegalStateException("the event does not hold the game's fluid models");
        int wrapped = 0;
        for (Fluid fluid : fluids) {
            FluidModel model = models.get(fluid);
            if (model == null) continue;
            final CustomFluidRenderer usual = model.customRenderer();
            models.put(fluid, new FluidModel(model.layer(), model.stillMaterial(), model.flowingMaterial(), model.overlayMaterial(), model.fluidTintSource(),
                    (renderer, state, region, pos, output, block) -> {
                        if (effect.renderFluid(renderer, state, region, pos, output, block)) return true;
                        return usual != null && usual.renderFluid(renderer, state, region, pos, output, block);
                    }));
            wrapped++;
        }
        return wrapped;
    }

    /** Every section in reach that has the fluid in it is built afresh by the game: this switches the renderer without touching the blocks. */
    static int rebuild(Minecraft mc, ClientLevel level, Fluid fluid) {
        if (mc.player == null) return 0;
        int reach = mc.options.renderDistance().get() + 2;
        int cx = mc.player.getBlockX() >> 4, cz = mc.player.getBlockZ() >> 4, built = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = cz - reach; z <= cz + reach; z++) {
            for (int x = cx - reach; x <= cx + reach; x++) {
                LevelChunk chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                LevelChunkSection[] parts = chunk.getSections();
                for (int i = 0; i < parts.length; i++) {
                    LevelChunkSection part = parts[i];
                    if (part == null || part.hasOnlyAir() || !part.maybeHas(state -> state.getFluidState().getType().isSame(fluid))) continue;
                    pos.set((x << 4) + 8, (chunk.getSectionYFromSectionIndex(i) << 4) + 8, (z << 4) + 8);
                    BlockState state = level.getBlockState(pos);
                    level.sendBlockUpdated(pos, state, state, 0);
                    built++;
                }
            }
        }
        return built;
    }
}

package physicsbruhh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.material.Fluids;
import physicsbruhh.sim.NativeSim;
import physicsbruhh.sim.NativeWater;

/** The controlling client drives occupied boats. The server drives empty ones. */
public final class SeaWeather {
    private SeaWeather() {}
    private static final ThreadLocal<ByteBuffer> HULL = ThreadLocal.withInitial(() ->
            ByteBuffer.allocateDirect(28).order(ByteOrder.nativeOrder()));

    public static int profile(Holder<Biome> b) {
        if (b.is(Biomes.SWAMP)) return 0xFF8000;
        if (b.is(Biomes.MANGROVE_SWAMP)) return 0xD5D51A;
        if (b.is(Biomes.WARM_OCEAN)) return 0x00FFDD;
        if (b.is(Biomes.LUKEWARM_OCEAN) || b.is(Biomes.DEEP_LUKEWARM_OCEAN)) return 0x00C9EE;
        if (b.is(Biomes.FROZEN_OCEAN) || b.is(Biomes.DEEP_FROZEN_OCEAN)) return 0x000088;
        if (b.is(Biomes.COLD_OCEAN) || b.is(Biomes.DEEP_COLD_OCEAN)) return 0x0033FF;
        if (b.is(BiomeTags.IS_OCEAN)) return 0x0080FF;
        if (b.is(Biomes.FROZEN_RIVER)) return 0x110000;
        if (b.is(BiomeTags.IS_RIVER)) return 0x448011;
        if (b.is(BiomeTags.IS_BEACH) || b.is(Biomes.STONY_SHORE)) return 0x1180AA;
        if (b.is(Biomes.LUSH_CAVES)) return 0x008800;
        return 0x208000;
    }

    public static float strength(Level level, float partial) {
        return 0.38f*level.getRainLevel(partial)+0.62f*level.getThunderLevel(partial);
    }

    public static float time(Level level, float partial) {
        return ((level.getGameTime() & 131071L)+partial)*0.05f;
    }

    public static ByteBuffer sample(AbstractBoat boat, float partial) {
        Level level=boat.level();
        if (boat.isUnderWater() || !NativeSim.available()) return null;
        BlockPos at=boat.blockPosition();
        if (!level.getFluidState(at).getType().isSame(Fluids.WATER)) {
            at=at.below();
            if (!level.getFluidState(at).getType().isSame(Fluids.WATER)) return null;
        }
        if (!level.canSeeSky(at.above())) return null;
        int biome=profile(level.getBiome(at));
        float exposure=(biome>>4 & 15)/15f, silt=(biome>>20 & 15)/15f;
        var buf=HULL.get();
        buf.clear().putFloat((float)(boat.getX()-Math.floor(boat.getX()/1024)*1024))
                .putFloat((float)(boat.getZ()-Math.floor(boat.getZ()/1024)*1024))
                .putFloat(time(level,partial)).putFloat((float)Math.toRadians(boat.getYRot(partial)))
                .putFloat(exposure).putFloat(silt).putFloat(strength(level,partial));
        return NativeWater.hull(buf) ? buf : null;
    }

    /** Vanilla already supplies gravity, static displacement and paddle input.
     * Add the wave load, water-relative drag and the slope force once per tick. */
    public static void floatHull(AbstractBoat boat) {
        var water=sample(boat,1);
        if (water==null || boat.onGround()) return;
        var v=boat.getDeltaMovement();
        BlockPos p=boat.blockPosition();
        if (!boat.level().getFluidState(p).getType().isSame(Fluids.WATER)) p=p.below();
        var fluid=boat.level().getFluidState(p);
        var flow=fluid.getFlow(boat.level(),p);
        if (Math.abs(v.y)>0.25) return;
        double h=Math.clamp(water.getFloat(0),-0.38,0.45);
        // A trough must never push a floating boat into vanilla's submerged
        // state. Leave actual diving and external impulses to the game.
        double minY=p.getY()+fluid.getHeight(boat.level(),p)-boat.getBbHeight()+0.065;
        double vertical=Math.clamp(v.y*0.93+0.065*h,
                Math.clamp(minY-boat.getY(),-0.09,0.06),0.105);
        double force=0.014+0.009*strength(boat.level(),1);
        boat.setDeltaMovement(v.add(force*water.getFloat(12)+0.014*flow.x, vertical-v.y,
                force*water.getFloat(16)+0.014*flow.z));
    }
}

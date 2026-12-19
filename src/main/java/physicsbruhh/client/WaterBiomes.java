package physicsbruhh.client;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;

/** Reuse the game's tint cache and biome blend radius for three independent properties:
 * suspended sediment, water temperature and exposure to open-ocean swell. */
final class WaterBiomes {
    private WaterBiomes() {}

    private static volatile Map<Biome, Integer> profiles = Map.of();
    private static final int INLAND = 0x208000;
    static final ColorResolver WATER = (biome, x, z) -> profiles.getOrDefault(biome, INLAND);

    static void register(RegisterColorHandlersEvent.ColorResolvers e) { e.register(WATER); }

    static void load(ClientLevel level) {
        var table = new IdentityHashMap<Biome, Integer>();
        if (level != null) {
            level.registryAccess().lookupOrThrow(Registries.BIOME).listElements()
                    .forEach(b -> table.put(b.value(), profile(b)));
        }
        profiles = table;
    }

    private static int profile(Holder<Biome> b) {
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
        return INLAND;
    }

    /** Four bits per property leave twelve bits for the corner height in an exact float integer. */
    static int pack(int rgb) {
        return (rgb >> 12 & 0xF00) | (rgb >> 8 & 0xF0) | (rgb >> 4 & 15);
    }
}

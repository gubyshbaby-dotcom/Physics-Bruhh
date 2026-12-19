package physicsbruhh.client;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import physicsbruhh.SeaWeather;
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
                    .forEach(b -> table.put(b.value(), SeaWeather.profile(b)));
        }
        profiles = table;
    }

    /** Four bits per property leave twelve bits for the corner height in an exact float integer. */
    static int pack(int rgb) {
        return (rgb >> 12 & 0xF00) | (rgb >> 8 & 0xF0) | (rgb >> 4 & 15);
    }
}

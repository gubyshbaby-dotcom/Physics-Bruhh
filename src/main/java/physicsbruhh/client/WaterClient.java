package physicsbruhh.client;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import physicsbruhh.PhysicsBruhh;
import physicsbruhh.sim.WaterSurface;
import physicsbruhh.sim.NativeSim;
import physicsbruhh.sim.NativeWater;

/** Client-only water. The server still owns block updates, swimming, buckets and flow. */
public final class WaterClient {
    private WaterClient() {}
    public static boolean renderingWater() { return active; }

    static volatile ClientLevel world;
    static volatile boolean active, broken;
    static volatile int epoch;
    static boolean fast;
    static NativeWater rust;
    private static boolean nativeFailed;
    static int ticks, impacts;
    static final WaterSurface WAVES = new WaterSurface();
    static final WaterStreams STREAMS = new WaterStreams();
    static final WaterSpray SPRAY = new WaterSpray();
    static final Long2ObjectOpenHashMap<WaterDraw.Section> SECTIONS = new Long2ObjectOpenHashMap<>();
    private static final Map<Long, float[]> ARRIVED = new ConcurrentHashMap<>();
    static boolean remap = true;
    private static final float[] falls = new float[64 * 4];
    private static int fallsCount;
    private static float stepMs;
    static String choice = "on";

    static void arrived(long key, float[] mesh) { ARRIVED.put(key, mesh); }

    static void failed(Throwable t) {
        if (!broken) PhysicsBruhh.LOGGER.error("Water rendering failed, reverting to vanilla water", t);
        broken = true;
    }

    static void reset() {
        active = false;
        epoch++;
        world = null;
        WaterBiomes.load(null);
        ARRIVED.clear();
        SECTIONS.values().forEach(WaterDraw.Section::close);
        SECTIONS.clear();
        WaterDraw.clear();
        WaterCompute.reset();
        WaterLab.reset();
        WAVES.use(null);
        if (rust != null) { rust.close(); rust = null; }
        SPRAY.clear();
        WaterPlants.reset();
        STREAMS.reset();
        remap = true;
        ticks = impacts = 0;
        stepMs = 0;
    }

    static void tick(Minecraft mc) {
        WaterLab.tick(mc);
        ClientLevel level = mc.level;
        if (world != level) { FireLab.clear(); reset(); world = level; WaterBiomes.load(level); }
        if (level == null || mc.player == null) return;
        boolean want = !choice.equals("off") && !broken && WaterMesh.hooked && !Packs.active && WaterDraw.ready(true);
        if (want != active) {
            if (!want) { reset(); world = level; WaterBiomes.load(level); }
            active = want;
            if (want && !nativeFailed && NativeSim.available()) {
                try {
                    rust = new NativeWater();
                    WAVES.use(rust);
                    PhysicsBruhh.LOGGER.info("Water simulation running in Rust (ABI {})", NativeSim.ABI_VERSION);
                } catch (LinkageError | RuntimeException e) { fallback(e); }
            }
            FluidSections.rebuild(mc, level, Fluids.WATER);
        }
        if (!active) return;
        fast = choice.equals("fast") || !WaterDraw.ready(false);
        try {
            receive();
            if (mc.isPaused()) return;
            ticks++;
            WaterCompute.select(choice.equals("compute") || WaterLab.hasFields());
            if (ticks % 20 == 0) {
                var it = SECTIONS.values().iterator();
                while (it.hasNext()) {
                    WaterDraw.Section s = it.next();
                    if (level.getChunkSource().hasChunk(s.x >> 4, s.z >> 4)) continue;
                    s.close();
                    it.remove();
                    remap = true;
                }
            }

            long start = System.nanoTime();
            BlockPos eye = mc.getCameraEntity() == null ? mc.player.blockPosition() : mc.getCameraEntity().blockPosition();
            int x = (eye.getX() - WaterSurface.BLOCKS / 2 + 2) & ~3;
            int z = (eye.getZ() - WaterSurface.BLOCKS / 2 + 2) & ~3;
            if (remap || WaterLab.flood != null || x != WAVES.x() || z != WAVES.z() || Math.abs(eye.getY() - WAVES.y()) > 1) {
                fallsCount = 0;
                STREAMS.begin(level);
                WAVES.begin(x, eye.getY(), z);
                // Only the sections under the small simulation square can contribute.
                for (int sx = x >> 4; sx <= (x + WaterSurface.BLOCKS - 1) >> 4; sx++) {
                    for (int sz = z >> 4; sz <= (z + WaterSurface.BLOCKS - 1) >> 4; sz++) {
                        for (int sy = (eye.getY() - 24) >> 4; sy <= (eye.getY() + 24) >> 4; sy++) {
                            WaterDraw.Section s = SECTIONS.get(SectionPos.asLong(sx, sy, sz));
                            if (s != null) STREAMS.collect(s);
                        }
                    }
                }
                STREAMS.map(WAVES);
                WAVES.commit();
                WaterCompute.changed();
                remap = false;
            }
            STREAMS.tick(level, eye, fast);
            if (WAVES.columns() != 0 || WaterPlants.tracked>0) disturb(level);
            SPRAY.tick(level, WAVES);
            WAVES.tick();
            WaterPlants.tick(rust);
            stepMs += ((System.nanoTime() - start) / 1e6f - stepMs) * 0.1f;
        } catch (Throwable t) {
            if (rust != null && (t instanceof LinkageError || t instanceof IllegalStateException)) fallback(t);
            else failed(t);
        }
    }

    private static void fallback(Throwable error) {
        PhysicsBruhh.LOGGER.warn("Rust water unavailable, using Java", error);
        nativeFailed = true;
        WAVES.use(null);
        if (rust != null) { rust.close(); rust = null; }
        WaterPlants.reset();
        STREAMS.reset();
        remap = true;
    }

    static void receive() {
        if (ARRIVED.isEmpty()) return;
        for (var entry : ARRIVED.entrySet()) {
            float[] data = entry.getValue();
            if (!ARRIVED.remove(entry.getKey(), data)) continue;
            long key = entry.getKey();
            WaterDraw.Section prev = SECTIONS.remove(key);
            if (prev != null) prev.close();
            if (data.length == 0 && prev == null) continue;
            WaterDraw.Section next = data.length == 0 ? null : new WaterDraw.Section(key, data);
            if (next != null) SECTIONS.put(key, next);
            int dx = (SectionPos.x(key) << 4) - WAVES.x(), dz = (SectionPos.z(key) << 4) - WAVES.z();
            // Include arrivals intersecting the outer vegetation ring.
            int margin = rust==null ? 0 : 16;
            if (dx > -16-margin && dz > -16-margin && dx < WaterSurface.BLOCKS+margin
                    && dz < WaterSurface.BLOCKS+margin) remap = true;
        }
    }

    static void waterfall(int x, float y, int z, int head) {
        if (fallsCount >= falls.length / 4) return;
        // Grid-relative coordinates keep sub-block precision at the world border.
        falls[4 * fallsCount] = x - WAVES.x();
        falls[4 * fallsCount + 1] = y;
        falls[4 * fallsCount + 2] = z - WAVES.z();
        falls[4 * fallsCount + 3] = (float) Math.sqrt(head);
        fallsCount++;
    }

    private static void disturb(ClientLevel level) {
        var random = java.util.concurrent.ThreadLocalRandom.current();
        for (int i = 0; i < Math.min(fallsCount, 4); i++) {
            int k = (ticks * 4 + i) % fallsCount * 4;
            double x = WAVES.x() + falls[k] + random.nextDouble();
            double z = WAVES.z() + falls[k + 2] + random.nextDouble();
            if (WAVES.level(x, z) != falls[k + 1]) continue;
            float speed = falls[k + 3];
            WAVES.push(x, z, 0.46f + speed * 0.14f, -0.75f - speed * 0.85f);
            WaterPlants.impact(x, falls[k + 1], z, speed * 4.4f);
            if (i == 0 && ticks % 3 == 0) SPRAY.splash(x, falls[k + 1], z, 0.35f, speed * 0.75f);
        }
        int count = 0;
        for (Entity e : level.entitiesForRendering()) {
            double x = e.getX(), y = e.getY(), z = e.getZ();
            if (e.isSpectator()) continue;
            double dx = x - e.xo, dz = z - e.zo;
            float down = (float) (e.yo - y), speed = (float) Math.sqrt(dx * dx + dz * dz);
            if (speed > 3 || Math.abs(down) > 5) continue; // teleports
            if (speed<=0.018f && down<=0.16f) continue;
            if (e instanceof net.minecraft.client.player.AbstractClientPlayer player) {
                if (PlayerShape.of(player).wake(dx,dz,down,speed) && ++count==32) break;
                continue;
            }
            float surface = WaterPlants.level(x,z);
            if (!Float.isFinite(surface) || y>surface+0.08) continue;
            float width = Math.min(e.getBbWidth(), 1.8f);
            if (down > 0.16f && e.yo >= surface && y < surface) {
                float strength = Math.min(5, down * (2 + 3 * width));
                WAVES.push(x, z, 0.52f + width * 0.65f, -strength);
                WaterPlants.impact(x, surface, z, down * 20);
                SPRAY.splash(x, surface, z, width, strength);
                impacts++;
            } else if (y + e.getBbHeight() > surface && speed > 0.018f) {
                // A bow wave in front and a hollow behind the moving body, including boats.
                float push = Math.min(2.4f, speed * (2 + width * 2));
                float r = 0.36f + 0.48f * width;
                WaterPlants.impact(x + dx, surface, z + dz, speed * 20);
                WAVES.push(x + dx, z + dz, r, push);
                WAVES.push(x - dx, z - dz, r, -push);
            } else continue;
            if (++count == 32) break;
        }
        if (level.isRaining()) {
            for (int i = 0; i < 12 * level.getRainLevel(1); i++) {
                double x = WAVES.x() + random.nextDouble() * WaterSurface.BLOCKS;
                double z = WAVES.z() + random.nextDouble() * WaterSurface.BLOCKS;
                float y = WAVES.level(x, z);
                if (Float.isFinite(y) && level.isRainingAt(BlockPos.containing(x, y + 1, z))) WAVES.push(x, z, 0.42f, -0.32f);
            }
        }
    }

    private static Path file() { return FMLPaths.CONFIGDIR.get().resolve("physicsbruhh-water.txt"); }

    static void load() {
        try {
            if (Files.exists(file())) choice = Files.readString(file()).strip().toLowerCase(Locale.ROOT);
        } catch (Exception e) { PhysicsBruhh.LOGGER.warn("Could not read the water setting", e); }
    }

    private static Component info() {
        if (choice.equals("off")) return Component.translatable("commands.physicsbruhh.water.off");
        if (Packs.active) return Component.translatable("commands.physicsbruhh.water.pack");
        if (broken || !WaterMesh.hooked || !WaterDraw.ready(true)) return Component.translatable("commands.physicsbruhh.water.unavailable");
        boolean light = choice.equals("fast") || !WaterDraw.ready(false);
        var result = Component.translatable("commands.physicsbruhh.water.info", (choice.equals("compute") && !WaterCompute.unavailable() ? "Compute 256²" : light ? "fast" : "on") + (rust == null ? " / Java" : " / Rust"), WAVES.columns(), SPRAY.count(),
                STREAMS.outlets(), STREAMS.particles(), WaterDraw.faces, String.format(Locale.ROOT, "%.2f", stepMs));
        if (rust != null) result.append(Component.literal(String.format(Locale.ROOT,
                "  FLIP 3D%s · %d MAC · %.4f → %.4f", choice.equals("flip") ? "+" : "",
                rust.activeCells(), rust.divergence(), rust.residual())));
        else if (choice.equals("flip")) result.append(FluidLab.label("flipMissing"));
        if (WaterPlants.tracked > 0) result.append(Component.translatable("commands.physicsbruhh.water.plants",
                WaterPlants.torn, WaterPlants.swallowed));
        return result;
    }

    static void registerCommand(RegisterClientCommandsEvent event) {
        var cmd = Commands.literal("waterlook");
        for (String mode : new String[]{"on", "fast", "compute", "flip", "off", "info"}) {
            cmd.then(Commands.literal(mode).executes(context -> {
                if (!mode.equals("info")) {
                    choice = mode;
                    try { Files.writeString(file(), choice); }
                    catch (Exception e) { PhysicsBruhh.LOGGER.warn("Could not save the water setting", e); }
                }
                context.getSource().sendSuccess(WaterClient::info, false);
                return 1;
            }));
        }
        cmd.then(Commands.literal("lab").executes(context -> {
            WaterLab.open();
            return 1;
        }));
        event.getDispatcher().register(cmd);
    }
}

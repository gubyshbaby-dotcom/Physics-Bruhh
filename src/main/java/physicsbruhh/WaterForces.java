package physicsbruhh;

import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.context.CommandContext;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import physicsbruhh.sim.NativeFlood;
import physicsbruhh.sim.NativeSim;

import static physicsbruhh.sim.NativeFlood.*;

/** Operator-controlled world experiments. No client can submit a grid, hit or block position. */
public final class WaterForces {
    private static final Map<ServerLevel, WaterForces> ACTIVE = new IdentityHashMap<>();
    static boolean running(ServerLevel level) { return ACTIVE.containsKey(level); }
    private static final int WALL = 16, MAX_CHANGES = 96, MAX_BREAKS = 8;
    private static final int[] NEIGHBORS = {-SIZE, -1, 1, SIZE};

    /** Only the visual initial condition travels over the network. A zero duration cancels it. */
    public record Effect(BlockPos origin, float radius, float power, float x, float z, int ticks)
            implements CustomPacketPayload {
        public static final Type<Effect> TYPE = new Type<>(Identifier.fromNamespaceAndPath(PhysicsBruhh.MODID, "water_force"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Effect> CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, Effect::origin, ByteBufCodecs.FLOAT, Effect::radius,
                ByteBufCodecs.FLOAT, Effect::power, ByteBufCodecs.FLOAT, Effect::x,
                ByteBufCodecs.FLOAT, Effect::z, ByteBufCodecs.VAR_INT, Effect::ticks, Effect::new);
        @Override public Type<Effect> type() { return TYPE; }
    }

    public record Knock(int id, float x, float y, float z) implements CustomPacketPayload {
        public static final Type<Knock> TYPE = new Type<>(Identifier.fromNamespaceAndPath(PhysicsBruhh.MODID, "water_knock"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Knock> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Knock::id, ByteBufCodecs.FLOAT, Knock::x,
                ByteBufCodecs.FLOAT, Knock::y, ByteBufCodecs.FLOAT, Knock::z, Knock::new);
        @Override public Type<Knock> type() { return TYPE; }
    }

    static void knock(ServerLevel level, Entity e, double x, double y, double z) {
        if (!(e instanceof LivingEntity) || e.isPassenger()) return;
        PacketDistributor.sendToPlayersNear(level, null, e.getX(), e.getY(), e.getZ(), 56,
                new Knock(e.getId(), (float)x, (float)y, (float)z));
    }

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        var cmd = Commands.literal("waterforce").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS));
        for (boolean vortex : new boolean[]{true, false}) {
            cmd.then(Commands.literal(vortex ? "vortex" : "surge")
                    .then(Commands.argument("distance", FloatArgumentType.floatArg(2, 11))
                    .then(Commands.argument("radius", FloatArgumentType.floatArg(1.5f, vortex ? 11 : 16))
                    .then(Commands.argument("power", FloatArgumentType.floatArg(0.2f, vortex ? 3.8f : 9))
                    .then(Commands.argument("angle", FloatArgumentType.floatArg(-180, 180))
                    .executes(c -> start(c, vortex)))))));
        }
        cmd.then(Commands.literal("stop").executes(c -> {
            WaterForces f = ACTIVE.remove(c.getSource().getLevel());
            if (f == null) return 0;
            f.stop();
            c.getSource().sendSuccess(() -> message("stopped"), true);
            return 1;
        }));
        event.getDispatcher().register(cmd);
    }

    private static Component message(String key) {
        return Component.translatable("waterlab.physicsbruhh." + key);
    }

    private static int start(CommandContext<CommandSourceStack> c, boolean vortex) {
        var source = c.getSource();
        var level = source.getLevel();
        if (ACTIVE.containsKey(level)) { source.sendFailure(message("busy")); return 0; }
        if (!NativeSim.available()) { source.sendFailure(message("native")); return 0; }
        double yaw = Math.toRadians(source.getRotation().y);
        float distance = FloatArgumentType.getFloat(c, "distance");
        float angle = FloatArgumentType.getFloat(c, "angle");
        float power = FloatArgumentType.getFloat(c, "power");
        float radius = FloatArgumentType.getFloat(c, "radius");
        var target = BlockPos.containing(source.getPosition().add(-Math.sin(yaw)*distance, 0, Math.cos(yaw)*distance));
        if (!level.hasChunkAt(target) || level.environmentAttributes().getValue(
                net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES, target)) {
            source.sendFailure(message("dry")); return 0;
        }
        BlockPos at = null;
        for (int dy = 6; dy >= -15; dy--) {
            BlockPos p = target.above(dy);
            if (level.getBlockState(p).is(Blocks.WATER) && level.getFluidState(p).isSource()
                    && level.getBlockState(p.above()).isAir()) { at = p; break; }
        }
        if (at == null) { source.sendFailure(message("dry")); return 0; }
        double dir = yaw + Math.toRadians(angle);
        Effect effect = new Effect(at, radius, vortex && angle < 0 ? -power : power,
                vortex ? 0 : (float)Math.sin(dir), vortex ? 0 : (float)-Math.cos(dir), vortex ? 240 : 125);
        WaterForces f = new WaterForces(level, effect, vortex);
        if (!f.init()) { source.sendFailure(message("native")); return 0; }
        ACTIVE.put(level, f);
        f.broadcast(effect);
        source.sendSuccess(() -> message(vortex ? "spinning" : "flooding"), true);
        return 1;
    }

    @SubscribeEvent public static void tick(ServerTickEvent.Post event) {
        ACTIVE.values().removeIf(f -> {
            if (f.advance()) return false;
            f.stop();
            return true;
        });
    }

    @SubscribeEvent public static void shutdown(ServerStoppingEvent event) {
        ACTIVE.values().forEach(WaterForces::stop);
        ACTIVE.clear();
    }

    private final ServerLevel level;
    private final Effect effect;
    private final boolean vortex;
    private final NativeFlood grid = new NativeFlood();
    private final int x0, sea, z0;
    private final AABB bounds;
    private final ArrayDeque<BlockPos> water = new ArrayDeque<>();
    private final boolean[] seaWater = new boolean[COUNT];
    private final BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
    private final boolean[] eroded = new boolean[COUNT];
    private final int[] candidates = new int[MAX_BREAKS];
    private final float[] loads = new float[MAX_BREAKS];
    private int age, cursor;
    private int erosionBudget = 64;
    private final java.util.Set<Integer> knocked = new java.util.HashSet<>();

    private WaterForces(ServerLevel level, Effect effect, boolean vortex) {
        this.level = level;
        this.effect = effect;
        this.vortex = vortex;
        x0 = effect.origin.getX() - HALF;
        z0 = effect.origin.getZ() - HALF;
        sea = effect.origin.getY() + 1;
        bounds = new AABB(x0, sea - 6, z0, x0 + SIZE, sea + 11, z0 + SIZE);
    }

    private void broadcast(Effect update) {
        PacketDistributor.sendToPlayersNear(level, null, x0 + HALF, sea, z0 + HALF, 80, update);
    }

    private boolean loaded(BlockPos p) {
        return level.isInWorldBounds(p) && level.getWorldBorder().isWithinBounds(p) && level.hasChunkAt(p);
    }

    private boolean init() {
        // Only connected water at the selected surface gets the initial impulse.
        // Unloaded columns and separate pools are walls. Never request a chunk.
        int[] queue = new int[COUNT];
        int end = 1;
        queue[0] = COUNT / 2;
        for (int i = 0; i < COUNT; i++) {
            BlockPos p = pos(i, -1);
            grid.bed(i, WALL);
            if (!loaded(p)) continue;
            if (level.getFluidState(p).is(FluidTags.WATER) && level.getBlockState(p.above()).isAir()) {
                int d = 1;
                while (d < 6 && level.getFluidState(p.below(d)).is(FluidTags.WATER)) d++;
                grid.bed(i, -d);
                seaWater[i] = true;
            } else if (!vortex && level.getFluidState(p).isEmpty()) {
                // Scan down into hollows behind the bank. A drop into an
                // unmapped void cannot support a free-floating sheet of water.
                int y = 0;
                if (level.getBlockState(p).isAir()) {
                    while (y > -5 && level.getBlockState(p.above(y)).isAir()) y--;
                } else {
                    while (y < 10 && !level.getBlockState(p.above(y + 1)).isAir()) y++;
                }
                if (y > -5 && y < 10) grid.bed(i, y);
            }
        }
        if (!seaWater[queue[0]]) return false;
        grid.fill(queue[0], -grid.bed(queue[0]));
        for (int j = 0; j < end; j++) {
            int i = queue[j];
            for (int offset : NEIGHBORS) {
                int n = i + offset;
                if (n < 0 || n >= COUNT || Math.abs(n % SIZE - i % SIZE) > 1) continue;
                if (seaWater[n] && grid.depth(n) == 0) {
                    grid.fill(n, -grid.bed(n));
                    queue[end++] = n;
                }
            }
        }
        for (int i = 0; i < COUNT; i++) if (seaWater[i] && grid.depth(i) == 0) grid.bed(i, WALL);
        return grid.begin(vortex, effect.radius, effect.power, effect.x, effect.z);
    }

    private BlockPos pos(int i, int y) { return new BlockPos(x0 + i % SIZE, sea + y, z0 + i / SIZE); }

    private boolean advance() {
        if (age++ >= effect.ticks || !loaded(effect.origin)) return false;
        if (!vortex) {
            if (!grid.advance()) return false;
            project();
        }
        for (Entity e : level.getEntities((Entity)null, bounds, e -> !e.isSpectator() && e.isAlive() &&
                (e instanceof LivingEntity || e instanceof ItemEntity || e instanceof AbstractBoat))) {
            int x = e.getBlockX() - x0, z = e.getBlockZ() - z0;
            if (x < 0 || z < 0 || x >= SIZE || z >= SIZE) continue;
            int i = x + z * SIZE;
            float h = grid.depth(i), bed = grid.bed(i);
            if (h < 0.08f || e.getY() > sea + bed + h + 0.12 || e.getY() + e.getBbHeight() < sea + bed) continue;
            if (vortex && !e.isInWater() && !(e instanceof AbstractBoat)) continue;
            double vx = grid.x(i), vz = grid.z(i);
            if (Math.abs(vx) + Math.abs(vz) < 0.05 && (!vortex || grid.head(i) < 0.01)) continue;
            if (e.isOnFire()) e.extinguishFire();
            var speed = e.getDeltaMovement();
            double lift = vortex ? -grid.head(i) * 0.09 : Math.clamp((sea+bed+h-e.getY())*0.095, 0, 0.32);
            double drag = vortex ? 0.55 : 0.42;
            e.push((vx * 0.05 - speed.x)*drag, (lift - speed.y)*drag, (vz * 0.05 - speed.z)*drag);
            e.syncVelocity = true;
            if (e instanceof LivingEntity && vx*vx+vz*vz > 7 && knocked.size()<64 && knocked.add(e.getId()))
                knock(level, e, vx, lift*20, vz);
        }
        return true;
    }

    // Scan pressure independently of the placement budget. A large wave can
    // sweep past a bank before the block update cursor has reached it.
    private void erode() {
        if (erosionBudget==0) return;
        int n = 0;
        for (int i = 0; i < COUNT; i++) {
            int bed = (int)grid.bed(i);
            if (eroded[i] || bed == WALL || bed <= 0) continue;
            float load = grid.head(i) - (bed - 0.5f);
            if (load <= 0 || n == MAX_BREAKS && load <= loads[n-1]) continue;
            BlockPos p = probe.set(x0 + i % SIZE, sea + bed-1, z0 + i / SIZE);
            if (!loaded(p)) continue;
            var state = level.getBlockState(p);
            if (state.isAir() || state.hasBlockEntity() || !state.getFluidState().isEmpty()) continue;
            float hardness = state.getDestroySpeed(level, p);
            if (hardness < 0 || hardness > 2) continue;
            // Flat ground lies parallel to the flow. Reserve most damage
            // for vertical obstacles and the exposed edge of the bank.
            load -= 1.4f * hardness;
            if (bed == 1) load -= 1.9f;
            if (load <= 0 || n == MAX_BREAKS && load <= loads[n-1]) continue;
            int k = Math.min(n, MAX_BREAKS-1);
            while (k > 0 && loads[k-1] < load) {
                candidates[k] = candidates[k-1];
                loads[k] = loads[k-1];
                k--;
            }
            candidates[k] = i;
            loads[k] = load;
            n = Math.min(n+1, MAX_BREAKS);
        }
        for (int k = 0; k < n && erosionBudget>0; k++) {
            int i = candidates[k], bed = (int)grid.bed(i);
            BlockPos p = pos(i, bed-1);
            var state = level.getBlockState(p);
            if (state.hasBlockEntity() || !state.getFluidState().isEmpty() || state.getDestroySpeed(level,p)<0) continue;
            if (level.destroyBlock(p, true)) {
                grid.bed(i, bed-1);
                eroded[i] = true;
                erosionBudget--;
            }
        }
    }

    private void project() {
        erode();
        // Rotate through the domain to avoid starving the far bank on large fronts.
        int remaining = MAX_CHANGES;
        for (int k = 0; k < COUNT && remaining > 0; k++) {
            int i = cursor;
            cursor = (cursor + 1) % COUNT;
            int bed = (int)grid.bed(i);
            if (bed == WALL) continue;
            float surface = bed + grid.depth(i);
            int floor = seaWater[i] ? 0 : bed;
            if (surface < floor + 0.14f) continue;
            for (int y = floor; y < 9 && y < surface - 0.14f && remaining > 0; y++) {
                BlockPos p = probe.set(x0 + i % SIZE, sea + y, z0 + i / SIZE);
                if (!loaded(p)) break;
                var state = level.getBlockState(p);
                if (state.is(Blocks.WATER)) continue;
                if (!state.isAir()) break;
                int layer = Math.clamp(8 - Math.round(8 * (surface-y)), 1, 7);
                p = p.immutable();
                if (level.setBlock(p, Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, layer),
                        Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE)) {
                    water.addLast(p);
                    // If the chunk unloads before recession, vanilla can still
                    // drain the non-source layer when the chunk ticks again.
                    level.scheduleTick(p, Fluids.FLOWING_WATER, effect.ticks + 20);
                    remaining--;
                }
            }
        }
        for (int n = Math.min(water.size(), MAX_CHANGES); n > 0; n--) {
            BlockPos p = water.removeFirst();
            int i = p.getX() - x0 + (p.getZ() - z0) * SIZE;
            float depth = sea + grid.bed(i) + grid.depth(i) - p.getY();
            if (depth < 0.08f) { drain(p); continue; }
            if (!loaded(p)) continue;
            var state = level.getBlockState(p);
            if (!state.is(Blocks.WATER) || state.getFluidState().isSource()) continue;
            water.addLast(p);
            int layer = Math.clamp(8 - Math.round(8*depth), 1, 7);
            if (remaining > 0 && Math.abs(state.getValue(LiquidBlock.LEVEL) - layer) >= 2) {
                level.setBlock(p, state.setValue(LiquidBlock.LEVEL, layer),
                        Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE);
                remaining--;
            }
        }
    }

    private void drain(BlockPos p) {
        if (!loaded(p)) return;
        var state = level.getBlockState(p);
        if (state.is(Blocks.WATER) && !state.getFluidState().isSource()) {
            level.setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
    }

    private void stop() {
        water.forEach(this::drain);
        broadcast(new Effect(effect.origin, 0, 0, 0, 0, 0));
    }
}

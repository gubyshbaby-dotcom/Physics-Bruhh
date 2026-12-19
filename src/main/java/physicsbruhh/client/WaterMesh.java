package physicsbruhh.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.Arrays;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.AddSectionGeometryEvent;
import net.neoforged.neoforge.client.event.RegisterFluidModelsEvent;
import physicsbruhh.PhysicsBruhh;

/**
 * Keep the game's face culling, corner heights, light and biome tint. NeoForge calls the custom
 * renderer in SectionCompiler, outside FluidRenderer.tesselate, so we can use the vanilla mesher
 * directly and consume its vertices once. This includes the exposed faces of waterlogged blocks.
 */
final class WaterMesh implements FluidRenderer.Output, VertexConsumer {
    private static final ThreadLocal<WaterMesh> WORK = ThreadLocal.withInitial(WaterMesh::new);
    private static final float[] EMPTY = new float[0];
    static volatile boolean hooked;

    // Which corner (NW, SW, SE, NE) each of the game's faces starts at and passes through.
    static final int[][] CORNERS = {
            {0, 1, 2, 3}, {0, 3, 2, 1}, {1, 0, 0, 1}, {3, 2, 2, 3}, {0, 3, 3, 0}, {2, 1, 1, 2}
    };
    private final int[] properties = new int[4];
    private final BlockPos.MutableBlockPos sample = new BlockPos.MutableBlockPos();
    private long section = Long.MIN_VALUE;
    private float[] data = new float[256 * 8];
    private int used, corners, bx, by, bz;
    private final float[] x = new float[4], y = new float[4], z = new float[4];

    static void models(RegisterFluidModelsEvent event) {
        try {
            hooked = FluidSections.wrap(event, (renderer, state, region, pos, output, block) -> {
                if (!WaterClient.active) return false;
                WaterMesh mesh = WORK.get();
                try {
                    long key = SectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
                    if (mesh.section != key) { mesh.used = 0; mesh.section = key; }
                    mesh.bx = pos.getX() & 15;
                    mesh.by = pos.getY() & 15;
                    mesh.bz = pos.getZ() & 15;
                    mesh.corners = 0;
                    int first = mesh.used;
                    renderer.tesselate(region, pos, mesh, block, state);
                    if (mesh.used > first) mesh.finishBlock(first, region, pos, state.getFlow(region, pos));
                    if (state.is(Fluids.FLOWING_WATER)) for (int i = first; i < mesh.used; i += 8) mesh.data[i + 2] += 256;
                    return true;
                } catch (Throwable t) {
                    WaterClient.failed(t);
                    return false;
                }
            }, Fluids.WATER, Fluids.FLOWING_WATER) == 2;
        } catch (Exception e) {
            hooked = false;
            PhysicsBruhh.LOGGER.warn("Water models unavailable, using vanilla water", e);
        }
    }

    /** Count the fall above an outlet or a splash. The section snapshot includes its neighbours. */
    private int fall(BlockAndTintGetter region, int x, int y, int z) {
        for (int i = 0; i < 12; i++) {
            var f = region.getFluidState(sample.set(x, y + i, z));
            if (!f.getType().isSame(Fluids.WATER) || !f.hasProperty(FlowingFluid.FALLING)
                    || !f.getValue(FlowingFluid.FALLING)) return i;
        }
        return 12;
    }

    private void finishBlock(int first, BlockAndTintGetter region, BlockPos pos, Vec3 flow) {
        int wx = pos.getX(), wy = pos.getY(), wz = pos.getZ();
        for (int k = 0; k < 4; k++) {
            sample.set(wx + (k >= 2 ? 1 : 0), wy, wz + (k == 1 || k == 2 ? 1 : 0));
            properties[k] = WaterBiomes.pack(region.getBlockTint(sample, WaterBiomes.WATER));
        }
        int current = (Math.round((float) flow.x * 127) + 128) | ((Math.round((float) flow.z * 127) + 128) << 8);
        int drop = 0, impact = 0;
        if ((int) data[first] < 256 && fullCorner(first)) {
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                impact = Math.max(impact, fall(region, wx + dir.getStepX(), wy + 1, wz + dir.getStepZ()));
            }
        }
        if (used > first + 8 || data[first] >= 512) drop = fall(region, wx, wy, wz);
        for (int i = first; i < used; i += 8) {
            int kind = (int) data[i] >> 8;
            data[i] += by << 11;
            data[i + 3] = current | ((kind == 0 ? impact : drop) << 16);
            for (int k = 0; k < 4; k++) {
                int a = i + 4 + k;
                int height = Math.round((data[a] - by) * 4095);
                data[a] = (properties[CORNERS[kind][k]] << 12) | height;
            }
        }
        if ((properties[0] >> 8) >= 11) plants(first, region, pos);
    }

    private static float density(int x, int z) {
        return (net.minecraft.util.Mth.getSeed(x, 907, z) & 65535) / 65536f;
    }

    /** Additional surface geometry only on exposed swamp source blocks.
     * Stable world seeds keep the same patch when a section is rebuilt. */
    private void plants(int first, BlockAndTintGetter region, BlockPos pos) {
        if (((int)data[first] >> 8 & 7) != 0 || !region.getBlockState(pos.above()).isAir()
                || !region.getFluidState(pos).isSource()) return;
        long seed = net.minecraft.util.Mth.getSeed(pos);
        float pick = (seed & 65535) / 65536f;
        boolean bank = false;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            if (region.getBlockState(pos.relative(side)).isSolidRender()) { bank = true; break; }
        }
        int blades = bank && pick < 0.76f ? 3 : 0;
        boolean raft = blades==0 && pick > (bank ? 0.81f : 0.078f);
        // Rafts collect in irregular patches. Interpolate coarse world noise
        // across chunk boundaries, with a second seed for individual gaps.
        if (raft) {
            int x = pos.getX() >> 2, z = pos.getZ() >> 2;
            float u = (pos.getX() & 3) * 0.25f, v = (pos.getZ() & 3) * 0.25f;
            float a = density(x,z)*(1-u) + density(x+1,z)*u;
            float b = density(x,z+1)*(1-u) + density(x+1,z+1)*u;
            float patch = a*(1-v)+b*v;
            if (pick > (bank ? 0.84f+0.24f*patch : 0.08f+1.55f*patch)) return;
        }
        // Some pads carry a cup of petals. The two flower layers share the
        // seed of the pad so that current, tilt and phase coincide.
        boolean bloom = !raft && blades == 0 && ((seed >> 33) & 7) == 0;
        int copies = bloom ? 3 : Math.max(1, blades);
        for (int j = 0; j < copies; j++) {
            if (data.length == used) data = Arrays.copyOf(data, used * 2);
            System.arraycopy(data, first, data, used, 8);
            data[used] += (blades == 0 ? 6 : 7) << 8;
            data[used+1] = ((seed >> 17) & 65535) / 65536f + (raft ? 3 : j);
            used += 8;
        }
    }

    static float height(float[] mesh, int face, int corner) {
        int h = (int) mesh[face + 4 + corner] & 4095;
        return ((int) mesh[face] >> 11) + (mesh[face+2] >= 512 ? (h-2048)/192f : h/4095f);
    }

    private boolean fullCorner(int start) {
        for (int i = start + 4; i < start + 8; i++) if (data[i] > by + 0.998f) return true;
        return false;
    }

    static void sections(AddSectionGeometryEvent event) {
        if (!WaterClient.active || event.getLevel() != WaterClient.world) return;
        BlockPos p = event.getSectionOrigin();
        long key = SectionPos.asLong(p.getX() >> 4, p.getY() >> 4, p.getZ() >> 4);
        int epoch = WaterClient.epoch;
        event.addRenderer(context -> {
            WaterMesh mesh = WORK.get();
            if (WaterClient.active && WaterClient.epoch == epoch) {
                WaterClient.arrived(key, mesh.section == key && mesh.used != 0 ? Arrays.copyOf(mesh.data, mesh.used) : EMPTY);
            }
            mesh.used = 0;
            mesh.section = Long.MIN_VALUE;
        });
    }

    /** Two texels per face. The four heights are in section coordinates. See water.vsh. */
    @Override public void addVertex(float px, float py, float pz, int color, float u, float v, int overlay, int light,
                                    float nx, float ny, float nz) {
        x[corners] = px;
        y[corners] = py;
        z[corners] = pz;
        if (++corners != 4) return;
        corners = 0;
        int kind;
        if (x[0] == x[1] && x[0] == x[2]) {
            if (y[1] <= y[2]) return; // reverse copy, the pipeline draws both sides
            kind = x[0] < bx + 0.5f ? 2 : 3;
        } else if (z[0] == z[1] && z[0] == z[2]) {
            if (y[1] <= y[2]) return;
            kind = z[0] < bz + 0.5f ? 4 : 5;
        } else {
            kind = x[1] == x[0] ? 0 : 1;
            if (kind == 1 && y[0] > by + 0.01f) return; // reverse copy of a top
        }
        if (used == data.length) data = Arrays.copyOf(data, used * 2);
        data[used++] = bx | bz << 4 | kind << 8;
        data[used++] = color & 0xFFFFFF;
        data[used++] = (light >> 4 & 15) | (light >> 16 & 240);
        data[used++] = 0; // flow, filled once per visible block
        for (float height : y) data[used++] = height;
    }

    @Override public VertexConsumer getBuilder(ChunkSectionLayer layer) { return this; }

    // The vanilla fluid renderer emits complete vertices. Fail over to vanilla if that contract changes.
    @Override public VertexConsumer addVertex(float x, float y, float z) { throw new UnsupportedOperationException(); }
    @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
    @Override public VertexConsumer setColor(int rgba) { return this; }
    @Override public VertexConsumer setUv(float u, float v) { return this; }
    @Override public VertexConsumer setUv1(int u, int v) { return this; }
    @Override public VertexConsumer setUv2(int u, int v) { return this; }
    @Override public VertexConsumer setUv3(float u, float v) { return this; }
    @Override public VertexConsumer setNormal(float nx, float ny, float nz) { return this; }
    @Override public VertexConsumer setLineWidth(float width) { return this; }
}

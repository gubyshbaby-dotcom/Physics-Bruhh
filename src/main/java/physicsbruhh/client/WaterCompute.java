package physicsbruhh.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.material.Fluids;
import physicsbruhh.PhysicsBruhh;
import physicsbruhh.sim.WaterSurface;

/** Optional high resolution, GPU-resident shallow-water solver. No frame readback. */
final class WaterCompute implements AutoCloseable {
    private static final int N = 256, SUBSTEPS = 8;
    private static final int[] RECT = {0, 0, N, N};
    private static final boolean[] SAMPLING = {true, false};
    private static final WaterSurface SURFACE = WaterClient.WAVES;
    private static final float[] impulses = new float[64 * 4];
    private static int count, revision;
    private static WaterCompute active;
    private static boolean failed;
    private final GasCompute gpu;
    private final Object inject, solve, display, bed, visible;
    private final Object[] field = new Object[2];
    private final GpuTexture shown;
    private final GpuTextureView view;
    private final ByteBuffer map = ByteBuffer.allocateDirect(32 * 32 * 4);
    private final ByteBuffer params = ByteBuffer.allocateDirect(GasBox.GRID_FLOATS * 4).order(ByteOrder.nativeOrder());
    private int x, z, y, lastTick = -1, index, mapped = -1, awake;
    private boolean clear = true;

    private WaterCompute() throws ReflectiveOperationException {
        gpu = GasComputeHost.forWater();
        try {
            String prefix = gpu instanceof GasComputeVulkan ? "#version 450\n" : "#version 430 core\n";
            String s = GasComputeHost.shader("core/water.comp");
            inject = gpu.program("Water sources", prefix + "#define INJECT\n" + s, 2, GasCompute.HALF);
            solve = gpu.program("Shallow water", prefix + s, 2, GasCompute.HALF);
            display = gpu.program("Water display", prefix + "#define DISPLAY\n" + s, 2, GasCompute.HALF);
            for (int i = 0; i < 2; i++) field[i] = gpu.image(GasCompute.HALF, N, N, "Wave field");
            bed = gpu.image(GasCompute.BYTES, 32, 32, "Water depth");
            visible = gpu.image(GasCompute.HALF, N, N, "Wave result");
            shown = RenderSystem.getDevice().createTexture(() -> "Water compute",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA16_FLOAT, N, N, 1, 1);
            view = RenderSystem.getDevice().createTextureView(shown);
            PhysicsBruhh.LOGGER.info("Water compute 256x256 on {}", gpu instanceof GasComputeVulkan ? "Vulkan" : "OpenGL");
        } catch (Throwable t) { gpu.close(); throw t; }
    }

    static boolean running() { return active != null; }
    static boolean unavailable() { return failed; }
    static void changed() { revision++; }
    static void clearField() { if (active != null) active.clear = true; count = 0; }

    static void reset() {
        SURFACE.driver(null);
        if (active != null) { active.close(); active = null; }
        count = 0;
    }

    static void select(boolean want) {
        if (!want) { if (active != null) reset(); return; }
        if (active != null || failed) return;
        try {
            if (!GasComputeHost.possible()) throw new IllegalStateException(GasComputeHost.whyNot());
            active = new WaterCompute();
            SURFACE.driver(WaterCompute::push);
        } catch (Throwable t) { fail(t); }
    }

    private static void fail(Throwable t) {
        failed = true;
        PhysicsBruhh.LOGGER.warn("Water compute unavailable, reverting to CPU surface", t);
        reset();
    }

    private static void push(double px, double pz, float r, float force) {
        if (count == 64) return;
        int p = count++ * 4;
        impulses[p] = (float) (px - SURFACE.x());
        impulses[p+1] = (float) (pz - SURFACE.z());
        impulses[p+2] = Math.copySign(Math.clamp(Math.abs(r), 0.18f, 4f),r);
        impulses[p+3] = force;
    }

    static GpuTextureView update(CommandEncoder encoder) {
        if (active == null) return null;
        try {
            active.step(encoder);
            return active.view;
        } catch (Throwable t) { fail(t); return null; }
    }

    static int depthByte(BlockPos.MutableBlockPos pos, int wx, int wz, float top) {
        int base = (int) Math.floor(top - 0.002f);
        int k = 0;
        while (k < 7 && WaterClient.world.getFluidState(pos.set(wx, base - k, wz)).getType().isSame(Fluids.WATER)) k++;
        return Math.clamp(Math.round((top - base + k - 1) * 40), 4, 255);
    }

    private void depthMap() {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        map.clear();
        for (int j = 0; j < 32; j++) for (int i = 0; i < 32; i++) {
            int wx = SURFACE.x() + i, wz = SURFACE.z() + j;
            float top = SURFACE.level(wx, wz);
            if (!Float.isFinite(top)) { map.putInt(0); continue; }
            int depth = depthByte(pos, wx, wz, top);
            map.put((byte) depth).put((byte) (128 + Math.round((top - SURFACE.y()) * 4)))
                    .put((byte) (128 + Math.round(SURFACE.flow(i, j, false) * 127)))
                    .put((byte) (128 + Math.round(SURFACE.flow(i, j, true) * 127)));
        }
        map.flip();
    }

    private void step(CommandEncoder encoder) {
        int now = WaterClient.ticks;
        if (lastTick == now && !clear) return;
        boolean remap = mapped != revision;
        if (remap) depthMap();
        if (clear || count > 0 || WaterLab.hasFields()) awake = 160;
        int ticks = Math.clamp(now - lastTick, 1, 3);
        if (!clear && !remap && awake <= 0) { lastTick = now; return; }
        var values = params.asFloatBuffer();
        values.put((SURFACE.x() - x) * 8).put((SURFACE.z() - z) * 8).put(count).put(0);
        values.put(0.125f).put(0.05f / SUBSTEPS).put(now).put(clear || Math.abs(SURFACE.y() - y) > 1 || awake <= ticks ? 1 : 0);
        values.put(impulses, 0, count * 4).position(8 + 64 * 4);
        int fields = WaterLab.writeFields(values, SURFACE.x(), SURFACE.z());
        values.put(3, fields);
        GasComputeHost.dispatch(gpu, encoder, () -> {
            if (remap) gpu.upload(bed, map);
            gpu.numbers(params);
            pass(inject);
            for (int i = 0; i < ticks * SUBSTEPS; i++) pass(solve);
            gpu.run(display, new Object[]{field[index], bed}, SAMPLING, visible, N / 8, N / 8, 1);
            return visible;
        }, shown, false, RECT, 1);
        mapped = revision;
        x = SURFACE.x(); z = SURFACE.z(); y = SURFACE.y();
        awake -= ticks;
        lastTick = now;
        count = 0;
        clear = false;
    }

    private void pass(Object program) {
        gpu.run(program, new Object[]{field[index], bed}, SAMPLING, field[1-index], N / 8, N / 8, 1);
        index = 1 - index;
    }

    @Override public void close() {
        GasComputeHost.release(gpu);
        view.close();
        shown.close();
    }
}

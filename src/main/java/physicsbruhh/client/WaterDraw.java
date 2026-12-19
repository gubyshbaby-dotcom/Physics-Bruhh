package physicsbruhh.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import physicsbruhh.PhysicsBruhh;
import physicsbruhh.sim.JetMesh;
import physicsbruhh.sim.WaterSurface;

import static physicsbruhh.client.WaterClient.*;

/** After the world, before the other liquid and gas passes. The nearest water surface writes depth. */
final class WaterDraw {
    private WaterDraw() {}

    private static final int CUT = 6, FAST_CUT = 2;
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath(PhysicsBruhh.MODID, "core/water");
    private static final BindGroupLayout WATER = BindGroupLayout.builder()
            .withUniform("WaterFrame", UniformType.UNIFORM_BUFFER)
            .withUniform("WaterMesh", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT)
            .withUniform("WaterWaves", UniformType.COMBINED_IMAGE_SAMPLER).build();
    private static final BindGroupLayout SCENE = BindGroupLayout.builder()
            .withUniform("SceneSampler", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("SceneDepthSampler", UniformType.COMBINED_IMAGE_SAMPLER).build();

    private static RenderPipeline pipeline(boolean fast, boolean near) {
        String name = "pipeline/water" + (fast ? "_fast" : "") + (near ? "_near" : "");
        var builder = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath(PhysicsBruhh.MODID, name))
                .withVertexShader(SHADER).withFragmentShader(SHADER)
                .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.SAMPLER2)
                .withBindGroupLayout(WATER)
                .withPrimitiveTopology(PrimitiveTopology.QUADS).withCull(false)
                .withDepthStencilState(DepthStencilState.DEFAULT)
                .withColorTargetState(fast ? new ColorTargetState(BlendFunction.TRANSLUCENT) : ColorTargetState.DEFAULT);
        if (fast) builder.withShaderDefine("WATER_FAST");
        else builder.withBindGroupLayout(SCENE);
        if (near) builder.withShaderDefine("WATER_CUT", fast ? FAST_CUT : CUT);
        return builder.build();
    }

    private static final RenderPipeline[] FULL = {pipeline(false, false), pipeline(false, true)};
    private static final RenderPipeline[] FAST = {pipeline(true, false), pipeline(true, true)};

    static void register(RegisterRenderPipelinesEvent event) {
        for (var p : FULL) event.registerOptionalPipeline(p);
        for (var p : FAST) event.registerOptionalPipeline(p);
    }

    static boolean ready(boolean light) {
        for (var p : light ? FAST : FULL) {
            var compiled = RenderSystem.getCompiledPipelineNullable(p);
            if (compiled == null || compiled.isClosed()) return false;
        }
        return true;
    }

    private static ByteBuffer scratch = ByteBuffer.allocateDirect(16384).order(ByteOrder.nativeOrder());

    static final class Section {
        final int x, y, z;
        boolean flowing, planted;
        int count;
        float[] visible;
        final AABB bounds;
        final float[] data;
        GpuBuffer buffer;

        Section(long key, float[] mesh) {
            x = SectionPos.x(key) << 4;
            y = SectionPos.y(key) << 4;
            z = SectionPos.z(key) << 4;
            visible = data = mesh;
            for (int i=0; i<mesh.length && !(flowing && planted); i+=8) {
                flowing |= mesh[i+2]>=256;
                planted |= ((int)mesh[i]>>8 & 7)>=6;
            }
            count = mesh.length / 8;
            float low = 16, high = 0;
            for (int i = 0; i < mesh.length; i += 8) for (int c = 0; c < 4; c++) {
                float height = WaterMesh.height(mesh, i, c);
                low = Math.min(low, height);
                high = Math.max(high, height);
            }
            bounds = new AABB(x, y + low - 1.35, z, x + 16, y + high + 2.2, z + 16);
        }

        void replace(float[] filtered) {
            close();
            visible = filtered;
            count = filtered.length / 8;
        }

        void restore() { if (visible != data) replace(data); }

        void map(WaterSurface waves) {
            float[] data = visible;
            for (int i = 0; i < data.length; i += 8) {
                int bits = (int) data[i];
                if ((bits >> 8 & 7) != 0) continue;
                float height = 0;
                for (int c = 0; c < 4; c++) height += 0.25f * WaterMesh.height(data, i, c);
                int wx = x + (bits & 15), wz = z + (bits >> 4 & 15);
                int flow = data[i+2]>=512 ? 0x8080 : (int) data[i + 3];
                waves.put(wx, y + height, wz, ((flow & 255) - 128) / 127f, ((flow >> 8 & 255) - 128) / 127f);
                if (flow >= 65536 && waves.level(wx, wz) == y + height) waterfall(wx, y + height, wz, flow >> 16);
            }
        }

        void upload() {
            if (buffer != null) return;
            int bytes = 16 + visible.length * 4;
            if (scratch.capacity() < bytes) scratch = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
            scratch.clear().limit(bytes);
            scratch.asFloatBuffer().put(x >> 4).put(y >> 4).put(z >> 4).put(0).put(visible);
            buffer = RenderSystem.getDevice().createBuffer(() -> "Water section", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, scratch);
        }

        void close() { if (buffer != null) buffer.close(); buffer = null; }
    }

    private static final ArrayList<Section> far = new ArrayList<>(), near = new ArrayList<>();
    private static final ByteBuffer pixels = ByteBuffer.allocateDirect(WaterSurface.N * WaterSurface.N * 4);
    private static MappableRingBuffer frame, drops, streams, plants;
    private static int streamTick = -1;
    private static TextureTarget scene;
    private static GpuTexture waves;
    private static GpuTextureView waveView;
    private static int uploadedTick = -1;
    static int faces, frames;

    static void clear() {
        near.clear();
        far.clear();
        if (scene != null) { scene.destroyBuffers(); scene = null; }
        if (frame != null) { frame.close(); frame = null; }
        if (drops != null) { drops.close(); drops = null; }
        if (streams != null) { streams.close(); streams = null; }
        if (plants != null) { plants.close(); plants = null; }
        streamTick = -1;
        if (waveView != null) { waveView.close(); waveView = null; }
        if (waves != null) { waves.close(); waves = null; }
        uploadedTick = -1;
        faces = 0;
    }

    static void render(RenderLevelStageEvent.AfterLevel event) {
        if (!active || broken || Packs.active) return;
        try {
            receive();
            draw(event);
        } catch (Throwable t) { failed(t); }
    }

    private static void draw(RenderLevelStageEvent.AfterLevel event) {
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.gameRenderer.mainRenderTarget();
        var camera = event.getLevelRenderState().cameraRenderState;
        var projection = RenderSystem.getProjectionMatrixBuffer();
        near.clear();
        far.clear();
        faces = 0;
        if (main.getColorTextureView() == null || main.getDepthTextureView() == null || projection == null) return;
        int jets = STREAMS.quads();
        if (SECTIONS.isEmpty() && SPRAY.count() == 0 && jets == 0) return;
        int most = Math.max(SPRAY.count(), jets);
        int cuts = fast ? FAST_CUT * FAST_CUT : CUT * CUT;
        most = Math.max(most, Math.max(WaterPlants.near*cuts,WaterPlants.faces-WaterPlants.near));
        // The game has already rejected sections behind solid terrain. A water-only section
        // can have no vanilla render layers, so do not filter on IRenderableSection.isEmpty().
        for (var visible : event.getRenderableSections()) {
            BlockPos origin = visible.getRenderOrigin();
            Section s = SECTIONS.get(SectionPos.asLong(origin.getX() >> 4, origin.getY() >> 4, origin.getZ() >> 4));
            if (s == null || s.count == 0) continue;
            if (camera.cullFrustum != null && !camera.cullFrustum.isVisible(s.bounds)) continue;
            boolean fine = s.bounds.distanceToSqr(camera.pos) < 18 * 18;
            (fine ? near : far).add(s);
            s.upload();
            most = Math.max(most, s.count * (fine ? cuts : 1));
            faces += s.count;
        }
        if (fast && scene != null) { scene.destroyBuffers(); scene = null; }
        if (most == 0) return;
        if (!fast) {
            if (scene == null || scene.width != main.width || scene.height != main.height) {
                if (scene != null) scene.destroyBuffers();
                scene = new TextureTarget("Water background", main.width, main.height,
                        main.getColorTexture().getFormat(), main.getDepthTexture().getFormat());
            }
            scene.copyColorFrom(main);
            scene.copyDepthFrom(main);
        }
        var device = RenderSystem.getDevice();
        var encoder = device.createCommandEncoder();
        int n = WaterSurface.N;
        if (waves == null) {
            waves = device.createTexture(() -> "Water disturbances", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, n, n, 1, 1);
            waveView = device.createTextureView(waves);
        }
        GpuTextureView computed = WaterCompute.update(encoder);
        if (computed == null && (uploadedTick < 0 || (WAVES.moving() && uploadedTick != ticks))) {
            WAVES.write(pixels);
            encoder.writeToTexture(waves, pixels, 0, 0, 0, 0, n, n);
            uploadedTick = ticks;
        }
        float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        writeFrame(event, partial);
        if (SPRAY.count() > 0) {
            if (drops == null) drops = new MappableRingBuffer(() -> "Water spray",
                    GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_MAP_WRITE, 16 + WaterSpray.CAPACITY * 32);
            drops.rotate();
            try (var mapped = drops.currentBuffer().map(false, true)) {
                SPRAY.write(mapped.data().order(ByteOrder.nativeOrder()).asFloatBuffer(), camera.blockPos, partial);
            }
        }
        if (WaterPlants.faces>0) {
            if (plants == null) plants = new MappableRingBuffer(() -> "Buoyant plants",
                    GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_MAP_WRITE, WaterPlants.BYTES);
            plants.rotate();
            try (var mapped = plants.currentBuffer().map(false,true)) {
                WaterPlants.write(mapped.data().order(ByteOrder.nativeOrder()),partial);
            }
        }
        if (jets > 0 && streamTick != ticks) {
            if (streams == null) streams = new MappableRingBuffer(() -> "Water jets",
                    GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_MAP_WRITE,
                    16 + JetMesh.MAX_QUADS * 16 + JetMesh.MAX_VERTICES * 32);
            streams.rotate();
            try (var mapped = streams.currentBuffer().map(false, true)) {
                STREAMS.write(mapped.data().order(ByteOrder.nativeOrder()).asFloatBuffer());
            }
            streamTick = ticks;
        }
        var indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        var indexBuffer = indices.getBuffer(most * 6);
        var linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        try (RenderPass pass = encoder.createRenderPass(() -> "Water", main.getColorTextureView(), Optional.empty(),
                main.getDepthTextureView(), OptionalDouble.empty())) {
            for (int i = 1; i >= 0; i--) {
                var list = i == 1 ? near : far;
                int plantQuads = i==1 ? WaterPlants.near*cuts : WaterPlants.faces-WaterPlants.near;
                if (list.isEmpty() && plantQuads==0 && (i==1 || SPRAY.count()==0 && jets==0)) continue;
                pass.setPipeline(GooFluid.compiled((fast ? FAST : FULL)[i]));
                pass.setUniform("Projection", projection);
                pass.setUniform("WaterFrame", frame.currentBuffer());
                pass.setUniform("WaterWaves", computed == null ? waveView : computed, linear);
                pass.setUniform("Sampler2", mc.gameRenderer.lightmap(), linear);
                if (!fast) {
                    pass.setUniform("SceneSampler", scene.getColorTextureView(), linear);
                    pass.setUniform("SceneDepthSampler", scene.getDepthTextureView(), nearest);
                }
                pass.setVertexBuffer(0, null);
                pass.setIndexBuffer(indexBuffer, indices.type());
                for (Section s : list) {
                    pass.setUniform("WaterMesh", s.buffer);
                    pass.drawIndexed(s.count * (i == 1 ? cuts : 1) * 6, 1, 0, 0, 0);
                }
                if (plantQuads>0) {
                    pass.setUniform("WaterMesh",plants.currentBuffer());
                    pass.drawIndexed(plantQuads*6,1,0,0,0);
                    faces+=i==1 ? WaterPlants.near : plantQuads;
                }
                if (i == 0 && jets > 0) {
                    pass.setUniform("WaterMesh", streams.currentBuffer());
                    pass.drawIndexed(jets * 6, 1, 0, 0, 0);
                    faces += jets;
                }
                if (i == 0 && SPRAY.count() > 0) {
                    pass.setUniform("WaterMesh", drops.currentBuffer());
                    pass.drawIndexed(SPRAY.count() * 6, 1, 0, 0, 0);
                }
            }
        }
        frames++;
    }

    private static void writeFrame(RenderLevelStageEvent.AfterLevel event, float partial) {
        var state = event.getLevelRenderState();
        var camera = state.cameraRenderState;
        BlockPos eye = camera.blockPos;
        Vec3 pos = camera.pos;
        var sky = state.skyRenderState;
        var fog = camera.fogData;
        boolean day = Math.cos(sky.sunAngle) >= 0;
        float angle = day ? sky.sunAngle : sky.moonAngle;
        float up = Math.max(0, (float) Math.cos(angle));
        boolean open = sky.skyColor != null && sky.skybox == DimensionType.Skybox.OVERWORLD;
        if (frame == null) frame = new MappableRingBuffer(() -> "Water frame", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, 192);
        frame.rotate();
        try (var mapped = frame.currentBuffer().map(false, true)) {
            ByteBuffer data = mapped.data().order(ByteOrder.nativeOrder());
            new Matrix4f(event.getModelViewMatrix()).get(0, data);
            data.putInt(64, eye.getX()).putInt(68, eye.getY()).putInt(72, eye.getZ()).putInt(76, WaterSurface.BLOCKS);
            FloatBuffer out = data.asFloatBuffer().position(20);
            out.put((float) (eye.getX() - pos.x)).put((float) (eye.getY() - pos.y)).put((float) (eye.getZ() - pos.z)).put((ticks + partial) / 20);
            out.put(WAVES.x() - eye.getX()).put(WAVES.y() - eye.getY()).put(WAVES.z() - eye.getZ()).put(WaterCompute.running() ? 2 : WAVES.moving() ? partial : -1);
            out.put((float) -Math.sin(angle)).put(up).put(open ? (day ? 1 : 0.12f) * sky.rainBrightness * Math.min(up * 6, 1) : 0)
                    .put(RenderSystem.getDevice().getDeviceInfo().isZZeroToOne() ? 1 : 0);
            out.put(open ? sky.skyColor.x() : 0).put(open ? sky.skyColor.y() : 0).put(open ? sky.skyColor.z() : 0).put(open ? 1 : 0);
            out.put(fog.color.x).put(fog.color.y).put(fog.color.z).put(camera.fogType == FogType.WATER ? 1 : 0);
            out.put(fog.environmentalStart).put(fog.environmentalEnd).put(fog.renderDistanceStart).put(fog.renderDistanceEnd);
            out.put(physicsbruhh.SeaWeather.strength(world,partial)).put(physicsbruhh.SeaWeather.time(world,partial))
                    .put(WaterLab.flood==null ? 0 : 1).put(0);
        }
    }
}

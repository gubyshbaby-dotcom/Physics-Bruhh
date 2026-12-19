package physicsbruhh.client;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import physicsbruhh.WaterForces;
import static physicsbruhh.client.FluidLab.label;
import physicsbruhh.sim.NativeWater;
import physicsbruhh.sim.WaterJet;

/** Local experiments and the visual counterpart of operator-created world effects. */
final class WaterLab {
    private static final String[] TOOLS = {"jet", "pair", "vortex", "surge"};
    private record Jet(double x, double y, double z, float vx, float vy, float vz) {}
    private record Field(double x, double z, float radius, float power, float dx, float dz, boolean wave,
                         int born, boolean fired, float depth) {
        Field(double x, double z, float radius, float power, float dx, float dz, boolean wave) {
            this(x,z,radius,power,dx,dz,wave,WaterClient.ticks,false,0);
        }
        Field consumed() {return new Field(x,z,radius,power,dx,dz,wave,born,true,depth);}
    }
    private record Action(int jets, boolean field) {}
    private static final ArrayList<Jet> jets = new ArrayList<>();
    private static final ArrayList<Field> fields = new ArrayList<>();
    private static final ArrayList<Action> history = new ArrayList<>();
    private static final Jet[] nearby = new Jet[8];
    private static final double[][] settings = {
            {6, 6, 1, 0, 15}, {6, 7, 1.2, 0, 12}, {6, 2.7, 4, 1, 0}, {8, 1.2, 7, 0, 0}
    };
    private static int tool;
    private static Field server;
    static FloodSurface flood;
    private static int remaining;
    private static boolean world;
    private static String notice = "";

    static void open() { world = false; notice = ""; FluidLab.open(0); }

    static void tick(Minecraft mc) {
        FluidLab.tick(mc);
        if (server != null && !mc.isPaused() && --remaining <= 0) endEffect();
    }

    static void onEffect(WaterForces.Effect effect) {
        remaining = effect.ticks();
        if (remaining == 0) { endEffect(); return; }
        boolean wave = effect.x() != 0 || effect.z() != 0;
        flood = wave ? new FloodSurface(effect) : null;
        WaterClient.remap = true;
        WaterCompute.clearField();
        // The tall part of a world wave is already present as water blocks.
        server = new Field(effect.origin().getX()+0.5, effect.origin().getZ()+0.5, effect.radius(),
                wave ? Math.min(0.65f, effect.power()*0.15f) : effect.power(), effect.x(), effect.z(), wave);
    }

    private static void endEffect() {
        server = null;
        flood = null;
        WaterClient.remap = true;
        WaterCompute.clearField();
    }

    static void reset() {
        FlipLab.reset();
        clear();
        server = null;
        flood = null;
        world = false;
    }

    static void clear() {
        java.util.Arrays.fill(nearby, null);
        jets.clear(); fields.clear(); history.clear();
        WaterCompute.clearField();
    }

    static boolean hasFields() { return !fields.isEmpty() || server != null; }

    static int writeFields(FloatBuffer out, int x, int z) {
        int n = 0;
        if (server != null && !server.fired) {
            Field f = server;
            out.put((float) (f.x-x)).put((float) (f.z-z)).put(f.radius).put(f.power);
            out.put(f.dx).put(f.dz).put(f.wave ? 1 : 0).put(0);
            n++;
            if (f.wave) server = f.consumed();
        }
        for (int i = 0; i < fields.size() && n < 8; i++) {
            Field f = fields.get(i);
            if (f.fired) continue;
            out.put((float) (f.x - x)).put((float) (f.z - z)).put(f.radius).put(f.power);
            out.put(f.dx).put(f.dz).put(f.wave ? 1 : 0).put(0);
            n++;
            if (f.wave) fields.set(i, f.consumed());
        }
        return n;
    }

    // Keep the forcing history independently of the GPU's one-shot injection.
    // Preview and world whirlpools use the same local coordinates as water.comp.
    static void plantForces(FloatBuffer out, int x, int z) {
        for (int i=-1; i<fields.size(); i++) {
            Field f = i<0 ? server : fields.get(i);
            if (f == null) continue;
            float age = (WaterClient.ticks-f.born)*0.05f;
            boolean worldWave = i<0 && f.wave;
            if (f.wave && !worldWave && age>7) continue;
            float power = f.power;
            float distance = 0;
            if (f.wave && !worldWave) {
                // Use the same initial depth and pulse as water.comp without
                // reading the GPU back. Travel speed c and drift u differ.
                distance = age*(float)Math.sqrt(9.81*f.depth);
                power *= (float)Math.sqrt(9.81/Math.max(0.35,f.depth));
            }
            out.put((float)(f.x-x)).put((float)(f.z-z)).put(f.radius).put(power);
            out.put(f.dx).put(f.dz).put(worldWave ? flood.seaLevel() : distance).put(worldWave ? 2 : f.wave ? 1 : 0);
        }
    }

    static int countJets(BlockPos eye, int limit) {
        int n = 0;
        for (var j : jets) {
            if (n == limit) break;
            if (eye.distToCenterSqr(j.x, j.y, j.z) < 16 * 16) nearby[n++] = j;
        }
        return n;
    }

    static void emit(int count, BlockPos eye, NativeWater rust, WaterJet fallback, int amount) {
        for (int i = 0; i < count; i++) {
            Jet j = nearby[i];
            if (rust != null) rust.emit((float) (j.x - eye.getX()), (float) (j.y - eye.getY()),
                    (float) (j.z - eye.getZ()), j.vx, j.vy, j.vz);
            else fallback.emit(j.x, j.y, j.z, j.vx, j.vy, j.vz, amount);
        }
    }

    private static void undo() {
        if (history.isEmpty()) return;
        Action a = history.removeLast();
        if (a.field) { fields.removeLast(); WaterCompute.clearField(); }
        for (int i = 0; i < a.jets; i++) jets.removeLast();
        notice = "";
    }

    private static void apply() {
        var player = Minecraft.getInstance().player;
        if (player != null && world && tool >= 2) {
            double[] v = settings[tool];
            player.connection.sendCommand(String.format(Locale.ROOT, "waterforce %s %.1f %.1f %.1f %.1f",
                    TOOLS[tool], v[0], v[2], v[1], v[3]));
            Minecraft.getInstance().gui.setScreen(null);
            world = false;
            return;
        }
        if (player == null || !WaterClient.active) { notice = "disabled"; return; }
        double[] s = settings[tool];
        double yaw = Math.toRadians(player.getYRot());
        double x = player.getX() - Math.sin(yaw) * s[0], z = player.getZ() + Math.cos(yaw) * s[0];
        double level = WaterClient.WAVES.level(x, z);
        boolean water = Double.isFinite(level);
        if (!water) level = player.getY();
        notice = "";
        if (tool < 2) {
            int n = tool + 1;
            if (jets.size() + n > 8) { notice = "limit"; return; }
            double direction = yaw + Math.toRadians(s[3] + (n == 2 ? 90 : 0));
            float dx = (float) -Math.sin(direction), dz = (float) Math.cos(direction);
            double angle = Math.toRadians(s[4]);
            float h = (float) (s[1] * Math.cos(angle)), v = (float) (s[1] * Math.sin(angle));
            for (int i = 0; i < n; i++) {
                int sign = i == 0 ? 1 : -1;
                float back = n == 2 ? sign * 2.0f : 0;
                jets.add(new Jet(x - dx * back, level + s[2], z - dz * back, dx*h*sign, v, dz*h*sign));
            }
            history.add(new Action(n, false));
        } else {
            if (!water) { notice = "dry"; return; }
            if (WaterCompute.unavailable() || !GasComputeHost.possible()) { notice = "unsupported"; return; }
            if (fields.size() >= 8) { notice = "limit"; return; }
            double direction = yaw + Math.toRadians(s[3]);
            float strength = (float) (s[1] * (tool == 2 && s[3] < 0 ? -1 : 1));
            float depth = tool == 3 ? WaterCompute.depthByte(new BlockPos.MutableBlockPos(),
                    (int)Math.floor(x), (int)Math.floor(z), (float)level)/40f : 0;
            fields.add(new Field(x, z, (float) s[2], strength, (float) Math.sin(direction),
                    (float) -Math.cos(direction), tool == 3, WaterClient.ticks, false, depth));
            history.add(new Action(0, true));
        }
    }

    static void panel(FluidLab ui) {
        if (!world && tool == 3) {
            if (settings[3][1] > 1.8) settings[3][1] = 1.2;
            if (settings[3][2] > 11) settings[3][2] = 7;
        }
        for (int i = 0; i < TOOLS.length; i++) {
            int selected = i;
            ui.button(TOOLS[i], i%2, 1+i/2, 2, i == tool, () -> {
                world = false;
                tool = selected;
                notice = "";
                FluidLab.open(0);
            });
        }
        double[] s = settings[tool];
        ui.slider("distance", s, 0, 2, 11, 3);
        if (tool < 2) {
            ui.slider("speed", s, 1, 1, 12, 4);
            ui.slider("height", s, 2, 0.3, 6, 5);
            ui.slider("heading", s, 3, -180, 180, 6);
            ui.slider("pitch", s, 4, -80, 90, 7);
        } else {
            ui.slider(tool == 2 ? "strength" : "amplitude", s, 1, 0.2, tool == 2 ? 3.8 : world ? 9 : 1.8, 4);
            ui.slider("radius", s, 2, 1.5, world && tool == 3 ? 16 : 11, 5);
            if (tool == 2) ui.button(s[3] > 0 ? "clockwise" : "reverse", 6,
                    () -> { s[3] *= -1; FluidLab.open(0); });
            else ui.slider("heading", s, 3, -180, 180, 6);
            ui.button(world ? "world" : "preview", 7, () -> {
                world = !world;
                notice = "";
                if (tool == 3) { s[1] = world ? 7.5 : 1.2; s[2] = world ? 11 : 7; }
                FluidLab.open(0);
            });
        }
        ui.button(world ? "launch" : "apply", 8, WaterLab::apply);
        if (world) {
            ui.button("stop", 9, () -> {
                Minecraft.getInstance().player.connection.sendCommand("waterforce stop");
                open();
            });
        } else {
            ui.button("undo", 0, 9, 2, false, WaterLab::undo);
            ui.button("clear", 1, 9, 2, false, () -> { clear(); notice = ""; });
        }
        ui.status = () -> {
            if (world) return label(tool == 3 ? "danger" : "pull");
            if (!notice.isEmpty()) return label(notice);
            if (tool >= 2 && WaterCompute.unavailable()) return label("unsupported");
            return label("status", jets.size(), fields.size());
        };
    }
}

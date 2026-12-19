package physicsbruhh.client;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import physicsbruhh.sim.NativeWater;
import physicsbruhh.sim.WaterJet;

/** Non-pausing, client-local fluid experiments. No commands are sent to a server. */
final class WaterLab extends Screen {
    private static final String[] TOOLS = {"jet", "pair", "vortex", "surge"};
    private record Jet(double x, double y, double z, float vx, float vy, float vz) {}
    private record Field(double x, double z, float radius, float power, float dx, float dz, boolean wave) {}
    private record Action(int jets, boolean field) {}
    private static final ArrayList<Jet> jets = new ArrayList<>();
    private static final ArrayList<Field> fields = new ArrayList<>();
    private static final ArrayList<Action> history = new ArrayList<>();
    private static final Jet[] nearby = new Jet[8];
    private static final double[][] settings = {
            {6, 6, 1, 0, 15}, {6, 7, 1.2, 0, 12}, {6, 2.7, 4, 1, 0}, {8, 1.2, 7, 0, 0}
    };
    private static int tool;
    private static boolean pending;
    private int left, top, wide, row;
    private String notice = "";

    private static Component label(String key, Object... args) {
        return Component.translatable("waterlab.physicsbruhh." + key, args);
    }

    WaterLab() { super(label("title")); }

    static void open() { pending = true; }

    static void tick(Minecraft mc) {
        if (!pending || mc.level == null || mc.player == null) return;
        pending = false;
        if ("off".equals(WaterClient.choice)) WaterClient.choice = "on";
        mc.gui.setScreen(new WaterLab());
    }

    static void clear() {
        java.util.Arrays.fill(nearby, null);
        jets.clear(); fields.clear(); history.clear();
        WaterCompute.clearField();
    }

    static boolean hasFields() { return !fields.isEmpty(); }

    static int writeFields(FloatBuffer out, int x, int z) {
        int n = 0;
        for (Field f : fields) {
            if (f.wave && f.power == 0) continue;
            out.put((float) (f.x - x)).put((float) (f.z - z)).put(f.radius).put(f.power);
            out.put(f.dx).put(f.dz).put(f.wave ? 1 : 0).put(0);
            n++;
        }
        // The travelling front is an initial condition. Vortices are sustained forces.
        for (int i = 0; i < fields.size(); i++) {
            var f = fields.get(i);
            if (f.wave && f.power != 0) fields.set(i, new Field(f.x, f.z, f.radius, 0, f.dx, f.dz, true));
        }
        return n;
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

    private void undo() {
        if (history.isEmpty()) return;
        Action a = history.removeLast();
        if (a.field) { fields.removeLast(); WaterCompute.clearField(); }
        for (int i = 0; i < a.jets; i++) jets.removeLast();
        notice = "";
    }

    private void apply() {
        var player = minecraft.player;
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
            fields.add(new Field(x, z, (float) s[2], strength, (float) Math.sin(direction),
                    (float) -Math.cos(direction), tool == 3));
            history.add(new Action(0, true));
        }
    }

    private void button(String name, int col, int line, int columns, Runnable action) {
        int w = wide / columns;
        var b = Button.builder(label(name), btn -> action.run())
                .bounds(left + col * w, top + line * row, w - 2, row - 2).build();
        addRenderableWidget(b);
        if (name.equals(TOOLS[tool])) b.active = false;
    }

    private void slider(String name, int index, double min, double max, int line) {
        double[] values = settings[tool];
        addRenderableWidget(new AbstractSliderButton(left, top + row * line, wide - 2, row - 2,
                Component.empty(), (values[index] - min) / (max - min)) {
            { updateMessage(); }
            @Override protected void updateMessage() {
                setMessage(label(name, String.format(Locale.ROOT, "%.1f", values[index])));
            }
            @Override protected void applyValue() { values[index] = Math.round((min + value * (max - min)) * 10) / 10.0; }
        });
    }

    @Override protected void init() {
        wide = Math.min(186, Math.max(136, width / 3));
        row = Math.clamp((height - 41) / 10, 13, 21);
        left = width - wide - 8;
        top = (height - 10 * row) / 2;
        for (int i = 0; i < TOOLS.length; i++) {
            int selected = i;
            button(TOOLS[i], i % 2, i / 2, 2, () -> { tool = selected; notice = ""; rebuildWidgets(); });
        }
        slider("distance", 0, 2, 11, 2);
        if (tool < 2) {
            slider("speed", 1, 1, 12, 3);
            slider("height", 2, 0.3, 6, 4);
            slider("heading", 3, -180, 180, 5);
            slider("pitch", 4, -80, 90, 6);
        } else {
            slider(tool == 2 ? "strength" : "amplitude", 1, 0.2, tool == 2 ? 3.8 : 1.8, 3);
            slider("radius", 2, 1.5, 11, 4);
            if (tool == 2) button(settings[2][3] > 0 ? "clockwise" : "reverse", 0, 5, 1,
                    () -> { settings[2][3] *= -1; rebuildWidgets(); });
            else slider("heading", 3, -180, 180, 5);
        }
        button("apply", 0, 7, 1, this::apply);
        button("undo", 0, 8, 2, this::undo);
        button("clear", 1, 8, 2, () -> { clear(); notice = ""; });
        button("close", 0, 9, 1, this::onClose);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void extractBackground(GuiGraphicsExtractor g, int x, int y, float t) {}
    @Override public void extractRenderState(GuiGraphicsExtractor g, int x, int y, float t) {
        int bottom = top + row * 10;
        g.fill(left-5, top-16, left+wide+3, bottom+15, 0xE50D1B27);
        g.fill(left-5, top-16, left-3, bottom+15, 0xFF40D7CB);
        g.text(font, title, left, top-12, 0xFFE6FAFF);
        if (tool >= 2) g.centeredText(font, "Compute   256 × 256", left+wide/2, top+row*6+2, 0xFF65E2D8);
        if (WaterCompute.unavailable() && tool >= 2) notice = "unsupported";
        Component msg = notice.isEmpty() ? label("status", jets.size(), fields.size()) : label(notice);
        g.text(font, msg, left, bottom+2, notice.isEmpty() ? 0xFF97E8DE : 0xFFFFB484);
        super.extractRenderState(g, x, y, t);
    }
}

package physicsbruhh.client;

import java.util.ArrayList;
import java.util.Locale;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;

/** One form definition shared by LDLib2 and the lightweight client without LDLib2. */
final class FluidLab {
    private static final String[] TABS = {"water", "fire", "lava", "flip"};
    private static final int[] ACCENT = {0xFF61E4D6, 0xFFFFB771, 0xFFFF8457, 0xFF80D5FF};
    private static int pending = -1;
    final int page;
    final Component title;
    int left, top, wide, row;
    Supplier<Component> status = Component::empty;
    record Action(String key, int col, int line, int columns, boolean selected, Runnable run) {}
    record Setting(String key, double[] values, int index, double min, double max, int line) {
        float value() { return (float) values[index]; }
        void set(double v) { values[index] = Math.round(Math.clamp(v, min, max)*10)/10.0; }
        Component caption() { return label(key, String.format(Locale.ROOT, "%.1f", value())); }
    }
    final ArrayList<Action> actions = new ArrayList<>();
    final ArrayList<Setting> settings = new ArrayList<>();

    static Component label(String key, Object... args) {
        return Component.translatable("waterlab.physicsbruhh." + key, args);
    }
    static void open(int page) { pending = page; }

    static void tick(Minecraft mc) {
        if (pending < 0 || mc.level == null || mc.player == null) return;
        int page = pending;
        pending = -1;
        if ((page == 0 || page == 3) && "off".equals(WaterClient.choice)) WaterClient.choice = "on";
        if (page == 2) LavaClient.chosen = true;
        FluidLab ui = new FluidLab(page);
        mc.gui.setScreen(ModList.get().isLoaded("ldlib2") ? LDFluidScreen.create(ui) : new BasicScreen(ui));
    }

    private FluidLab(int page) {
        this.page = page;
        title = label("lab");
        for (int i = 0; i < TABS.length; i++) {
            int tab = i;
            button(TABS[i], i, 0, TABS.length, page == i, () -> {
                if (tab == 0) WaterLab.open(); else open(tab);
            });
        }
        switch (page) {
            case 0 -> WaterLab.panel(this);
            case 1 -> FireLab.panel(this);
            case 2 -> LavaLab.panel(this);
            case 3 -> FlipLab.panel(this);
        }
        button("close", 10, () -> Minecraft.getInstance().gui.setScreen(null));
    }

    void button(String key, int col, int line, int cols, boolean selected, Runnable run) {
        actions.add(new Action(key, col, line, cols, selected, run));
    }
    void button(String key, int line, Runnable run) { button(key, 0, line, 1, false, run); }
    void slider(String key, double[] v, int i, double min, double max, int line) {
        settings.add(new Setting(key, v, i, min, max, line));
    }

    void resize(int width, int height) {
        wide = Math.clamp(width / 3, 172, 214);
        row = Math.clamp((height - 36) / 11, 15, 23);
        left = width - wide - 8;
        top = (height - 11 * row) / 2;
    }
    void background(GuiGraphicsExtractor g) {
        var font = Minecraft.getInstance().font;
        int bottom = top + row * 11;
        g.fill(left-6, top-15, left+wide+3, bottom+14, 0xEC101C26);
        g.fill(left-6, top-15, left-4, bottom+14, ACCENT[page]);
        g.text(font, title, left, top-11, 0xFFE6FAFF);
        g.text(font, status.get(), left, bottom+2, ACCENT[page]);
    }

    private static final class BasicScreen extends Screen {
        final FluidLab ui;
        BasicScreen(FluidLab ui) { super(ui.title); this.ui = ui; }
        @Override public boolean isPauseScreen() { return false; }
        @Override public void extractBackground(GuiGraphicsExtractor g, int x, int y, float t) {}
        @Override public void extractRenderState(GuiGraphicsExtractor g, int x, int y, float t) {
            ui.background(g);
            super.extractRenderState(g, x, y, t);
        }
        @Override protected void init() {
            ui.resize(width, height);
            for (Action a : ui.actions) {
                int w = ui.wide/a.columns;
                var b = Button.builder(label(a.key), btn -> a.run.run())
                        .bounds(ui.left + a.col*w, ui.top + a.line*ui.row, w-2, ui.row-2).build();
                b.active = !a.selected;
                addRenderableWidget(b);
            }
            for (Setting s : ui.settings) {
                addRenderableWidget(new AbstractSliderButton(ui.left, ui.top + ui.row*s.line, ui.wide-2,
                        ui.row-2, s.caption(), (s.value()-s.min)/(s.max-s.min)) {
                    @Override protected void updateMessage() { setMessage(s.caption()); }
                    @Override protected void applyValue() { s.set(s.min + value*(s.max-s.min)); }
                });
            }
        }
    }
}

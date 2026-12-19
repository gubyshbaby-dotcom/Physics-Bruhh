package physicsbruhh.client;

import com.lowdragmc.lowdraglib2.gui.holder.ModularUIScreen;
import com.lowdragmc.lowdraglib2.gui.ui.ModularUI;
import com.lowdragmc.lowdraglib2.gui.ui.UI;
import com.lowdragmc.lowdraglib2.gui.ui.UIElement;
import com.lowdragmc.lowdraglib2.gui.ui.elements.Button;
import com.lowdragmc.lowdraglib2.gui.ui.elements.Slider;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;

/** Kept in a separate class so the optional library is never linked on a plain client. */
final class LDFluidScreen {
    static Screen create(FluidLab ui) {
        var root = new UIElement().layout(l -> l.widthPercent(100).heightPercent(100));
        return new ModularUIScreen(new ModularUI(UI.of(root)), ui.title) {
            @Override public void init() {
                ui.resize(width, height);
                root.clearAllChildren();
                for (var a : ui.actions) {
                    int w = ui.wide/a.columns();
                    var b = new Button();
                    var text = FluidLab.label(a.key());
                    b.setText(a.selected() ? text.copy().withColor(0x76E7D7) : text);
                    b.setOnClick(e -> a.run().run());
                    b.setActive(!a.selected());
                    b.setId(a.key()).lss("position", "absolute").layout(l -> l
                            .left(ui.left + a.col()*w).top(ui.top + ui.row*a.line()).width(w-2).height(ui.row-2));
                    root.addChild(b);
                }
                for (var s : ui.settings) {
                    var slider = new Slider.Horizontal().setRange((float)s.min(), (float)s.max())
                            .setValue(s.value()).setOnValueChanged(v -> s.set(v));
                    slider.setId(s.key()).lss("position", "absolute").layout(l -> l
                            .left(ui.left+2).top(ui.top+ui.row*(s.line()+1)-8).width(ui.wide-6).height(7));
                    root.addChild(slider);
                }
                super.init();
            }

            @Override public void extractRenderState(GuiGraphicsExtractor g, int x, int y, float t) {
                ui.background(g);
                for (var s : ui.settings) g.text(font, s.caption(), ui.left+2, ui.top+ui.row*s.line(), 0xFFE3F2F9);
                super.extractRenderState(g, x, y, t);
            }
        };
    }
}

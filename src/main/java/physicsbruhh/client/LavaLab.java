package physicsbruhh.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import static physicsbruhh.client.FluidLab.label;

/** Live material controls and a local impulse on the actual lava pool. */
final class LavaLab {
    private static final double[] DEFAULT = {1, 1, 1, 1, 6, 1.5, 2.5};
    private static final double[] values = DEFAULT.clone();
    private static String notice = "";

    static float heat() { return (float)values[0]; }
    static float cooling() { return (float)values[1]; }
    static float viscosity() { return (float)values[2]; }
    static float bubbles() { return (float)values[3]; }

    private static void pulse() {
        var mc = Minecraft.getInstance();
        var p = mc.player;
        if (p == null || mc.level == null || !LavaClient.active) { notice = "noLava"; return; }
        double yaw = Math.toRadians(p.getYRot());
        double x = p.getX() - values[4]*Math.sin(yaw), z = p.getZ() + values[4]*Math.cos(yaw);
        for (int y = p.getBlockY()+6; y >= p.getBlockY()-16; y--) {
            BlockPos pos = BlockPos.containing(x, y, z);
            if (!mc.level.getFluidState(pos).is(FluidTags.LAVA) || !mc.level.getBlockState(pos.above()).isAir()) continue;
            LavaWaves.push(x, z, (float)values[5], (float)values[6]);
            notice = "heated";
            return;
        }
        notice = "noLava";
    }

    static void panel(FluidLab ui) {
        ui.slider("temperature", values, 0, 0.5, 1.5, 1);
        ui.slider("cool", values, 1, 0.2, 3, 2);
        ui.slider("viscosity", values, 2, 0.3, 3, 3);
        ui.slider("bubbles", values, 3, 0, 4, 4);
        ui.slider("distance", values, 4, 2, 14, 5);
        ui.slider("radius", values, 5, 0.5, 4, 6);
        ui.slider("lift", values, 6, -5, 5, 7);
        ui.button("pulse", 8, LavaLab::pulse);
        ui.button("reset", 9, () -> { System.arraycopy(DEFAULT, 0, values, 0, values.length); notice = ""; FluidLab.open(2); });
        ui.status = () -> label(notice.isEmpty() ? "crust" : notice);
    }
}

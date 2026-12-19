package physicsbruhh.client;

import java.util.ArrayList;
import net.minecraft.client.Minecraft;
import static physicsbruhh.client.FluidLab.label;

/** Local emitters in world coordinates are sampled by the same solver as burning mobs. */
final class FireLab {
    record Source(double x, double y, double z, float radius, float fuel, float smoke,
                  float heat, float soul, float vx, float vy, float vz) {}
    static final ArrayList<Source> sources = new ArrayList<>();
    private static final double[] controls = {5, 0.6, 0.8, 8, 1, 1.4, 0};
    private static final ArrayList<Integer> history = new ArrayList<>();
    private static boolean soul, pair;
    private static String notice = "";

    static void clear() { history.clear(); sources.clear(); notice = ""; }

    private static void add() {
        var p = Minecraft.getInstance().player;
        if (p == null || !GasClient.ruleOn || GasClient.broken) { notice = "noFire"; return; }
        if (sources.size() + (pair ? 2 : 1) > 8) { notice = "limit"; return; }
        GasClient.labCompute();
        history.add(sources.size());
        notice = "";
        double yaw = Math.toRadians(p.getYRot());
        double dx = -Math.sin(yaw), dz = Math.cos(yaw);
        double x = p.getX() + controls[0]*dx, z = p.getZ() + controls[0]*dz;
        for (int j = 0; j < (pair ? 2 : 1); j++) {
            double spread = pair ? (j == 0 ? 1.6 : -1.6) : 0;
            double speed = controls[6];
            double ux = pair ? -Math.signum(spread)*dz : dx;
            double uz = pair ? Math.signum(spread)*dx : dz;
            sources.add(new Source(x+spread*dz, p.getY()+controls[1], z-spread*dx,
                    (float)controls[2], (float)controls[3], (float)controls[4], (float)controls[5],
                    soul ? 1 : 0, (float)(ux*speed), 0.6f, (float)(uz*speed)));
        }
    }

    static void panel(FluidLab ui) {
        ui.button(soul ? "soul" : "normal", 0, 1, 2, false, () -> { soul = !soul; FluidLab.open(1); });
        ui.button(pair ? "pair" : "single", 1, 1, 2, false, () -> {
            pair = !pair;
            if (pair && controls[6] == 0) controls[6] = 8;
            FluidLab.open(1);
        });
        ui.slider("distance", controls, 0, 2, 10, 2);
        ui.slider("height", controls, 1, -3, 5, 3);
        ui.slider("radius", controls, 2, 0.3, 2.5, 4);
        ui.slider("fuel", controls, 3, 0, 16, 5);
        ui.slider("smoke", controls, 4, 0, 8, 6);
        ui.slider("heat", controls, 5, 0, 4, 7);
        ui.slider("speed", controls, 6, 0, 16, 8);
        ui.button("apply", 0, 9, 3, false, FireLab::add);
        ui.button("undo", 1, 9, 3, false, () -> {
            if (!history.isEmpty()) sources.subList(history.removeLast(), sources.size()).clear();
            notice = "";
        });
        ui.button("clear", 2, 9, 3, false, FireLab::clear);
        ui.status = () -> {
            if (!notice.isEmpty()) return label(notice);
            if (!sources.isEmpty() && GasClient.whyNotCompute() != null) return label("fallback");
            return label("emitters", sources.size());
        };
    }
}

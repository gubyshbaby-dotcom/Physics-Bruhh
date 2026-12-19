package physicsbruhh.client;

import java.util.ArrayDeque;
import net.minecraft.client.Minecraft;
import physicsbruhh.WaterForces;

import static physicsbruhh.client.FluidLab.label;

/** A finite pour is a group of volume markers. All groups and continuous
 * nozzles in the area use the same three-dimensional pressure solve. */
final class FlipLab {
    private static final double[] controls = {6, 2, 2, 2, 1, 2, 0, 0};
    private static final ArrayDeque<Integer> groups = new ArrayDeque<>();
    private static int sequence;
    private static String notice = "";

    static void reset() { groups.clear(); notice = ""; }

    private static void pour() {
        var p = Minecraft.getInstance().player;
        var sim = WaterClient.rust;
        if (sim == null || p == null || !WaterClient.active) { notice = "flipMissing"; return; }
        var eye = p.blockPosition();
        double yaw = Math.toRadians(p.getYRot());
        double angle = yaw + Math.toRadians(controls[6]);
        double x = p.getX() - Math.sin(yaw)*controls[0];
        double z = p.getZ() + Math.cos(yaw)*controls[0];
        int group = ++sequence;
        int n = sim.volume(eye.getX(), eye.getY(), eye.getZ(), group,
                (float)(x-eye.getX()), (float)(p.getY()+controls[4]-eye.getY()), (float)(z-eye.getZ()),
                (float)controls[1], (float)controls[2], (float)controls[3], (float)angle,
                (float)(-Math.sin(angle)*controls[5]), 0, (float)(Math.cos(angle)*controls[5]), (float)controls[7], 0);
        if (n == 0) { notice = "flipCap"; return; }
        if (groups.size() == 64) groups.removeFirst();
        groups.addLast(group);
        notice = "";
    }

    private static void remove(boolean all) {
        var sim = WaterClient.rust;
        var player = Minecraft.getInstance().player;
        if (sim == null || player == null || (!all && groups.isEmpty())) return;
        var eye = player.blockPosition();
        sim.remove(eye.getX(), eye.getY(), eye.getZ(), all ? 0 : groups.removeLast());
        if (all) reset();
        notice = "";
    }

    static void panel(FluidLab ui) {
        ui.slider("distance", controls, 0, 2, 12, 1);
        ui.slider("width", controls, 1, 0.5, 6, 2);
        ui.slider("height", controls, 2, 0.5, 6, 3);
        ui.slider("length", controls, 3, 0.5, 6, 4);
        ui.slider("elevation", controls, 4, -4, 8, 5);
        ui.slider("speed", controls, 5, 0, 12, 6);
        ui.slider("heading", controls, 6, -180, 180, 7);
        ui.slider("spin", controls, 7, -4, 4, 8);
        ui.button("pour", 0, 9, 3, false, FlipLab::pour);
        ui.button("undo", 1, 9, 3, false, () -> remove(false));
        ui.button("clear", 2, 9, 3, false, () -> remove(true));
        ui.status = () -> {
            var sim = WaterClient.rust;
            if (sim == null) return label("flipMissing");
            if (!notice.isEmpty()) return label(notice);
            return label("flipCount", sim.particles(), sim.activeCells());
        };
    }

    /** Lift the overturning part of the wave off the server's column grid.
     * Its particles then travel freely until they fall into the sea or hit land. */
    static boolean crest(WaterForces.Effect e, int x, int y, int z, float surface) {
        var sim = WaterClient.rust;
        var player = Minecraft.getInstance().player;
        if (sim == null || player == null || !player.blockPosition().closerThan(e.origin(), 22)) return false;
        var eye = player.blockPosition();
        float speed = (float)Math.sqrt(9.81*(surface+1.5));
        float h = Math.min(0.44f, surface*0.088f);
        int n = sim.volume(eye.getX(), eye.getY(), eye.getZ(), -1,
                x-eye.getX()+0.5f, y-eye.getY()+surface-0.8f*h,
                z-eye.getZ()+0.5f, 1.04f, h, 0.34f,
                (float)Math.atan2(-e.x(), e.z()), e.x()*speed, 0.075f*speed, e.z()*speed, 0, 0.23f);
        if (n>0) WaterClient.SPRAY.breaker(x+0.5,y+(double)surface,z+0.5,e.x(),e.z(),speed);
        return n>0;
    }
}

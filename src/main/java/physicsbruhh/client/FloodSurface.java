package physicsbruhh.client;

import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import physicsbruhh.sim.NativeFlood;

/** Reconstruct a continuous crest from the same section snapshots used for drawing.
 * The column heights of neighbouring wet blocks meet at a common vertex. No new
 * chunks or per-frame network snapshots are needed for this pass. */
final class FloodSurface {
    private static final int WIDTH = NativeFlood.SIZE + 2;
    private static final int[] DX = {0, 0, 1, 1}, DZ = {0, 1, 1, 0};
    private static final int[] SIDE = {0, 0, -1, 1, -WIDTH, WIDTH};
    private final float[] height = new float[WIDTH*WIDTH];
    private final int[] blocks = new int[WIDTH*WIDTH];
    private final int x0, y0, z0;

    FloodSurface(BlockPos origin) {
        x0 = origin.getX() - WIDTH/2;
        y0 = origin.getY();
        z0 = origin.getZ() - WIDTH/2;
    }

    boolean contains(BlockPos p) {
        return index(p.getX(), p.getZ()) >= 0 && p.getY() > y0 && p.getY() <= y0+6;
    }

    private int index(int x, int z) {
        x -= x0;
        z -= z0;
        if (x < 1 || x >= WIDTH-1 || z < 1 || z >= WIDTH-1) return -1;
        return x + z*WIDTH;
    }

    private int column(WaterDraw.Section s, int bits) {
        return index(s.x+(bits & 15), s.z+((bits >> 4) & 15));
    }

    void join(List<WaterDraw.Section> sections) {
        Arrays.fill(height, 0);
        Arrays.fill(blocks, -1);
        for (var s : sections) {
            float[] data = s.visible;
            for (int i = 0; i < data.length; i += 8) {
                int bits = (int)data[i];
                if ((bits & 0x700) != 0) continue;
                int y = s.y+(bits >> 11)-y0;
                if (y < 0 || y > 6 || y > 0 && data[i+2] < 256) continue;
                int k = column(s, bits);
                if (k < 0 || y < blocks[k]) continue;
                blocks[k] = y;
                float h = 0;
                for (int c = 0; c < 4; c++) h += WaterMesh.height(data, i, c)*0.25f;
                height[k] = h + s.y - y0;
            }
        }
        for (var s : sections) smooth(s);
    }

    private float corner(int k, int c) {
        int a = k + DX[c] + DZ[c]*WIDTH;
        float sum = 0;
        int n = 0;
        for (int v = 0; v < 4; v++) {
            int b = a - DX[v] - DZ[v]*WIDTH;
            if (blocks[b] >= 0) { sum += height[b]; n++; }
        }
        return sum / n;
    }

    private void smooth(WaterDraw.Section s) {
        float[] data = s.visible, out = null;
        int n = 0;
        for (int i = 0; i < data.length; i += 8) {
            int bits = (int)data[i], kind = bits >> 8 & 7;
            int k = column(s, bits), y = s.y+(bits >> 11)-y0;
            boolean wet = k >= 0 && y >= 0 && y <= blocks[k] && kind != 1;
            boolean shared = wet && kind >= 2 && blocks[k+SIDE[kind]] >= 0;
            boolean top = wet && y == blocks[k];
            if (out == null && (top || shared)) out = Arrays.copyOf(data, data.length);
            if (shared) continue;
            if (out != null) {
                System.arraycopy(data, i, out, n, 8);
                if (top) {
                    // Bit 9 of the light field selects signed offsets in [-4,4].
                    out[n+2] = (int)data[i+2] | 512;
                    for (int c = 0; c < 4; c++) {
                        float h = kind == 0 || c < 2 ? corner(k, WaterMesh.CORNERS[kind][c]) - y : 0;
                        int value = Math.clamp(Math.round(h*511)+2048, 0, 4095);
                        out[n+4+c] = ((int)data[i+4+c] & ~4095) | value;
                    }
                }
            }
            n += 8;
        }
        if (out != null) s.replace(n == out.length ? out : Arrays.copyOf(out, n));
    }
}

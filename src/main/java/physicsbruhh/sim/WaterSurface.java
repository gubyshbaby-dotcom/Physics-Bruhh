package physicsbruhh.sim;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Local free-surface disturbances, in blocks and seconds. A column holds the surface nearest the
 * eye. The grid moves in whole blocks, carrying the overlapping waves with it. Height is measured
 * from the game's surface, so standing water costs nothing to integrate until something hits it.
 */
public final class WaterSurface {
    public static final int BLOCKS = 32, CELLS = 4, N = BLOCKS * CELLS;
    private static final float DRY = Float.NEGATIVE_INFINITY;
    private static final float DT = 1f / 40, SPEED = 4.2f;
    private static final float ACCEL = SPEED * SPEED * CELLS * CELLS * DT;
    private static final int COUNT = N * N;

    private final float[] rest = new float[BLOCKS * BLOCKS];
    private final float[] next = new float[rest.length];
    private final float[] driftX = new float[rest.length], driftZ = new float[rest.length];
    private final float[] transported = new float[COUNT];
    private final byte[] links = new byte[COUNT];
    private final float[] h = new float[COUNT], old = new float[COUNT], velocity = new float[COUNT], foam = new float[COUNT];
    private int x0, z0, eyeY, ticksLeft, columns;

    public interface Driver { void push(double x, double z, float radius, float speed); }
    private Driver driver;
    public void driver(Driver next) {
        driver = next;
        sleep();
    }
    public float flow(int i, int j, boolean z) { return (z ? driftZ : driftX)[j * BLOCKS + i]; }
    private NativeWater rust;
    public WaterSurface() { clear(); }
    public void use(NativeWater backend) { rust = backend; clear(); }

    public int x() { return x0; }
    public int z() { return z0; }
    public int y() { return eyeY; }
    public int columns() { return columns; }
    public boolean moving() { return ticksLeft > 0; }

    public void clear() {
        Arrays.fill(rest, DRY);
        columns = 0;
        sleep();
    }

    private void sleep() {
        ticksLeft = 0;
        if (rust != null) rust.resetWaves();
        Arrays.fill(h, 0);
        Arrays.fill(old, 0);
        Arrays.fill(velocity, 0);
        Arrays.fill(foam, 0);
    }

    /** Follow the camera. The caller fills the new map with put(), finishing with commit(). */
    public void begin(int x, int y, int z) {
        int dx = x - x0, dz = z - z0;
        if (Math.abs(dx) >= BLOCKS || Math.abs(dz) >= BLOCKS) {
            clear();
        } else if (rust == null && (dx != 0 || dz != 0)) {
            // In-place copy, starting at the end opposite to the direction of travel.
            int step = dz < 0 ? -1 : 1;
            for (int j = step > 0 ? 0 : BLOCKS - 1; j >= 0 && j < BLOCKS; j += step) {
                int row = j * BLOCKS;
                if (j + dz < 0 || j + dz >= BLOCKS) {
                    Arrays.fill(rest, row, row + BLOCKS, DRY);
                    continue;
                }
                int src = Math.max(dx, 0), dst = Math.max(-dx, 0), width = BLOCKS - Math.abs(dx);
                System.arraycopy(rest, row + dz * BLOCKS + src, rest, row + dst, width);
                Arrays.fill(rest, row, row + dst, DRY);
                Arrays.fill(rest, row + dst + width, row + BLOCKS, DRY);
                if (!moving()) continue;
                for (int k = 0; k < CELLS; k++) {
                    int a = ((j + dz) * CELLS + k) * N + src * CELLS;
                    int b = (j * CELLS + k) * N + dst * CELLS;
                    System.arraycopy(h, a, h, b, width * CELLS);
                    System.arraycopy(old, a, old, b, width * CELLS);
                    System.arraycopy(velocity, a, velocity, b, width * CELLS);
                    System.arraycopy(foam, a, foam, b, width * CELLS);
                }
            }
        }
        x0 = x;
        z0 = z;
        eyeY = y;
        Arrays.fill(next, DRY);
    }

    public void put(int x, float y, int z) { put(x, y, z, 0, 0); }

    public void put(int x, float y, int z, float vx, float vz) {
        int i = x - x0, j = z - z0;
        if (i < 0 || i >= BLOCKS || j < 0 || j >= BLOCKS || Math.abs(y - eyeY) > 24) return;
        int p = j * BLOCKS + i;
        if (Math.abs(y - eyeY) >= Math.abs(next[p] - eyeY)) return;
        next[p] = y;
        driftX[p] = vx * 0.45f;
        driftZ[p] = vz * 0.45f;
    }

    public void withdrawal(int x,int y,int z,int head,float speed) {
        if (rust!=null && x>=x0 && x<x0+BLOCKS && z>=z0 && z<z0+BLOCKS)
            rust.withdrawal(x-x0,z-z0,y+head,head,speed,next,driftX,driftZ);
    }

    /** Zero normal flux at a bank or a drop. Cache the stencil so no neighbour lookups need world data. */
    public void commit() {
        columns = 0;
        if (rust != null) {
            System.arraycopy(next, 0, rest, 0, rest.length);
            for (float h : rest) if (Float.isFinite(h)) columns++;
            rust.map(x0, z0, rest, driftX, driftZ);
            if (columns == 0) sleep();
            return;
        }
        for (int p = 0; p < next.length; p++) {
            float y = next[p];
            int i = p % BLOCKS, j = p / BLOCKS;
            boolean wet = y != DRY, reset = !wet || Math.abs(rest[p] - y) > 0.55f;
            rest[p] = y;
            if (wet) columns++;
            boolean west = i > 0 && Math.abs(next[p - 1] - y) < 0.55f;
            boolean east = i < BLOCKS - 1 && Math.abs(next[p + 1] - y) < 0.55f;
            boolean north = j > 0 && Math.abs(next[p - BLOCKS] - y) < 0.55f;
            boolean south = j < BLOCKS - 1 && Math.abs(next[p + BLOCKS] - y) < 0.55f;
            if (wet) {
                // Transport in cells per tick. The local head gradient accelerates water down a slope.
                float dx = driftX[p] + (west ? next[p - 1] - y : 0) - (east ? next[p + 1] - y : 0);
                float dz = driftZ[p] + (north ? next[p - BLOCKS] - y : 0) - (south ? next[p + BLOCKS] - y : 0);
                float scale = Math.max(1, (Math.abs(dx) + Math.abs(dz)) / 0.85f);
                driftX[p] = dx / scale;
                driftZ[p] = dz / scale;
            }
            for (int v = 0; v < CELLS; v++) for (int u = 0; u < CELLS; u++) {
                int a = (j * CELLS + v) * N + i * CELLS + u;
                if (reset) h[a] = old[a] = velocity[a] = foam[a] = 0;
                links[a] = wet ? (byte) ((u > 0 || west ? 1 : 0) | (u < CELLS - 1 || east ? 2 : 0)
                        | (v > 0 || north ? 4 : 0) | (v < CELLS - 1 || south ? 8 : 0)) : 0;
            }
        }
        if (columns == 0) ticksLeft = 0;
    }

    public float level(double x, double z) {
        int i = (int) Math.floor(x) - x0, j = (int) Math.floor(z) - z0;
        return i < 0 || j < 0 || i >= BLOCKS || j >= BLOCKS ? DRY : rest[j * BLOCKS + i];
    }

    /** A jet entrains bubbles without displacing another volume of water.
     * The compact impulse protocol uses a negative radius for air only. */
    public void aerate(double x,double z,float radius,float dose) {
        if (radius>0 && dose>0) inject(x,z,-Math.min(1f,radius),Math.min(1f,dose));
    }

    /** A depression and a raised rim. The radial kernel integrates to zero on an open sheet. */
    public void push(double x, double z, float radius, float speed) {
        if (radius>0) inject(x,z,radius,speed);
    }

    private void inject(double x,double z,float radius,float speed) {
        float surface = level(x, z);
        if (surface == DRY || speed == 0) return;
        if (driver != null) {
            driver.push(x, z, radius, speed);
            ticksLeft = 120;
            return;
        }
        if (rust != null) {
            rust.push((float) (x - x0), (float) (z - z0), radius, speed);
            ticksLeft = 120;
            return;
        }
        float cx = (float) (x - x0) * CELLS - 0.5f, cz = (float) (z - z0) * CELLS - 0.5f;
        float r = Math.clamp(Math.abs(radius) * CELLS, 1.5f, 10f);
        for (int j = Math.max(0, (int) (cz - r)); j <= Math.min(N - 1, cz + r); j++) {
            for (int i = Math.max(0, (int) (cx - r)); i <= Math.min(N - 1, cx + r); i++) {
                float dx = i - cx, dz = j - cz, q = (dx * dx + dz * dz) / (r * r);
                if (q >= 1 || Math.abs(rest[j / CELLS * BLOCKS + i / CELLS] - surface) >= 0.55f) continue;
                int a = j * N + i;
                float k = (1 - q) * (1 - q);
                if (radius<0) {
                    foam[a]+=(1-foam[a])*speed*k;
                    continue;
                }
                velocity[a] = Math.clamp(velocity[a] + speed * k * (1 - 4 * q), -5f, 5f);
                foam[a] = Math.max(foam[a], Math.min(1, k * Math.max(0, Math.abs(speed) - 0.35f) * 0.55f));
            }
        }
        ticksLeft = 120;
    }

    /** Two symplectic steps per game tick. Courant number 0.42, below the 2-D limit of 1/sqrt(2). */
    public void tick() {
        if (!moving()) return;
        if (--ticksLeft == 0) { sleep(); return; }
        if (driver != null) return;
        if (rust != null) { rust.tick(); return; }
        System.arraycopy(h, 0, old, 0, COUNT);
        for (int step = 0; step < 2; step++) {
            advectFoam();
            for (int a = 0; a < COUNT; a++) {
                int m = links[a];
                if (m == 0) continue;
                float centre = h[a];
                float lap = ((m & 1) != 0 ? h[a - 1] - centre : 0) + ((m & 2) != 0 ? h[a + 1] - centre : 0)
                        + ((m & 4) != 0 ? h[a - N] - centre : 0) + ((m & 8) != 0 ? h[a + N] - centre : 0);
                // A weak restoring term removes residual volume from impulses clipped by a bank.
                velocity[a] = 0.962f * (velocity[a] + ACCEL * lap - DT * 4 * centre);
                float breaking = Math.max(0, -lap * 5 + Math.abs(velocity[a]) * 0.22f - 0.4f);
                foam[a] = Math.min(1, foam[a] * 0.984f + breaking * 0.24f);
            }
            for (int a = 0; a < COUNT; a++) h[a] = Math.clamp(h[a] + DT * velocity[a], -0.22f, 0.22f);
        }
    }

    /** Upwind transport on the same wet stencil as the waves. No foam is sampled across a wall. */
    private void advectFoam() {
        for (int j = 0; j < N; j++) for (int i = 0; i < N; i++) {
            int p = j / CELLS * BLOCKS + i / CELLS, a = j * N + i;
            int m = links[a];
            float dx = driftX[p], dz = driftZ[p], f = foam[a];
            float x = (m & (dx > 0 ? 1 : 2)) == 0 ? f : foam[a + (dx > 0 ? -1 : 1)];
            float z = (m & (dz > 0 ? 4 : 8)) == 0 ? f : foam[a + (dz > 0 ? -N : N)];
            float lap = ((m&1)!=0 ? foam[a-1]-f : 0) + ((m&2)!=0 ? foam[a+1]-f : 0)
                    + ((m&4)!=0 ? foam[a-N]-f : 0) + ((m&8)!=0 ? foam[a+N]-f : 0);
            transported[a] = f + 0.088f*lap + 0.5f*(Math.abs(dx)*(x-f)+Math.abs(dz)*(z-f));
        }
        System.arraycopy(transported, 0, foam, 0, COUNT);
    }

    /** One RGBA8 texture per tick. The last channel identifies the water level for stacked pools. */
    public void write(ByteBuffer out) {
        if (rust != null) { rust.write(eyeY, out); return; }
        out.clear();
        for (int j = 0; j < N; j++) for (int i = 0; i < N; i++) {
            int a = j * N + i;
            float y = rest[j / CELLS * BLOCKS + i / CELLS];
            out.put((byte) (128 + Math.round(512 * old[a]))).put((byte) (128 + Math.round(512 * h[a])))
                    .put((byte) Math.round(255 * foam[a])).put((byte) (y == DRY ? 0 : 128 + Math.round((y - eyeY) * 4)));
        }
        out.flip();
    }
}

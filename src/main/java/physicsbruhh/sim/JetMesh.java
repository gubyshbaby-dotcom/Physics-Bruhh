package physicsbruhh.sim;

import java.util.Arrays;

/**
 * Surface nets on a sparse density field. Splat only the neighbourhood of each particle,
 * then visit just the lattice edges straddling the isovalue. Each crossing owns a quad,
 * each cell a shared, smooth vertex. No volume proportional to camera distance is allocated.
 */
public final class JetMesh {
    public static final int MAX_QUADS = 24000, MAX_VERTICES = 26000;
    private static final int MASK = (1 << 17) - 1, Y = 256, X = 65536;
    private static final float ISO = 0.32f;
    private int[] keys, vertex, wet;
    private float[] density, air;
    private final float[] values = new float[8];
    public final float[] points = new float[MAX_VERTICES * 7];
    public final float[] flow = new float[MAX_VERTICES];
    public final int[] indices = new int[MAX_QUADS * 4];
    public int quads, vertices, x, y, z;
    private int size, used, scale;

    void begin(int ox, int oy, int oz, boolean fast) {
        x = ox; y = oy; z = oz;
        scale = fast ? 4 : 6;
        quads = vertices = size = used = 0;
        if (keys == null) {
            keys = new int[MASK + 1]; vertex = new int[MASK + 1]; wet = new int[65536];
            density = new float[MASK + 1]; air = new float[MASK + 1];
        } else Arrays.fill(keys, 0);
    }

    private int index(int key) {
        int i = (key * 0x9e3779b9) >>> 15;
        while (keys[i] != 0 && keys[i] != key) i = (i + 1) & MASK;
        return i;
    }

    private int cell(int key) {
        int i = index(key);
        if (keys[i] == 0) {
            keys[i] = key;
            density[i] = air[i] = 0;
            vertex[i] = -1;
            used++;
        }
        return i;
    }

    void add(double wx, double wy, double wz, float foam) {
        float a = (float) (wx - x) * scale + 128, b = (float) (wy - y) * scale + 128, c = (float) (wz - z) * scale + 128;
        if (a < 6 || a > 249 || b < 6 || b > 249 || c < 6 || c > 249 || used > 64000) return;
        float radius = scale * 0.355f;
        float inv = 1 / (radius * radius);
        for (int i = (int) (a - radius) + 1; i < a + radius; i++) {
            float dx = i - a;
            for (int j = (int) (b - radius) + 1; j < b + radius; j++) {
                float dy = j - b, xy = dx * dx + dy * dy;
                for (int k = (int) (c - radius) + 1; k < c + radius; k++) {
                    float dz = k - c;
                    float w = 1 - (xy + dz * dz) * inv;
                    if (w <= 0) continue;
                    w *= w * w;
                    int slot = cell(i * X + j * Y + k);
                    if (density[slot] < ISO && density[slot] + w >= ISO) wet[size++] = slot;
                    density[slot] += w;
                    air[slot] += w * foam;
                }
            }
        }
    }

    private float sample(int key) {
        int slot = index(key);
        return keys[slot] == 0 ? 0 : density[slot];
    }

    void finish() {
        for (int i = 0; i < size; i++) {
            if (quads + 6 > MAX_QUADS || vertices + 24 > MAX_VERTICES || used > 95000) break;
            int k = keys[wet[i]];
            if (sample(k + X) < ISO) quad(k, Y, 1);
            if (sample(k - X) < ISO) quad(k - X, 1, Y);
            if (sample(k + Y) < ISO) quad(k, 1, X);
            if (sample(k - Y) < ISO) quad(k - Y, X, 1);
            if (sample(k + 1) < ISO) quad(k, X, Y);
            if (sample(k - 1) < ISO) quad(k - 1, Y, X);
        }
    }

    private void quad(int k, int u, int v) {
        int q = quads++ * 4;
        indices[q] = point(k);
        indices[q + 1] = point(k - u);
        indices[q + 2] = point(k - u - v);
        indices[q + 3] = point(k - v);
    }

    private int point(int k) {
        int slot = cell(k);
        if (vertex[slot] >= 0) return vertex[slot];
        float sum = 0, foam = 0;
        for (int i = 0; i < 8; i++) {
            int s = index(k + ((i & 1) * X) + ((i >> 1 & 1) * Y) + (i >> 2));
            if (keys[s] == 0) values[i] = 0;
            else {
                sum += values[i] = density[s];
                foam += air[s];
            }
        }
        float a = 0, b = 0, c = 0, nx = 0, ny = 0, nz = 0;
        int n = 0;
        for (int i = 0; i < 8; i++) {
            float d = values[i];
            nx += (i & 1) == 0 ? d : -d;
            ny += (i & 2) == 0 ? d : -d;
            nz += (i & 4) == 0 ? d : -d;
            for (int axis = 1; axis <= 4; axis *= 2) {
                if ((i & axis) != 0) continue;
                float e = values[i | axis];
                if ((d < ISO) == (e < ISO)) continue;
                float t = (ISO - d) / (e - d);
                a += axis == 1 ? t : i & 1;
                b += axis == 2 ? t : i >> 1 & 1;
                c += axis == 4 ? t : i >> 2;
                n++;
            }
        }
        int p = vertices * 7;
        points[p] = ((k >> 16) - 128 + a / n) / scale;
        points[p + 1] = ((k >> 8 & 255) - 128 + b / n) / scale;
        points[p + 2] = ((k & 255) - 128 + c / n) / scale;
        points[p + 3] = foam / sum;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1e-6f) { ny = 1; len = 1; }
        points[p + 4] = nx / len;
        points[p + 5] = ny / len;
        points[p + 6] = nz / len;
        return vertex[slot] = vertices++;
    }
}

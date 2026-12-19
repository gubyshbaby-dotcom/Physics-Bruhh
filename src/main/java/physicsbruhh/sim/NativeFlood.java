package physicsbruhh.sim;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** Server-owned wet/dry grid. One direct buffer per event and one JNI call per tick. */
public final class NativeFlood {
    public static final int SIZE = 49, HALF = SIZE / 2, COUNT = SIZE * SIZE;
    private static final int STRIDE = 8;
    private final ByteBuffer buffer = ByteBuffer.allocateDirect(COUNT * STRIDE * 4).order(ByteOrder.nativeOrder());
    private final FloatBuffer cells = buffer.asFloatBuffer();

    public void bed(int i, float y) { cells.put(i * STRIDE, y); }
    public void fill(int i, float depth) { cells.put(i * STRIDE + 1, depth); }
    public float bed(int i) { return cells.get(i * STRIDE); }
    public float depth(int i) { return cells.get(i * STRIDE + 1); }
    public float x(int i) { return cells.get(i * STRIDE + 2) / Math.max(0.001f, depth(i)); }
    public float z(int i) { return cells.get(i * STRIDE + 3) / Math.max(0.001f, depth(i)); }
    public float head(int i) { return cells.get(i * STRIDE + 7); }

    public boolean begin(boolean vortex, float radius, float power, float x, float z) {
        return nStep(buffer, vortex ? 2 : 1, radius, power, x, z) == 0;
    }
    public boolean advance() { return nStep(buffer, 0, 0, 0, 0, 0) == 0; }
    private static native int nStep(ByteBuffer buffer, int mode, float radius, float power, float x, float z);
}

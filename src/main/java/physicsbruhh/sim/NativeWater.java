package physicsbruhh.sim;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** A single client-thread Rust water world. Buffers are private, direct and never retained by Rust. */
public final class NativeWater implements AutoCloseable {
    private static ByteBuffer buffer(int floats) {
        return ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder());
    }
    private long handle;
    private final ByteBuffer layout = buffer(3 * 1024), pushes = buffer(4 * 512), pixels = buffer(16384);
    private final FloatBuffer impulses = pushes.asFloatBuffer();
    private final ByteBuffer outlets = buffer(16 * 6);
    private final FloatBuffer sources = outlets.asFloatBuffer();
    private ByteBuffer terrain, result;
    private final ByteBuffer volume = buffer(12);
    private int particles, cells;
    private float divergence, residual;
    public boolean retain;

    public int activeCells() { return cells; }
    public float divergence() { return divergence; }
    public float residual() { return residual; }

    /** Local centre of the base, dimensions, yaw in radians, velocity, angular
     * velocity and lateral crest drop. Negative group is reserved for surf. */
    public int volume(int x, int y, int z, int group, float... params) {
        if (params.length != 12) throw new IllegalArgumentException("Expected 12 volume parameters");
        volume.asFloatBuffer().put(params);
        int counts = check(nVolume(handle, x, y, z, group, volume, false));
        particles = counts >>> 16;
        return counts & 65535;
    }

    public void remove(int x, int y, int z, int group) {
        particles = check(nVolume(handle, x, y, z, group, volume, true)) >>> 16;
        if (particles == 0) { cells = 0; divergence = residual = 0; }
    }

    public NativeWater() {
        if (!NativeSim.available() || (handle = nCreate()) == 0) throw new IllegalStateException(NativeSim.loadMessage());
    }

    private static int check(int result) {
        if (result < 0) throw new IllegalStateException("Rust water error " + result);
        return result;
    }

    void withdrawal(int x,int z,float surface,int head,float speed,float[] levels,float[] dx,float[] dz) {
        var planes=layout.asFloatBuffer();
        planes.put(levels).put(dx).put(dz);
        check(nWithdrawal(layout,x,z,surface,head,speed));
        planes.position(levels.length).get(dx).get(dz);
    }

    private static native int nWithdrawal(ByteBuffer map,int x,int z,float surface,int head,float speed);

    void map(int x, int z, float[] levels, float[] dx, float[] dz) {
        layout.asFloatBuffer().put(levels).put(dx).put(dz);
        check(nMap(handle, x, z, layout));
    }

    void resetWaves() { impulses.clear(); check(nWaves(handle, pushes, -1)); }

    void push(float x, float z, float radius, float strength) {
        if (impulses.hasRemaining()) impulses.put(x).put(z).put(radius).put(strength);
    }

    void tick() {
        check(nWaves(handle, pushes, impulses.position() / 4));
        impulses.clear();
    }

    void write(int eye, ByteBuffer out) {
        check(nWrite(handle, eye, pixels));
        out.clear().put(pixels.clear()).flip();
    }

    public void fringe(ByteBuffer map) { check(nFringe(handle,map)); }
    private static native int nFringe(long h, ByteBuffer map);

    /** Plant seeds and forces are each two vec4s. Output contains a header
     * followed by four vec4s per rendered layer. Rust validates the bounds. */
    public int plants(ByteBuffer in, int seeds, int fields, ByteBuffer out) {
        if (in == out || !in.isDirect() || !out.isDirect() || out.isReadOnly())
            throw new IllegalArgumentException("Expected separate direct plant buffers");
        return check(nPlants(handle,in,seeds,fields,out));
    }

    public int spray(ByteBuffer data) { return check(nSpray(handle,data)); }
    private static native int nSpray(long h,ByteBuffer data);

    public int particles() { return particles; }

    /** Coordinates relative to the integer camera block. */
    public void emit(float x, float y, float z, float vx, float vy, float vz) {
        sources.put(x).put(y).put(z).put(vx).put(vy).put(vz);
    }

    public interface Terrain {
        /** -1 solid, -2 pool, -2-n for n/128 water, 0 air, or a positive offset to a count followed by local AABBs.
         * A negative count prefixes that list with background code and oriented player boxes. */
        int sample(int x, int y, int z, FloatBuffer boxes);
    }

    public void jets(int x, int y, int z, int amount, boolean fast, Terrain world, WaterJet.World sink, JetMesh mesh) {
        if (terrain == null) {
            terrain = buffer(262144);
            result = buffer(6 + 32 * 5 + JetMesh.MAX_QUADS * 4 + JetMesh.MAX_VERTICES * 8);
        }
        int count = sources.position() / 6;
        int n = check(nPrepare(handle, x, y, z, outlets, count, terrain));
        FloatBuffer map = terrain.asFloatBuffer().position(n);
        for (int i = 0; i < n; i++) {
            int k = (int) map.get(i);
            map.put(i, world.sample(x + (k & 63) - 32, y + (k >> 6 & 63) - 32, z + (k >> 12) - 32, map));
        }
        particles = check(nJets(handle, outlets, count, amount, terrain, fast, retain, result));
        sources.clear();
        mesh.x = x; mesh.y = y; mesh.z = z;
        FloatBuffer data = result.asFloatBuffer();
        int hits = (int) data.get();
        mesh.quads = (int) data.get();
        mesh.vertices = (int) data.get();
        cells = (int)data.get();
        divergence = data.get();
        residual = data.get();
        for (int i = 0; i < hits; i++) {
            sink.impact(x + (double) data.get(), y + (double) data.get(), z + (double) data.get(), data.get(), data.get() > 0);
        }
        for (int i = 0; i < mesh.quads * 4; i++) mesh.indices[i] = (int) data.get();
        data.get(mesh.points, 0, mesh.vertices * 7);
        data.get(mesh.flow,0,mesh.vertices);
    }

    @Override public void close() {
        if (handle != 0) { nDestroy(handle); handle = 0; }
    }

    /** Seven floats in (x,z,seconds,yaw,exposure,silt,wind). Five out
     * (height,pitch,roll and the two horizontal pressure components). */
    public static boolean hull(ByteBuffer data) {
        return data.isDirect() && !data.isReadOnly() && data.capacity()>=28 && nHull(data)==0;
    }
    private static native int nHull(ByteBuffer data);
    private static native long nCreate();
    private static native void nDestroy(long h);
    private static native int nMap(long h, int x, int z, ByteBuffer map);
    private static native int nWaves(long h, ByteBuffer pushes, int count);
    private static native int nWrite(long h, int eyeY, ByteBuffer rgba);
    private static native int nPrepare(long h, int x, int y, int z, ByteBuffer outlets, int n, ByteBuffer cells);
    private static native int nPlants(long h, ByteBuffer in, int seeds, int fields, ByteBuffer out);
    private static native int nVolume(long h, int x, int y, int z, int group, ByteBuffer params, boolean remove);
    private static native int nJets(long h, ByteBuffer outlets, int n, int amount, ByteBuffer cells, boolean fast, boolean retain, ByteBuffer output);
}

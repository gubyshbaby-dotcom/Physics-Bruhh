package physicsbruhh.sim;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/** A server-thread reservoir handle. Each exchange fits one Minecraft chunk. */
public final class NativeDrain implements AutoCloseable {
    private static final int HEADER=12;
    private final ByteBuffer buffer=ByteBuffer.allocateDirect((HEADER+256)*4).order(ByteOrder.nativeOrder());
    private final IntBuffer data=buffer.asIntBuffer();
    private long handle;

    public NativeDrain(int x,int z) {
        if (!NativeSim.available() || (handle=nCreate(x,z))==0) throw new IllegalStateException("Missing native reservoir");
    }

    private int run(int op,int x,int z,int value) {
        if (handle==0) throw new IllegalStateException("Reservoir closed");
        int status=nRun(handle,buffer,op,x,z,value);
        if (status<0) throw new IllegalStateException("Reservoir error "+status);
        return status;
    }

    /** The low 16 bits hold the exclusive top, the upper 16 the bed. */
    public void column(int x,int z,int bed,int top) {
        data.put(HEADER+(x&15)+16*(z&15),bed<<16 | top);
    }

    public void supply(int cx,int cz) { run(1,cx,cz,0); }
    public boolean cached(int cx,int cz) { return run(3,cx,cz,0)!=0; }
    public void step(boolean advance) { run(0,0,0,advance?1:0); }
    public void stepSide() { run(0,1,0,1); }
    /** Local upstream volume in NativeBasin units per square metre. */
    public int sideDischarge(int depth) {
        run(4,0,0,depth);
        return data.get(11);
    }
    public float centre() { return Float.intBitsToFloat(data.get(10)); }
    public boolean needsChunk() { return data.get(0)!=0; }
    public int chunkX() { return data.get(1); }
    public int chunkZ() { return data.get(2); }
    public boolean exhausted() { return data.get(3)<0; }
    public boolean ready() { return data.get(3)==2; }
    public int x() { return data.get(4); }
    public int z() { return data.get(5); }
    public int top() { return data.get(6); }
    public int inletHeight() { return data.get(7); }
    public int columns() { return data.get(8); }
    public float speed() { return Float.intBitsToFloat(data.get(9)); }
    public void debit() { run(2,x(),z(),top()); }

    @Override public void close() {
        if (handle!=0) { nClose(handle); handle=0; }
    }

    private static native long nCreate(int x,int z);
    private static native void nClose(long h);
    private static native int nRun(long h,ByteBuffer buffer,int op,int x,int z,int value);
}

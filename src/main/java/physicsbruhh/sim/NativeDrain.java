package physicsbruhh.sim;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** A loaded reservoir patch with a reusable native connectivity queue. */
public final class NativeDrain {
    public static final int WIDTH=129, COUNT=WIDTH*WIDTH, CENTRE=COUNT/2;
    private final ByteBuffer data=ByteBuffer.allocateDirect((4+4*COUNT)*4).order(ByteOrder.nativeOrder());
    private final FloatBuffer grid=data.asFloatBuffer();
    public void depth(int k,int value) { grid.put(4+k,value); }
    public int depth(int k) { return (int)grid.get(4+k); }
    public void bed(int k,int value) { grid.put(4+COUNT+k,value); }
    public int bed(int k) { return (int)grid.get(4+COUNT+k); }
    public int parent(int k) { return (int)grid.get(4+2*COUNT+k); }
    public int plan(float backPressure) { grid.put(1,backPressure); return nPlan(data); }
    public boolean ready() { return grid.get(0)>=1; }
    public void debit() { grid.put(0,grid.get(0)-1); }
    private static native int nPlan(ByteBuffer data);
}

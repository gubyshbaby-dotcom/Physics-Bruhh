package physicsbruhh.sim;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/** A batch of active finite-volume cells with a one-cell halo. */
public final class NativeBasin {
    public static final int FULL=128;
    private static final int STRIDE=10;
    private final ByteBuffer buffer;
    private final IntBuffer data;

    public NativeBasin(int capacity) {
        buffer=ByteBuffer.allocateDirect(capacity*STRIDE*4).order(ByteOrder.nativeOrder());
        data=buffer.asIntBuffer();
    }

    public void cell(int i,int amount,long motion) {
        int base=i*STRIDE;
        data.put(base,amount);
        for (int j=1;j<=6;j++) data.put(base+j,-1);
        data.put(base+7,(int)motion);
        data.put(base+8,(int)(motion>>>32));
        data.put(base+9,0);
    }
    public void impact(int i,float momentum) {
        data.put(i*STRIDE+9,Float.floatToIntBits(momentum));
    }
    public void link(int i,int direction,int j) {
        data.put(i*STRIDE+1+direction,j);
        data.put(j*STRIDE+1+(direction^1),i);
    }
    public int amount(int i) {return data.get(i*STRIDE);}
    public long motion(int i) {
        return Integer.toUnsignedLong(data.get(i*STRIDE+7))|((long)data.get(i*STRIDE+8)<<32);
    }
    public void step(int count) {
        if (nStep(buffer,count)!=0) throw new IllegalStateException("Invalid receiving water batch");
    }
    private static native int nStep(ByteBuffer buffer,int count);
}

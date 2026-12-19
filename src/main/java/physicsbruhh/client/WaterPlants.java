package physicsbruhh.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.List;
import physicsbruhh.sim.NativeWater;
import physicsbruhh.sim.WaterSurface;

/** Turn the nearby subset of the baked swamp into persistent Rust bodies.
 * All layers of one flower or clump of reeds belong to the same body. */
final class WaterPlants {
    static final int BYTES = (4 + 2048 * 3 * 16) * Float.BYTES;
    private static final ByteBuffer input = ByteBuffer.allocateDirect((1024 + 24)*8*4).order(ByteOrder.nativeOrder());
    private static final FloatBuffer seeds = input.asFloatBuffer();
    private static ByteBuffer output;
    private static float[] scratch = new float[0];
    private static int count, impacts;
    static int faces, torn, swallowed, tracked;

    static void reset() {
        count = impacts = faces = torn = swallowed = tracked = 0;
        output = null;
        scratch = new float[0];
    }

    static void collect(List<WaterDraw.Section> nearby, WaterSurface waves) {
        count = 0;
        seeds.clear();
        if (WaterClient.rust == null) return;
        for (var section : nearby) {
            float[] data = section.visible;
            boolean filtering = false;
            int n = 0;
            for (int i=0; i<data.length; i+=8) {
                int bits = (int)data[i];
                int kind = bits >> 8 & 7;
                if (kind >= 6) {
                    int x = section.x + (bits & 15) - waves.x();
                    int z = section.z + (bits >> 4 & 15) - waves.z();
                    float height = section.y + WaterMesh.height(data,i,0);
                    if (x>=0 && z>=0 && x<32 && z<32 && Math.abs(height-waves.y())<16) {
                        float tag = data[i+1];
                        if ((tag<1 || tag>=3) && count<1024) {
                            boolean flower = kind==6 && tag<1 && i+8<data.length && data[i+8]==data[i]
                                    && data[i+9]==tag+1;
                            seeds.put(x).put(z).put(height).put(kind==7 ? 1 : tag>=3 ? 2 : 0)
                                    .put(tag-(int)tag).put((int)data[i+2] & 255)
                                    .put((int)data[i+4] >> 12).put(flower ? 1 : 0);
                            count++;
                        }
                        if (!filtering) {
                            if (scratch.length < data.length) scratch = new float[data.length];
                            System.arraycopy(data,0,scratch,0,i);
                            filtering = true;
                        }
                        continue;
                    }
                }
                if (filtering) System.arraycopy(data,i,scratch,n,8);
                n+=8;
            }
            if (filtering) section.replace(Arrays.copyOf(scratch,n));
        }
    }

    static void impact(double x, double y, double z, float speed) {
        if (impacts>=12 || count+tracked==0 || speed<1) return;
        seeds.position((count+impacts)*8);
        seeds.put((float)(x-WaterClient.WAVES.x())).put((float)(z-WaterClient.WAVES.z()))
                .put(0.7f+0.07f*speed).put(0.15f*speed).put(0).put(0).put((float)y).put(3);
        impacts++;
    }

    static void tick(NativeWater rust) {
        if (rust == null || count+tracked==0) { impacts=faces=0; return; }
        if (output == null) output = ByteBuffer.allocateDirect(BYTES).order(ByteOrder.nativeOrder());
        seeds.position((count+impacts)*8);
        WaterLab.plantForces(seeds, WaterClient.WAVES.x(), WaterClient.WAVES.z());
        faces = rust.plants(input,count,seeds.position()/8-count,output);
        torn = (int)output.getFloat(0);
        swallowed = (int)output.getFloat(4);
        tracked = (int)output.getFloat(8);
        impacts = 0;
    }

    static void write(ByteBuffer data, float partial) {
        // First texel is a draw header. Interpolate on the GPU between ticks.
        data.putFloat(partial).putFloat(0).putFloat(0).putFloat(-1);
        data.put(16,output,16,faces*64);
    }
}

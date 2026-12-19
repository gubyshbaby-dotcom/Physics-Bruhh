package physicsbruhh.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.ArrayList;
import net.minecraft.core.SectionPos;
import java.util.List;
import physicsbruhh.sim.NativeWater;
import physicsbruhh.sim.WaterSurface;

/** Turn the nearby subset of the baked swamp into persistent Rust bodies.
 * All layers of one flower or clump of reeds belong to the same body. */
final class WaterPlants {
    static final int BYTES = (4 + 5376 * 3 * 16) * Float.BYTES;
    private static final ByteBuffer input = ByteBuffer.allocateDirect((4096 + 24)*8*4).order(ByteOrder.nativeOrder());
    private static final FloatBuffer seeds = input.asFloatBuffer();
    private static ByteBuffer output;
    private static float[] scratch = new float[0];
    private static int count, impacts;
    private static final List<WaterDraw.Section> sections = new ArrayList<>();
    private static final ByteBuffer fringe = ByteBuffer.allocateDirect(64*64*12).order(ByteOrder.nativeOrder());
    private static final FloatBuffer ring = fringe.asFloatBuffer();
    static int near, faces, torn, swallowed, tracked;

    static void reset() {
        restore();
        near = count = impacts = faces = torn = swallowed = tracked = 0;
        output = null;
        scratch = new float[0];
    }

    static void restore() {
        for (var s : sections) s.restore();
        sections.clear();
    }

    static void collect(List<WaterDraw.Section> nearby, WaterSurface waves) {
        count = 0;
        seeds.clear();
        if (WaterClient.rust == null) return;
        // Read only existing section snapshots. Keep the 256² compute grid
        // and FLIP domain unchanged while extending the coarse plant map.
        sections.addAll(nearby);
        for (int sx=(waves.x()-16)>>4; sx<=(waves.x()+47)>>4; sx++)
            for (int sz=(waves.z()-16)>>4; sz<=(waves.z()+47)>>4; sz++) {
                if (sx>=waves.x()>>4 && sx<=(waves.x()+31)>>4 && sz>=waves.z()>>4 && sz<=(waves.z()+31)>>4) continue;
                for (int sy=(waves.y()-16)>>4; sy<=(waves.y()+16)>>4; sy++) {
                    var s = WaterClient.SECTIONS.get(SectionPos.asLong(sx,sy,sz));
                    if (s!=null) sections.add(s);
                }
            }
        // Open ocean is common. Avoid scanning every surface or uploading
        // a drift map when there are no plant bodies in this area.
        if (tracked==0 && sections.stream().noneMatch(s -> s.planted)) return;
        for (int i=0; i<ring.capacity(); i+=3) ring.put(i,Float.NEGATIVE_INFINITY);
        for (var section : sections) {
            float[] data = section.visible;
            boolean filtering = false;
            int n = 0;
            for (int i=0; i<data.length; i+=8) {
                int bits = (int)data[i];
                int kind = bits >> 8 & 7;
                if (kind >= 6 || kind == 0) {
                    int x = section.x + (bits & 15) - waves.x();
                    int z = section.z + (bits >> 4 & 15) - waves.z();
                    float height = section.y + WaterMesh.height(data,i,0);
                    if (x>=-16 && z>=-16 && x<48 && z<48 && Math.abs(height-waves.y())<16) {
                        if (kind==0) {
                            if (x<0 || z<0 || x>=32 || z>=32) mapOuter(section.y,data,i,x,z,waves.y());
                        } else {
                            float tag = data[i+1];
                            if ((tag<1 || tag>=3) && count<4096) {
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
                }
                if (filtering) System.arraycopy(data,i,scratch,n,8);
                n+=8;
            }
            if (filtering) section.replace(Arrays.copyOf(scratch,n));
        }
        if (count+tracked>0) WaterClient.rust.fringe(fringe);
    }

    private static void mapOuter(int y,float[] data,int i,int x,int z,int eyeY) {
        int k=((z+16)*64+x+16)*3;
        float surface=y;
        for (int c=0;c<4;c++) surface+=0.25f*WaterMesh.height(data,i,c);
        if (Math.abs(surface-eyeY)>=Math.abs(ring.get(k)-eyeY)) return;
        // Match the near grid's 0.45 quarter-cells/tick in blocks/second.
        int flow=(int)data[i+3];
        ring.put(k,surface).put(k+1,((flow&255)-128)*(2.25f/127))
                .put(k+2,((flow>>8&255)-128)*(2.25f/127));
    }

    static float level(double x, double z) {
        var waves=WaterClient.WAVES;
        int i=(int)Math.floor(x)-waves.x()+16, j=(int)Math.floor(z)-waves.z()+16;
        if (count==0 || i>=16 && j>=16 && i<48 && j<48) return waves.level(x,z);
        return (i|j)<0 || i>=64 || j>=64 ? Float.NEGATIVE_INFINITY : ring.get((j*64+i)*3);
    }

    static void impact(double x, double y, double z, float speed) {
        if (impacts>=12 || count+tracked==0 || speed<1) return;
        seeds.position((count+impacts)*8);
        seeds.put((float)(x-WaterClient.WAVES.x())).put((float)(z-WaterClient.WAVES.z()))
                .put(0.7f+0.07f*speed).put(0.15f*speed).put(0).put(0).put((float)y).put(3);
        impacts++;
    }

    static void tick(NativeWater rust) {
        if (rust == null || count+tracked==0) { impacts=near=faces=0; return; }
        if (output == null) output = ByteBuffer.allocateDirect(BYTES).order(ByteOrder.nativeOrder());
        seeds.position((count+impacts)*8);
        WaterLab.plantForces(seeds, WaterClient.WAVES.x(), WaterClient.WAVES.z());
        faces = rust.plants(input,count,seeds.position()/8-count,output);
        torn = (int)output.getFloat(0);
        swallowed = (int)output.getFloat(4);
        tracked = (int)output.getFloat(8);
        near = (int)output.getFloat(12);
        impacts = 0;
    }

    static void write(ByteBuffer data, float partial) {
        // First texel is a draw header. Interpolate on the GPU between ticks.
        data.putFloat(partial).putFloat(near).putFloat(0).putFloat(-1);
        data.put(16,output,16,faces*64);
    }
}

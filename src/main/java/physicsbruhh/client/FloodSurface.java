package physicsbruhh.client;

import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import physicsbruhh.sim.NativeFlood;
import physicsbruhh.WaterForces;

/** Reconstruct a continuous crest from the same section snapshots used for drawing.
 * The column heights of neighbouring wet blocks meet at a common vertex. No new
 * chunks or per-frame network snapshots are needed for this pass. */
final class FloodSurface {
    private static final int WIDTH = NativeFlood.SIZE + 2;
    private static final int[] DX = {0, 0, 1, 1}, DZ = {0, 1, 1, 0};
    private static final int[] SIDE = {0, 0, -1, 1, -WIDTH, WIDTH};
    private final float[] height = new float[WIDTH*WIDTH];
    private final float[] filtered = new float[WIDTH*WIDTH];
    private final float[] corners = new float[WIDTH*WIDTH];
    private final int[] normals = new int[WIDTH*WIDTH];
    private final int[] blocks = new int[WIDTH*WIDTH];
    private final int x0, y0, z0;

    private final WaterForces.Effect effect;
    private final int[] crests = new int[WIDTH];
    private final int[] emitted = new int[WIDTH];

    FloodSurface(WaterForces.Effect effect) {
        this.effect = effect;
        BlockPos origin = effect.origin();
        x0 = origin.getX() - WIDTH/2;
        y0 = origin.getY();
        z0 = origin.getZ() - WIDTH/2;
    }

    float seaLevel() {return y0 + 1;}

    boolean contains(BlockPos p) {
        return index(p.getX(), p.getZ()) >= 0 && p.getY() > y0 && p.getY() <= y0+9;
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
                if (y < 0 || y > 9 || y > 0 && data[i+2] < 256) continue;
                int k = column(s, bits);
                if (k < 0 || y < blocks[k]) continue;
                blocks[k] = y;
                float h = 0;
                for (int c = 0; c < 4; c++) h += WaterMesh.height(data, i, c)*0.25f;
                height[k] = h + s.y - y0;
            }
        }
        syncHeights();
        fitSurface();
        overturn();
        for (var s : sections) smooth(s);
    }

    // Adjacent render sections finish rebuilding at different times. Use
    // the already received block updates for both sides of each shared edge.
    // This also lets the initial crest move before the next section upload.
    private void syncHeights() {
        var level = WaterClient.world;
        var pos = new BlockPos.MutableBlockPos();
        for (int k=0; k<blocks.length; k++) {
            if (blocks[k]<0) continue;
            int x=x0+k%WIDTH, z=z0+k/WIDTH;
            var chunk = level.getChunkSource().getChunkNow(x>>4,z>>4);
            if (chunk==null) continue;
            for (int y=9; y>=0; y--) {
                var state=chunk.getBlockState(pos.set(x,y0+y,z));
                if (!state.is(Blocks.WATER)) continue;
                var fluid=state.getFluidState();
                if (y>0 && fluid.isSource()) continue;
                height[k]=y+fluid.getOwnHeight();
                break;
            }
        }
    }

    // Release short sheets from actual reconstructed high points. The
    // terrain may cut, reflect, or delay different parts of the same wave.
    private void overturn() {
        if (effect.power()<1.4f || WaterClient.rust == null) return;
        Arrays.fill(crests,-1);
        for (int k=0;k<height.length;k++) {
            if (height[k]<2.3f) continue;
            int x=k%WIDTH-WIDTH/2, z=k/WIDTH-WIDTH/2;
            int lane=Math.round(x*effect.z()-z*effect.x())+WIDTH/2;
            if (Math.abs(lane-WIDTH/2)>effect.radius() || emitted[lane]>=2) continue;
            if (crests[lane]<0 || height[k]>height[crests[lane]]) crests[lane]=k;
        }
        for (int lane=0;lane<WIDTH;lane++) {
            int k=crests[lane];
            if (k<0) continue;
            int x=k%WIDTH-WIDTH/2, z=k/WIDTH-WIDTH/2;
            if (emitted[lane]==1 && x*effect.x()+z*effect.z()<4) continue;
            if (FlipLab.crest(effect,x0+k%WIDTH,y0,z0+k/WIDTH,height[k])) emitted[lane]++;
        }
    }

    // Fit one tangent plane per shared grid vertex. On a bank the missing
    // columns take the mean height of their wet neighbours. Quantise the two
    // horizontal normal components into six bits each for the vertex shader.
    private void fitSurface() {
        // The server quantises each wet column to a block and a fluid level.
        // Smooth a copy for shading only. A dry neighbour contributes the
        // centre value, so a steep coast cannot leak into a parallel channel.
        for (int z=1; z<WIDTH-1; z++) for (int x=1; x<WIDTH-1; x++) {
            int k=x+z*WIDTH;
            if (blocks[k]<0) continue;
            float h=height[k], sum=4*h;
            for (int side=2; side<6; side++) {
                int i=k+SIDE[side];
                sum+=blocks[i]>=0 ? height[i] : h;
            }
            filtered[k]=sum*0.125f;
        }
        for (int z=1; z<WIDTH; z++) for (int x=1; x<WIDTH; x++) {
            int k=x+z*WIDTH;
            float sum=0;
            int n=0;
            for (int v=0; v<4; v++) {
                int i=k-DX[v]-WIDTH*DZ[v];
                if (blocks[i]>=0) { sum+=height[i]; n++; }
            }
            if (n==0) continue;
            float h=corners[k]=sum/n;
            float a = blocks[k-WIDTH-1]>=0 ? filtered[k-WIDTH-1] : h;
            float b = blocks[k-WIDTH]>=0 ? filtered[k-WIDTH] : h;
            float c = blocks[k-1]>=0 ? filtered[k-1] : h;
            float d = blocks[k]>=0 ? filtered[k] : h;
            float dx=0.5f*(a+c-b-d), dz=0.5f*(a+b-c-d);
            float scale=31f/(float)Math.sqrt(1+dx*dx+dz*dz);
            normals[k]=(31+Math.round(scale*dx)) | (31+Math.round(scale*dz))<<6;
        }
    }

    private void smooth(WaterDraw.Section s) {
        float[] data = s.visible, out = null;
        int n = 0;
        for (int i = 0; i < data.length; i += 8) {
            int bits = (int)data[i], kind = bits >> 8 & 7;
            int k = column(s, bits), y = s.y+(bits >> 11)-y0;
            if (kind >= 6 && k >= 0 && y == 0 && (height[k]>1 || height[k-1]>1 || height[k+1]>1
                    || height[k-WIDTH]>1 || height[k+WIDTH]>1)) {
                if (out == null) out = Arrays.copyOf(data, data.length);
                continue;
            }
            boolean wet = k >= 0 && y >= 0 && y <= blocks[k] && kind != 1 && kind < 6;
            boolean shared = wet && kind >= 2 && blocks[k+SIDE[kind]] >= 0;
            boolean top = wet && y == blocks[k];
            if (out == null && (top || shared)) out = Arrays.copyOf(data, data.length);
            if (shared) continue;
            if (out != null) {
                System.arraycopy(data, i, out, n, 8);
                if (top) {
                    // Signed offsets accommodate the entire 9-block surge,
                    // even while the old mesh still has its base at sea level.
                    out[n+2] = (int)data[i+2] | 512 | (y<<10);
                    if (kind==0) { out[n+1]=0; out[n+3]=0; }
                    for (int c = 0; c < 4; c++) {
                        int v=WaterMesh.CORNERS[kind][c];
                        int corner=k+DX[v]+WIDTH*DZ[v];
                        if (kind==0) {
                            // Two 24-bit words replace tint and current on the
                            // moving top. Biome properties still come from h.
                            out[n+1]+=(normals[corner] & 63) << (6*c);
                            out[n+3]+=(normals[corner] >> 6) << (6*c);
                        }
                        float h = kind == 0 || c < 2 ? corners[corner] - y : 0;
                        int value = Math.clamp(Math.round(h*192)+2048, 0, 4095);
                        out[n+4+c] = ((int)data[i+4+c] & ~4095) | value;
                    }
                }
            }
            n += 8;
        }
        if (out != null) s.replace(n == out.length ? out : Arrays.copyOf(out, n));
    }
}

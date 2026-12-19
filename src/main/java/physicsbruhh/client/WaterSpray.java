package physicsbruhh.client;

import java.nio.FloatBuffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import physicsbruhh.sim.WaterSurface;

/** A bounded pool of ballistic drops. Each can excite a smaller wave when it lands. */
final class WaterSpray {
    static final int LIMIT = 768;
    private static final class Drop {
        double x, y, z;
        float vx, vy, vz, radius;
        int age;
    }
    private final Drop[] drops = new Drop[LIMIT];
    private final Random random = new Random();
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private static final int AIR=1024;
    private final ByteBuffer markers=ByteBuffer.allocateDirect(AIR*24).order(ByteOrder.nativeOrder());
    private final FloatBuffer positions=markers.asFloatBuffer();
    int size, airborne;
    private int ox, oy, oz;
    int count() {return size+airborne;}
    static final int CAPACITY=LIMIT+AIR;

    void capture(physicsbruhh.sim.NativeWater rust, BlockPos eye) {
        airborne=rust.spray(markers);
        ox=eye.getX(); oy=eye.getY(); oz=eye.getZ();
    }

    void clear() { airborne = size = 0; }

    void splash(double x, float y, double z, float width, float force) {
        int n = Math.min(LIMIT - size, 4 + (int) (6 * force));
        for (int i = 0; i < n; i++) {
            if (drops[size] == null) drops[size] = new Drop();
            Drop d = drops[size++];
            double angle = (i + random.nextDouble()) * 2 * Math.PI / n;
            float u = (float) Math.cos(angle), v = (float) Math.sin(angle);
            float speed = (0.03f + 0.025f * force) * (0.45f + random.nextFloat());
            d.x = x + u * width * 0.38;
            d.y = y + 0.025;
            d.z = z + v * width * 0.38;
            d.vx = u * speed;
            d.vz = v * speed;
            d.vy = (0.085f + 0.042f * force) * (0.5f + 0.75f * random.nextFloat());
            d.radius = 0.006f + 0.015f * random.nextFloat();
            d.age = 0;
        }
    }

    void breaker(double x, double y, double z, float dx, float dz, float speed) {
        for (int i = 0; i < 19 && size < LIMIT; i++) {
            if (drops[size] == null) drops[size] = new Drop();
            Drop d = drops[size++];
            float along = speed * (0.036f + 0.026f*random.nextFloat());
            float sideways = 0.12f*(random.nextFloat()-0.5f);
            d.x = x + random.nextFloat()-0.5;
            d.y = y + random.nextFloat()*0.35;
            d.z = z + random.nextFloat()-0.5;
            d.vx = along*dx - sideways*dz;
            d.vz = along*dz + sideways*dx;
            d.vy = 0.04f + 0.26f*random.nextFloat();
            d.radius = 0.0035f + 0.011f*random.nextFloat();
            d.age = 0;
        }
    }

    void tick(ClientLevel level, WaterSurface waves) {
        for (int i = size - 1; i >= 0; i--) {
            Drop d = drops[i];
            d.x += d.vx; d.y += d.vy; d.z += d.vz;
            d.vy -= 0.026f;
            float y = waves.level(d.x, d.z);
            boolean hit = d.y <= y && d.y > y - 0.5 && d.vy < 0;
            pos.set((int) Math.floor(d.x), (int) Math.floor(d.y), (int) Math.floor(d.z));
            if (!hit && ++d.age < 32 && !level.getBlockState(pos).isSolidRender()) continue;
            if (hit) waves.push(d.x, d.z, 0.4f, d.vy * 0.85f);
            drops[i] = drops[--size];
            drops[size] = d;
        }
    }

    void write(FloatBuffer out, BlockPos eye, float partial) {
        out.put(eye.getX() >> 4).put(eye.getY() >> 4).put(eye.getZ() >> 4).put(0);
        for (int i=0;i<airborne*6;i+=6) {
            float vx=positions.get(i+3)*0.05f,vy=positions.get(i+4)*0.05f,vz=positions.get(i+5)*0.05f;
            out.put(-1).put(vx).put(vy).put(vz);
            out.put(ox-(eye.getX() & ~15)+positions.get(i)+(partial-1)*vx)
               .put(oy-(eye.getY() & ~15)+positions.get(i+1)+(partial-1)*vy)
               .put(oz-(eye.getZ() & ~15)+positions.get(i+2)+(partial-1)*vz).put(0.007f+0.001f*(i%11));
        }
        for (int i = 0; i < size; i++) {
            Drop d = drops[i];
            out.put(-1).put(d.vx).put(d.vy).put(d.vz);
            out.put((float) (d.x - (eye.getX() & ~15)) + (partial - 1) * d.vx)
                    .put((float) (d.y - (eye.getY() & ~15)) + (partial - 1) * (d.vy + 0.026f))
                    .put((float) (d.z - (eye.getZ() & ~15)) + (partial - 1) * d.vz).put(d.radius);
        }
    }
}

package physicsbruhh.sim;

import java.util.Arrays;
import java.util.Random;

/**
 * Continuously fed particle liquid. The spatial hash limits pressure/viscosity work to nearby
 * pairs. Positions stay double precision even far from spawn. Speeds are in blocks per second.
 */
public final class WaterJet {
    public interface World {
        boolean solid(double x, double y, double z);
        boolean pool(double x, double y, double z);
        void impact(double x, double y, double z, float speed, boolean pool);
    }

    public static final int LIMIT = 1800, OUTLETS = 8;
    private static final float DT = 1f / 40;
    private static final class Particle {
        double x, y, z;
        float vx, vy, vz, foam;
        int age, next;
    }
    private final Particle[] drops = new Particle[LIMIT];
    private final int[] heads = new int[8192];
    private final Random random = new Random(1987);
    private int count, clock;
    public int count() { return count; }
    public void clear() { count = 0; }

    /** Feed a disc perpendicular to the nozzle. Stratify the initial positions in time and space. */
    public void emit(double x, double y, double z, float vx, float vy, float vz, int amount) {
        float speed = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
        float horizontal = (float) Math.sqrt(vx * vx + vz * vz);
        float ux = horizontal > 0.001f ? vz / horizontal : 1;
        float uz = horizontal > 0.001f ? -vx / horizontal : 0;
        float tilt = vy / Math.max(speed, 0.001f);
        float angle = random.nextFloat() * 6.2832f;
        float time = clock * DT;
        float pulse = 1 + 0.041f * (float) Math.sin(17 * time + x) + 0.027f * (float) Math.sin(31 * time + z);
        float drift = 0.17f * (float) Math.sin(11 * time + x + z);
        for (int j = 0; j < amount && count < LIMIT; j++) {
            if (drops[count] == null) drops[count] = new Particle();
            Particle d = drops[count++];
            float r = j == 0 ? 0 : 0.14f + random.nextFloat() * 0.15f;
            float a = r * (float) Math.cos(angle) * 1.18f, b = r * (float) Math.sin(angle) * 0.78f;
            angle += 2.4f;
            float back = DT * j / amount;
            d.x = x + a * ux + b * tilt * uz - back * vx;
            d.z = z + a * uz - b * tilt * ux - back * vz;
            d.y = y + b * horizontal / Math.max(speed, 0.001f) - back * vy;
            d.vx = vx * pulse + drift * ux + random.nextFloat() * 0.58f - 0.29f;
            d.vy = vy * pulse + random.nextFloat() * 0.67f - 0.335f;
            d.vz = vz * pulse + drift * uz + random.nextFloat() * 0.58f - 0.29f;
            d.age = 0;
            d.foam = 0;
        }
    }

    /** Java fallback for a partially wetted rectangular side opening. */
    public void emitSide(double x,double y,double z,int dx,int dz,float speed,float wet,int amount) {
        for (int i=0;i<amount && count<LIMIT;i++) {
            if (drops[count]==null) drops[count]=new Particle();
            Particle d=drops[count++];
            float across=0.86f*((i+random.nextFloat())/amount-0.5f);
            d.x=x+across*dz;
            d.z=z-across*dx;
            d.y=y+wet*(1-Math.pow(random.nextFloat(),2./3.));
            d.vx=speed*dx;
            d.vz=speed*dz;
            d.vy=0;
            d.age=0;
        }
    }

    private static int hash(int x, int y, int z) {
        return (x * 73856093 ^ y * 19349663 ^ z * 83492791) & 8191;
    }

    private void interact(World world) {
        int splashes = 0;
        Arrays.fill(heads, -1);
        for (int i = 0; i < count; i++) {
            Particle a = drops[i];
            int x = (int) Math.floor(a.x * 2.5), y = (int) Math.floor(a.y * 2.5), z = (int) Math.floor(a.z * 2.5);
            for (int u = x - 1; u <= x + 1; u++) for (int v = y - 1; v <= y + 1; v++)
                for (int w = z - 1; w <= z + 1; w++) {
                    for (int j = heads[hash(u, v, w)]; j >= 0; j = drops[j].next) {
                        Particle b = drops[j];
                        float dx = (float) (a.x - b.x), dy = (float) (a.y - b.y), dz = (float) (a.z - b.z);
                        float r2 = dx * dx + dy * dy + dz * dz;
                        if (r2 > 0.16f || r2 < 1e-8f) continue;
                        float r = (float) Math.sqrt(r2);
                        // Soft repulsion at short range and weak cohesion further out. Equal
                        // and opposite impulses preserve momentum even where two jets collide.
                        float weight = 1 - 2.5f * r;
                        float approach = (dx * (b.vx - a.vx) + dy * (b.vy - a.vy) + dz * (b.vz - a.vz)) / r;
                        float shock = Math.max(0, approach - 2.8f) * weight;
                        if (shock > 0.6f) {
                            float froth = Math.min(1, shock * 0.32f);
                            a.foam = Math.max(a.foam, froth);
                            b.foam = Math.max(b.foam, froth);
                            if (shock > 2 && splashes++ < 2) world.impact(a.x, a.y, a.z, approach, false);
                        }
                        float pressure = (weight * Math.max(-0.009f, (0.176f - r) * 1.67f) + 0.31f * shock) / r;
                        float viscosity = 0.029f * weight;
                        float ax = dx * pressure + (b.vx - a.vx) * viscosity;
                        float ay = dy * pressure + (b.vy - a.vy) * viscosity;
                        float az = dz * pressure + (b.vz - a.vz) * viscosity;
                        a.vx += ax; a.vy += ay; a.vz += az;
                        b.vx -= ax; b.vy -= ay; b.vz -= az;
                    }
                }
            int key = hash(x, y, z);
            a.next = heads[key];
            heads[key] = i;
        }
    }

    public void step(World world) {
        if (count == 0) return;
        clock++;
        interact(world);
        for (int i = count - 1; i >= 0; i--) {
            Particle p = drops[i];
            if (++p.age > 108 || !move(p, world)) {
                drops[i] = drops[--count];
                drops[count] = p;
            }
        }
    }

    private boolean move(Particle p, World world) {
        p.foam *= 0.96f;
        p.vy = Math.max(-17, p.vy - 9.81f * DT);
        float speed = Math.max(Math.abs(p.vy), Math.max(Math.abs(p.vx), Math.abs(p.vz)));
        int steps = 1 + (int) (speed * DT / 0.18f);
        float dt = DT / steps;
        for (int i = 0; i < steps; i++) {
            float hit = 0;
            double x = p.x + p.vx * dt, z = p.z + p.vz * dt, y = p.y + p.vy * dt;
            if (world.solid(x, p.y, p.z)) {
                hit = Math.abs(p.vx);
                p.vx *= -0.13f;
            } else p.x = x;
            if (world.solid(p.x, p.y, z)) {
                hit = Math.max(hit, Math.abs(p.vz));
                p.vz *= -0.13f;
            } else p.z = z;
            if (world.solid(p.x, y - 0.075, p.z)) {
                hit = Math.max(hit, Math.abs(p.vy));
                p.vy *= -0.065f;
                p.vx *= 0.978f;
                p.vz *= 0.978f;
            } else p.y = y;
            if (hit > 1.7f) {
                // A slab or ledge redirects some normal momentum into a spreading film.
                float kick = 0.48f * hit;
                p.vx += (random.nextFloat() - 0.5f) * kick;
                p.vz += (random.nextFloat() - 0.5f) * kick;
                p.foam = Math.min(1, hit * 0.21f);
                world.impact(p.x, p.y, p.z, hit, false);
            }
            if (p.vy <= 0 && world.pool(p.x, p.y, p.z)) {
                world.impact(p.x, p.y, p.z, -p.vy, true);
                return false;
            }
        }
        return true;
    }

    public void mesh(JetMesh mesh, int x, int y, int z, boolean fast) {
        mesh.begin(x, y, z, fast);
        for (int i = 0; i < count; i++) {
            Particle p = drops[i];
            float air = Math.min(1, p.foam + Math.max(0, -p.vy - 1) * 0.067f);
            mesh.add(p.x, p.y, p.z, air);
        }
        mesh.finish();
    }
}

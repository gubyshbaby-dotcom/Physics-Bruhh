package physicsbruhh.client;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import physicsbruhh.WaterSource;
import physicsbruhh.WaterDrain;
import physicsbruhh.BasinWater;
import physicsbruhh.sim.JetMesh;
import physicsbruhh.sim.NativeWater;
import physicsbruhh.sim.WaterJet;
import physicsbruhh.sim.WaterSurface;

/** Couples nearby free streams to the terrain and the shallow-water grid. */
final class WaterStreams implements WaterJet.World, NativeWater.Terrain {
    private record Spill(WaterDrain.Stream stream, int seen) {}
    private final Long2ObjectOpenHashMap<Spill> drains=new Long2ObjectOpenHashMap<>();

    void spill(WaterDrain.Stream stream) {
        long key=stream.mouth().asLong();
        var last=drains.get(key);
        if (last==null || last.stream.speed()!=stream.speed() || last.stream.head()!=stream.head()) WaterClient.remap=true;
        if (stream.speed()==0) drains.remove(key);
        else drains.put(key,new Spill(stream,WaterClient.ticks));
    }

    private void emitDrains(BlockPos eye) {
        if (drains.isEmpty()) return;
        var it=drains.values().iterator();
        while (it.hasNext()) {
            var inlet=it.next();
            if (WaterClient.ticks-inlet.seen>15) {it.remove();WaterClient.remap=true;continue;}
            var stream=inlet.stream;
            var p=stream.mouth();
            var a=stream.intake();
            int dx=p.getX()-a.getX(), dy=p.getY()-a.getY(), dz=p.getZ()-a.getZ();
            float speed=Math.min(17f,stream.speed());
            float wet=dy<0 ? 1f : Math.min(1f,stream.head());
            double x=p.getX()+0.5-0.42*dx,y=p.getY()+(dy<0 ? 0.94 : 0),z=p.getZ()+0.5-0.42*dz;
            if (Math.abs(x-eye.getX())>19 || Math.abs(z-eye.getZ())>19) continue;
            // A long vertical waterfall may enter the visible simulation
            // from above the camera. Continue with the speed gained in free fall.
            if (dy<0 && y>eye.getY()+18 && stream.impact().getY()<eye.getY()+18) {
                double fall=y-eye.getY()-18;
                speed=(float)Math.min(17,Math.sqrt(speed*speed+19.62*fall));
                y-=fall;
            }
            if (Math.abs(y-eye.getY())>19) continue;
            if (WaterClient.rust!=null) {
                WaterClient.rust.volume(eye.getX(),eye.getY(),eye.getZ(),-2,
                        (float)(x-eye.getX()),(float)(y-eye.getY()),(float)(z-eye.getZ()),
                        1,Math.min(48f,stream.head()),1,0,dx*speed,dy*speed,dz*speed,0,0);
            } else {
                int count=Math.round(Math.min(8,1.8f*speed)*wet);
                if (dy<0) simulation.emit(x,y,z,0,-speed,0,count);
                else simulation.emitSide(x,y,z,dx,dz,speed,wet,count);
            }
            var waves=WaterClient.WAVES;
            double sx=a.getX()+0.5, sz=a.getZ()+0.5;
            if (Math.abs(waves.level(sx,sz)-(a.getY()+stream.head()))<1.5)
                waves.push(sx,sz,1.35f,-speed*wet*0.23f);
        }
    }

    private record Outlet(double x, double y, double z, float vx, float vy, float vz) {}
    private final ArrayList<PlayerShape.Part> actors = new ArrayList<>();
    private final LongOpenHashSet actorCells = new LongOpenHashSet();
    private final ArrayList<Outlet> natural = new ArrayList<>();
    private final ArrayList<WaterSource> sources = new ArrayList<>();
    private final ArrayList<WaterDraw.Section> nearby = new ArrayList<>();
    private final LongOpenHashSet hidden = new LongOpenHashSet();
    private final LongOpenHashSet flow = new LongOpenHashSet();
    private final long[] queue = new long[256];
    private final Long2ObjectOpenHashMap<VoxelShape> collision = new Long2ObjectOpenHashMap<>();
    private final Long2IntOpenHashMap colours = new Long2IntOpenHashMap();
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private static final Direction[] OUT = {Direction.DOWN, Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    private final WaterSource[] running = new WaterSource[WaterJet.OUTLETS];
    private final WaterJet simulation = new WaterJet();
    private ClientLevel level;
    private int hits, spray, nozzles;
    private long lastCell;
    private VoxelShape lastShape;
    JetMesh mesh;

    void join(WaterSource source) { if (!sources.contains(source)) sources.add(source); }
    void leave(WaterSource source) { sources.remove(source); }
    int particles() { return WaterClient.rust == null ? simulation.count() : WaterClient.rust.particles(); }
    int outlets() { return nozzles; }
    int quads() { return mesh == null ? 0 : mesh.quads; }

    void reset() {
        // A runtime fallback to Java still needs the original plant and runoff faces.
        for (var section : nearby) section.restore();
        simulation.clear();
        drains.clear();
        mesh = null;
        level = null;
        nozzles = 0;
        actors.clear();
        actorCells.clear();
        collision.clear();
        colours.clear();
        flow.clear();
        natural.clear();
        hidden.clear();
        nearby.clear();
        sources.clear();
        Arrays.fill(running, null);
    }

    void begin(ClientLevel level) {
        WaterPlants.restore();
        this.level = level;
        for (var s : nearby) s.restore();
        nearby.clear();
        hidden.clear();
        natural.clear();
        flow.clear();
    }

    private static long key(WaterDraw.Section s, int bits) {
        return BlockPos.asLong(s.x + (bits & 15), s.y + (bits >> 11), s.z + (bits >> 4 & 15));
    }

    void collect(WaterDraw.Section s) {
        nearby.add(s);
        if (!s.flowing) return;
        for (int i = 0; i < s.data.length; i += 8) {
            if (s.data[i + 2] >= 256) flow.add(key(s, (int) s.data[i]));
        }
    }

    /** Source blocks provide a boundary condition only. No particle follows a block route.
     * Hide the old connected runoff while its outlet is being simulated. */
    void map(WaterSurface waves) {
        for (var it = flow.iterator(); it.hasNext() && natural.size() < WaterJet.OUTLETS;) {
            long k = it.nextLong();
            if (hidden.contains(k)) continue;
            BlockPos p = BlockPos.of(k);
            if (WaterLab.flood != null && WaterLab.flood.contains(p)) continue;
            int dx = p.getX() - waves.x() - 16, dz = p.getZ() - waves.z() - 16;
            if (dx * dx + dz * dz > 15 * 15 || Math.abs(p.getY() - waves.y()) > 15) continue;
            var state = level.getFluidState(p);
            if (!state.is(Fluids.FLOWING_WATER)) continue;
            for (Direction d : OUT) {
                if (d != Direction.DOWN && (state.getValue(FlowingFluid.FALLING) || state.getAmount() != 7)) continue;
                BlockPos from = p.relative(d.getOpposite());
                if (!source(from)) continue;
                int head = 1;
                while (head < 8 && source(from.above(head))) head++;
                int neighbours = 0;
                for (Direction side : Direction.Plane.HORIZONTAL) if (source(from.relative(side))) neighbours++;
                boolean isolated = neighbours == 0 && head == 1;
                if (isolated) hidden.add(from.asLong());
                float speed = (float) Math.sqrt(2 * 9.81 * (0.14 + 0.6 * (head - 1)));
                double offset = isolated ? 0.02 : 0.55;
                natural.add(new Outlet(from.getX() + 0.5 + d.getStepX() * offset, from.getY() + 0.47 + d.getStepY() * offset,
                        from.getZ() + 0.5 + d.getStepZ() * offset, d.getStepX() * speed, d.getStepY() * speed, d.getStepZ() * speed));
                hideRunoff(k);
                break;
            }
        }
        if (!hidden.isEmpty()) for (var s : nearby) filter(s);
        WaterPlants.collect(nearby, waves);
        if (WaterLab.flood != null) WaterLab.flood.join(nearby);
        for (var s : nearby) s.map(waves);
        for (var inlet:drains.values()) {
            var a=inlet.stream.intake();
            float h=inlet.stream.head();
            waves.withdrawal(a.getX(),a.getY(),a.getZ(),Math.max(1,(int)Math.ceil(h)),
                    inlet.stream.speed()*Math.min(1,h));
        }
    }

    private boolean source(BlockPos p) {
        var state = level.getBlockState(p);
        return state.is(Blocks.WATER) && state.getFluidState().isSource();
    }

    private void hideRunoff(long start) {
        int n = 1;
        queue[0] = start;
        hidden.add(start);
        for (int i = 0; i < n; i++) {
            for (Direction d : OUT) {
                if (n == queue.length) return;
                long key = BlockPos.offset(queue[i], d);
                if (hidden.contains(key)) continue;
                pos.set(key);
                if (WaterLab.flood != null && WaterLab.flood.contains(pos)) continue;
                if (!level.getFluidState(pos).is(Fluids.FLOWING_WATER)) continue;
                hidden.add(key);
                queue[n++] = key;
            }
        }
    }

    private void filter(WaterDraw.Section s) {
        float[] data = s.data, out = null;
        int n = 0;
        long last = Long.MIN_VALUE;
        for (int i = 0; i < data.length; i += 8) {
            int bits = (int) data[i];
            long k = key(s, bits);
            boolean skip = hidden.contains(k);
            boolean splash = (bits >> 8 & 7) == 0 && data[i + 3] >= 65536 && touchesJet(k);
            if ((skip || splash) && out == null) out = Arrays.copyOf(data, data.length);
            if (skip) {
                // A pool under a falling block has no exposed top in the terrain mesh.
                // Close that opening when the independent jet lands somewhere else.
                if (k != last && source(pos.set(BlockPos.offset(k, Direction.DOWN)))
                        && !hidden.contains(pos.asLong())) {
                    out[n++] = bits & ~0x700;
                    out[n++] = data[i + 1];
                    out[n++] = (int) data[i + 2] & 255;
                    out[n++] = 0x8080;
                    for (int c = 4; c < 8; c++) out[n++] = (int) data[i + c] & ~4095;
                }
                last = k;
                continue;
            }
            if (out != null) {
                System.arraycopy(data, i, out, n, 8);
                if (splash) out[n + 3] = (int) out[n + 3] & 65535;
            }
            n += 8;
        }
        if (out != null) s.replace(Arrays.copyOf(out, n));
    }

    private boolean touchesJet(long k) {
        long above = BlockPos.offset(k, Direction.UP);
        for (Direction d : Direction.Plane.HORIZONTAL) if (hidden.contains(BlockPos.offset(above, d))) return true;
        return false;
    }

    void tick(ClientLevel level, BlockPos eye, boolean fast) {
        this.level = level;
        actors.clear();
        actorCells.clear();
        collision.clear();
        WaterClient.SPRAY.airborne=0;
        spray = hits = 0;
        lastCell = Long.MIN_VALUE;
        if (WaterClient.ticks % 20 == 1) {
            // Recover markers already in the world when switching a pack or /waterlook off and on.
            sources.clear();
            for (var e : level.entitiesForRendering()) if (e instanceof WaterSource s) sources.add(s);
        }
        nozzles = 0;
        for (WaterSource s : sources) {
            if (s.isRemoved() || s.level() != level || !s.blockPosition().closerThan(eye, 16)
                    || solid(s.getX(), s.getY(), s.getZ())) continue;
            running[nozzles++] = s;
            if (nozzles == running.length) break;
        }
        // Leave room for every active outlet even when the runoff stays on dry ground
        // for its full lifetime (16 particles per step for 108 steps fits in the pool).
        int local = WaterLab.countJets(eye, running.length - nozzles);
        int total = nozzles + natural.size() + local;
        int amount = Math.min(fast ? 4 : 6, 16 / Math.max(1, total));
        emitDrains(eye);
        if (total == 0 && particles() == 0) { mesh = null; return; }
        for (var player: level.players()) {
            if (player.isAlive() && !player.isSpectator() && player.blockPosition().closerThan(eye,24))
                PlayerShape.of(player).collect(actors);
        }
        // Reject distant terrain queries in one lookup, including on
        // servers with several players around a single jet.
        for (var part:actors) {
            var b=part.bounds();
            for (int i=(int)Math.floor(b.minX);i<b.maxX;i++)
                for (int j=(int)Math.floor(b.minY);j<b.maxY;j++)
                    for (int k=(int)Math.floor(b.minZ);k<b.maxZ;k++)
                        actorCells.add(BlockPos.asLong(i,j,k));
        }
        if (mesh == null) mesh = new JetMesh();
        int x = eye.getX(), y = eye.getY(), z = eye.getZ();
        NativeWater rust = WaterClient.rust;
        for (int step = 0; step < (rust == null ? 2 : 1); step++) {
            for (int i = 0; i < nozzles; i++) {
                WaterSource s = running[i];
                var v = s.velocity();
                if (rust == null) simulation.emit(s.getX(), s.getY(), s.getZ(), v.x(), v.y(), v.z(), amount);
                else rust.emit((float) (s.getX() - x), (float) (s.getY() - y), (float) (s.getZ() - z), v.x(), v.y(), v.z());
            }
            for (Outlet o : natural) {
                if (rust == null) simulation.emit(o.x, o.y, o.z, o.vx, o.vy, o.vz, amount);
                else rust.emit((float) (o.x - x), (float) (o.y - y), (float) (o.z - z), o.vx, o.vy, o.vz);
            }
            WaterLab.emit(local, eye, rust, simulation, amount);
            if (rust == null) simulation.step(this);
        }
        Arrays.fill(running, 0, nozzles, null);
        nozzles = total+drains.size();
        if (rust != null) {
            rust.retain = WaterClient.choice.equals("flip");
            rust.jets(x, y, z, amount, fast, this, this, mesh);
            WaterClient.SPRAY.capture(rust,eye);
        }
        else simulation.mesh(mesh, x, y, z, fast);
    }

    @Override public int sample(int x, int y, int z, FloatBuffer boxes) {
        pos.set(x, y, z);
        var state = level.getBlockState(pos);
        boolean pool=state.is(Blocks.WATER) && !hidden.contains(pos.asLong())
                && (state.getFluidState().isSource() || WaterLab.flood != null && WaterLab.flood.contains(pos));
        int depth=BasinWater.amount(state);
        int background=depth>0 ? -2-depth : pool ? -2 : 0;
        var shape = state.getCollisionShape(level, pos);
        if (shape!=Shapes.block() && actorCells.contains(pos.asLong())) {
            int start=boxes.position(), count=0;
            for (int i=0;i<actors.size();i++) {
                var part=actors.get(i);
                if (!part.bounds().intersects(x,y,z,x+1,y+1,z+1)) continue;
                if (boxes.remaining()<15) { boxes.position(start); return -1; }
                if (count++==0) boxes.put(0).put(background);
                part.write(boxes,x,y,z);
            }
            if (count>0) {
                boxes.put(start,-count);
                var solid=shape.toAabbs();
                if (boxes.remaining()<1+6*solid.size()) { boxes.position(start); return -1; }
                boxes.put(solid.size());
                for (var b:solid) boxes.put((float)b.minX).put((float)b.minY).put((float)b.minZ)
                        .put((float)b.maxX).put((float)b.maxY).put((float)b.maxZ);
                return start;
            }
        }
        if (background!=0) return background;
        if (shape.isEmpty()) return 0;
        if (shape == Shapes.block()) return -1;
        var bounds = shape.toAabbs();
        if (boxes.remaining() < 1 + bounds.size() * 6) return -1;
        int offset = boxes.position();
        boxes.put(bounds.size());
        for (var b : bounds) boxes.put((float) b.minX).put((float) b.minY).put((float) b.minZ)
                .put((float) b.maxX).put((float) b.maxY).put((float) b.maxZ);
        return offset;
    }

    @Override public boolean solid(double x, double y, double z) {
        pos.set(x, y, z);
        long key = pos.asLong();
        if (actorCells.contains(key))
            for (int i=0;i<actors.size();i++) if (actors.get(i).contains(x,y,z)) return true;
        if (key != lastCell) {
            lastShape = collision.get(key);
            if (lastShape == null) {
                lastShape = level.getBlockState(pos).getCollisionShape(level, pos);
                collision.put(key, lastShape);
            }
            lastCell = key;
        }
        VoxelShape shape = lastShape;
        if (shape.isEmpty()) return false;
        if (shape == Shapes.block()) return true;
        for (var box : shape.toAabbs()) if (box.contains(x - pos.getX(), y - pos.getY(), z - pos.getZ())) return true;
        return false;
    }

    @Override public boolean pool(double x, double y, double z) {
        float surface = WaterClient.WAVES.level(x, z);
        if (surface >= y && y > surface - 0.65f) return true;
        pos.set(x, y, z);
        return !hidden.contains(pos.asLong()) && source(pos);
    }

    @Override public void impact(double x, double y, double z, float speed, boolean pool) {
        if (pool) WaterPlants.impact(x,y,z,speed);
        var waves=WaterClient.WAVES;
        if (pool && hits++ < 10 && Math.abs(y-waves.level(x,z))<1.25) {
            // The plunging jet does work on the pool. Drive the wave with
            // momentum and entrain air according to excess kinetic energy.
            waves.push(x,z,0.56f+0.052f*speed,-0.23f*speed);
            float energy=Math.max(0,speed*speed-4f);
            waves.aerate(x,z,0.54f+0.064f*speed,0.0045f*energy);
        }
        if (speed > 3 && spray < 3) {
            spray++;
            WaterClient.SPRAY.splash(x, (float) y + 0.08f, z, 0.47f, 0.23f * speed);
        }
    }

    void write(FloatBuffer out) {
        colours.clear();
        out.put(mesh.x).put(mesh.y).put(mesh.z).put(1 + mesh.quads);
        for (int i = 0; i < mesh.quads * 4; i++) out.put(mesh.indices[i]);
        for (int i = 0; i < mesh.vertices * 7; i += 7) {
            float[] p = mesh.points;
            pos.set(mesh.x + (double) p[i], mesh.y + (double) p[i + 1], mesh.z + (double) p[i + 2]);
            int packed = colours.get(pos.asLong());
            if (packed == 0) {
                packed = WaterBiomes.pack(level.getBlockTint(pos, WaterBiomes.WATER)) << 8
                        | level.getBrightness(LightLayer.SKY, pos) << 4 | level.getBrightness(LightLayer.BLOCK, pos);
                colours.put(pos.asLong(), packed);
            }
            float flow = WaterClient.rust == null ? 0x820800 | Math.round(63*p[i+3]) : mesh.flow[i/7];
            out.put(p,i,3).put(flow).put(p,i+4,3).put(packed);
        }
    }
}

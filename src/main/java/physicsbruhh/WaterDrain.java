package physicsbruhh;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.PriorityQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.level.block.CreateFluidSourceEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import physicsbruhh.sim.NativeDrain;
import physicsbruhh.sim.NativeSim;

/** Whole-source volume ledger, including water between the lip and the floor.
 * Rust owns the connected column graph. Only the server thread edits blocks. */
public final class WaterDrain implements AutoCloseable {
    private static final int MAX_OUTLETS=4;
    private static final IdentityHashMap<ServerLevel,Session> sessions=new IdentityHashMap<>();
    private static final Direction[] LATERAL={Direction.WEST,Direction.NORTH,Direction.EAST,Direction.SOUTH};

    /** The velocity at the aperture drives the client FLIP fluid. Zero stops emission. */
    public record Stream(BlockPos intake,BlockPos mouth,BlockPos impact,float speed,int head)
            implements CustomPacketPayload {
        public static final Type<Stream> TYPE=new Type<>(Identifier.fromNamespaceAndPath(PhysicsBruhh.MODID,"spill"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Stream> CODEC=StreamCodec.composite(
                BlockPos.STREAM_CODEC,Stream::intake,BlockPos.STREAM_CODEC,Stream::mouth,
                BlockPos.STREAM_CODEC,Stream::impact,ByteBufCodecs.FLOAT,Stream::speed,
                ByteBufCodecs.VAR_INT,Stream::head,Stream::new);
        @Override public Type<Stream> type(){return TYPE;}
    }

    private static final class Session {
        final ServerLevel level;
        final DrainStore store;
        final DrainChunks chunks;
        final LongOpenHashSet reserved=new LongOpenHashSet();
        final ArrayList<WaterDrain> jobs=new ArrayList<>();
        Session(ServerLevel level) {
            this.level=level;
            chunks=new DrainChunks(level);
            store=level.getDataStorage().computeIfAbsent(DrainStore.TYPE);
            if (NativeSim.available()) for (var item:store.outlets) jobs.add(new WaterDrain(this,item));
        }
    }

    private final Session session;
    private final ServerLevel level;
    private final DrainStore.Outlet saved;
    private final BlockPos intake,mouth;
    private final NativeDrain grid;
    private final LongOpenHashSet dirty=new LongOpenHashSet();
    private final BlockPos.MutableBlockPos probe=new BlockPos.MutableBlockPos();
    private int age,lastLaunch;
    private BlockPos writing,impact;
    private boolean emitting,finished;
    private record Site(BlockPos pos,int distance,int drySteps) {}
    private final PriorityQueue<Site> basin=new PriorityQueue<>(Comparator
            .comparingInt((Site s)->s.pos.getY()).thenComparingInt(Site::distance));
    private final LongOpenHashSet visited=new LongOpenHashSet();
    private final LongOpenHashSet missing=new LongOpenHashSet();

    private WaterDrain(Session session, DrainStore.Outlet outlet) {
        this.session=session;
        level=session.level;
        saved=outlet;
        intake=outlet.intake();
        mouth=outlet.mouth();
        grid=new NativeDrain(intake.getX(),intake.getZ());
        for (var p:saved.flight()) session.reserved.add(p.to().asLong());
    }

    private static boolean enabled(ServerLevel level) {
        return level.getGameRules().get(PhysicsBruhh.DRAIN_WATER.get()) && NativeSim.available();
    }

    @SubscribeEvent public static void conversion(CreateFluidSourceEvent event) {
        if (event.getFluidState().getType().isSame(Fluids.WATER) && enabled(event.getLevel()))
            event.setCanConvert(false);
    }

    @SubscribeEvent public static void unload(LevelEvent.Unload event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        var s=sessions.remove(level);
        if (s!=null) {
            for (var job:s.jobs) job.grid.close();
            s.chunks.close();
        }
    }

    @SubscribeEvent public static void loaded(ChunkEvent.Load event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !level.getServer().isSameThread()) return;
        var s=sessions.get(level);
        if (s==null) return;
        long key=event.getChunk().getPos().pack();
        s.chunks.loaded(key);
        for (var job:s.jobs) if (job.missing.remove(key)) {
            job.dirty.add(key);
            job.resetBasin();
        }
    }

    private static boolean source(BlockState state) {
        return state.is(Blocks.WATER) && state.getFluidState().isSource();
    }
    private static boolean openCell(BlockState state) {
        return state.isAir() || state.is(Blocks.WATER);
    }

    public static void changed(ServerLevel level,BlockPos p,BlockState old,BlockState next) {
        var s=sessions.get(level);
        if (s==null || s.jobs.isEmpty()) return;
        for (var job:s.jobs) {
            if (p.equals(job.writing)) continue;
            if (p.getY()>=job.intake.getY()) {
                if (source(old)==source(next)) continue;
                int x=p.getX()>>4,z=p.getZ()>>4;
                if (job.grid.cached(x,z)) job.dirty.add(ChunkPos.pack(x,z));
            } else if (job.visited.contains(p.asLong()) && (openCell(old)!=openCell(next)
                    || source(old)!=source(next) && !s.reserved.contains(p.asLong()))) {
                job.resetBasin();
            }
        }
    }

    /** Intercept the spread before vanilla places a duplicate waterfall. */
    public static boolean open(ServerLevel level,BlockPos pos,Direction direction) {
        if (!enabled(level) || WaterForces.running(level)) return false;
        BlockPos from=pos.relative(direction.getOpposite());
        if (!source(level.getBlockState(from))) return false;
        var s=sessions.computeIfAbsent(level,Session::new);
        for (var j:s.jobs) {
            if (j.mouth.equals(pos) || j.visited.contains(from.asLong())) return true;
        }
        if (direction!=Direction.DOWN) {
            var bed=level.getBlockState(pos.below());
            if (source(bed)) return true;
            if (!openCell(bed)) {
                // A side opening can have a sill one block thick. Reject a
                // flat floor but allow a pressure jet over its outer edge.
                BlockPos edge=pos.relative(direction);
                if (!level.hasChunkAt(edge) || !level.getBlockState(edge).isAir()
                        || !openCell(level.getBlockState(edge.below()))) return true;
            }
        }
        if (s.jobs.size()>=MAX_OUTLETS) return true;
        int height=1;
        var probe=from.mutable();
        while (probe.getY()<level.getMaxY() && source(level.getBlockState(probe.move(Direction.UP)))) height++;
        var outlet=new DrainStore.Outlet(from.immutable(),pos.immutable(),height,new ArrayList<>());
        s.jobs.add(new WaterDrain(s,outlet));
        s.store.outlets.add(outlet);
        s.store.setDirty();
        return true;
    }

    @SubscribeEvent public static void tick(ServerTickEvent.Post event) {
        for (ServerLevel level:event.getServer().getAllLevels()) {
            var s=sessions.computeIfAbsent(level,Session::new);
            if (s.jobs.isEmpty()) continue;
            s.chunks.tick();
            boolean on=enabled(level);
            for (int i=s.jobs.size()-1;i>=0;i--) {
                var job=s.jobs.get(i);
                if (job.step(on)) continue;
                job.close();
                s.jobs.remove(i);
                s.store.outlets.remove(job.saved);
                s.store.setDirty();
            }
            if (s.jobs.isEmpty()) s.chunks.close();
        }
    }

    private boolean available(BlockPos p) {
        return level.isInWorldBounds(p) && level.getWorldBorder().isWithinBounds(p)
                && session.chunks.request(ChunkPos.containing(p))!=null;
    }

    private boolean sample(ChunkPos pos) {
        LevelChunk chunk=session.chunks.request(pos);
        if (chunk==null) {
            if (!session.chunks.missing(pos)) return false;
            missing.add(pos.pack());
        }
        int base=intake.getY();
        for (int z=pos.z()<<4;z<(pos.z()<<4)+16;z++) for (int x=pos.x()<<4;x<(pos.x()<<4)+16;x++) {
            int top=0,bed=0;
            probe.set(x,base,z);
            if (chunk!=null && level.getWorldBorder().isWithinBounds(probe)) {
                top=saved.highWater();
                probe.setY(base+top-1);
                while (top>0 && !source(chunk.getBlockState(probe))) {
                    top--;
                    probe.move(Direction.DOWN);
                }
                bed=top;
                while (bed>0 && source(chunk.getBlockState(probe))) {
                    bed--;
                    probe.move(Direction.DOWN);
                }
                if (top>0) {
                    probe.setY(base+top);
                    while (probe.getY()<=level.getMaxY() && source(chunk.getBlockState(probe))) {
                        top++;
                        probe.move(Direction.UP);
                    }
                }
            }
            grid.column(x,z,bed,top);
        }
        grid.supply(pos.x(),pos.z());
        return true;
    }

    private boolean write(BlockPos p,BlockState state) {
        writing=p;
        try { return level.setBlockAndUpdate(p,state); }
        finally { writing=null; }
    }

    private boolean vacant(BlockPos p) {
        var b=level.getBlockState(p);
        return openCell(b) && !source(b);
    }

    private void resetBasin() {
        basin.clear(); visited.clear();
    }

    private void offer(BlockPos p,int distance,int drySteps) {
        if (p.getY()>=intake.getY() || !level.isInWorldBounds(p) || !level.getWorldBorder().isWithinBounds(p)
                || !visited.add(p.asLong())) return;
        basin.add(new Site(p,distance,drySteps));
    }

    private void expand(Site site,boolean wet) {
        int travel=wet ? 1 : site.drySteps+1;
        for (Direction d:LATERAL) offer(site.pos.relative(d),site.distance+1,travel);
        offer(site.pos.above(),site.distance+1,travel);
        offer(site.pos.below(),site.distance+1,travel);
    }

    /** A face can advance only from a wet neighbour. Follow a drop before
     * spreading over its rim. Search work is bounded per tick, never by area. */
    private Site destination() {
        for (int n=0;n<64 && !basin.isEmpty();n++) {
            Site site=basin.peek();
            var p=site.pos;
            if (!available(p)) {
                var key=ChunkPos.containing(p);
                if (!session.chunks.missing(key)) return null;
                missing.add(key.pack());
                basin.remove();
                continue;
            }
            basin.remove();
            var state=level.getBlockState(p);
            if (!openCell(state)) continue;
            if (source(state) || session.reserved.contains(p.asLong())) { expand(site,source(state)); continue; }
            var below=p.below();
            if (level.isInWorldBounds(below) && vacant(below) && !session.reserved.contains(below.asLong())) {
                offer(below,site.distance+1,site.drySteps+1);
                basin.add(site);
                continue;
            }
            return site;
        }
        return null;
    }

    private record Trajectory(BlockPos end,int ticks) {}

    /** Ballistic flight to the first floor or liquid. A wall redirects a
     * lateral jet down its face. Sample at most a quarter block per step. */
    private Trajectory trace(double speed) {
        int dx=mouth.getX()-intake.getX(), dz=mouth.getZ()-intake.getZ();
        double x=mouth.getX()+0.5-0.42*dx,z=mouth.getZ()+0.5-0.42*dz;
        double y=mouth.getY()+(dx==0 && dz==0 ? 0.94 : 0.5);
        double vx=dx*speed,vz=dz*speed,vy=dx==0 && dz==0 ? -speed : 0,t=0;
        BlockPos last=mouth;
        while (y>=level.getMinY()) {
            double dt=0.24/(1+Math.abs(vy)+Math.abs(vx)+Math.abs(vz));
            t+=dt;
            if (vx!=0 || vz!=0) {
                probe.set(x+vx*dt,y,z+vz*dt);
                if (!available(probe)) return null;
                if (!openCell(level.getBlockState(probe))) { vx=vz=0; }
                x+=vx*dt; z+=vz*dt;
            }
            y+=vy*dt-4.905*dt*dt;
            vy-=9.81*dt;
            probe.set(x,y,z);
            if (!level.isInWorldBounds(probe)) break;
            if (!available(probe)) return null;
            var state=level.getBlockState(probe);
            if (!openCell(state)) break;
            if (!last.equals(probe)) last=probe.immutable();
            if (source(state)) break;
        }
        return new Trajectory(last,(int)Math.ceil(t*20));
    }

    private void notifyFlow(float speed) {
        if (speed==0 && !emitting) return;
        if (speed>0 && emitting && age%5!=0) return;
        emitting=speed>0;
        PacketDistributor.sendToPlayersNear(level,null,mouth.getX(),mouth.getY(),mouth.getZ(),48,
                new Stream(intake,mouth,impact==null ? mouth : impact,speed,grid.inletHeight()));
    }

    private void land() {
        var flights=saved.flight();
        for (int i=0;i<flights.size();) {
            var drop=flights.get(i);
            if (level.getGameTime()<drop.due() || !available(drop.to())) {i++; continue;}
            BlockPos dest=drop.to();
            if (session.reserved.contains(dest.below().asLong())) {i++; continue;}
            if (!vacant(dest)) {
                // A new obstruction cannot consume a parcel or duplicate it.
                if (!available(drop.from())) {i++;continue;}
                dest=drop.from();
                while (dest.getY()<level.getMaxY() && source(level.getBlockState(dest))) dest=dest.above();
                if (!vacant(dest)) {i++; continue;}
                dirty.add(ChunkPos.containing(dest).pack());
            }
            if (!write(dest,Blocks.WATER.defaultBlockState())) {i++; continue;}
            session.reserved.remove(drop.to().asLong());
            flights.remove(i);
            session.store.setDirty();
        }
    }

    private boolean stop() {
        finished=true;
        notifyFlow(0);
        return !saved.flight().isEmpty();
    }

    private boolean step(boolean enabled) {
        age++;
        land();
        if (finished || !enabled) return stop();
        if (emitting && age-lastLaunch>12) notifyFlow(0);
        if (WaterForces.running(level)) {notifyFlow(0);return true;}
        if (!available(intake) || !available(mouth)) return true;
        if (!source(level.getBlockState(intake)) || !vacant(mouth)) return stop();
        if (!dirty.isEmpty()) {
            var it=dirty.iterator();
            if (sample(ChunkPos.unpack(it.nextLong()))) it.remove();
            return true;
        }
        grid.step(true);
        if (grid.needsChunk()) sample(new ChunkPos(grid.chunkX(),grid.chunkZ()));
        if (grid.exhausted()) return stop();
        if (grid.speed()==0) {notifyFlow(0);return true;}
        float speed=grid.speed();
        if (emitting) notifyFlow(speed);
        if (!grid.ready()) return true;
        BlockPos donor=new BlockPos(grid.x(),intake.getY()+grid.top()-1,grid.z());
        if (!available(donor)) {
            var key=ChunkPos.containing(donor);
            if (session.chunks.missing(key)) dirty.add(key.pack());
            return true;
        }
        if (!source(level.getBlockState(donor))) {
            dirty.add(ChunkPos.containing(donor).pack());
            return true;
        }
        Trajectory jet=trace(speed);
        if (jet==null) return true;
        if (jet.end.getY()>=intake.getY()) return stop();
        impact=jet.end;
        offer(impact,0,0);
        Site site=destination();
        if (site==null) {
            if (basin.isEmpty() && saved.flight().isEmpty()) return stop();
            notifyFlow(0);
            return true;
        }
        // A connected column displaces the same volume at the lip. Commit
        // both ends of that pressure transfer in one tick. A temporary air
        // block at the intake would split a one-layer channel on save/plug.
        // The sub-block drawdown and inlet current live in the surface grid.
        if (!write(donor,Blocks.AIR.defaultBlockState())) {
            dirty.add(ChunkPos.containing(donor).pack());
            basin.add(site);
            return true;
        }
        grid.debit();
        session.reserved.add(site.pos.asLong());
        // Pressure is transmitted through a wet basin. Only the moving
        // front needs to travel over dry ground at the discharge speed.
        int travel=jet.ticks+(int)Math.ceil(site.drySteps/Math.max(1.0,speed)*20);
        saved.flight().add(new DrainStore.Parcel(donor,site.pos,level.getGameTime()+travel));
        session.store.setDirty();
        expand(site,false);
        lastLaunch=age;
        notifyFlow(speed);
        return true;
    }

    @Override public void close() {
        notifyFlow(0);
        grid.close();
    }
}

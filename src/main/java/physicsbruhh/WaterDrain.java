package physicsbruhh;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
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

/** Conservative volume ledger, including water between the lip and the floor.
 * Rust owns the connected column graph. Only the server thread edits blocks. */
public final class WaterDrain implements AutoCloseable {
    private static final int MAX_OUTLETS=4;
    private static final IdentityHashMap<ServerLevel,Session> sessions=new IdentityHashMap<>();
    /** The velocity at the aperture drives the client FLIP fluid. Zero stops emission. */
    public record Stream(BlockPos intake,BlockPos mouth,BlockPos impact,float speed,float head)
            implements CustomPacketPayload {
        public static final Type<Stream> TYPE=new Type<>(Identifier.fromNamespaceAndPath(PhysicsBruhh.MODID,"spill"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Stream> CODEC=StreamCodec.composite(
                BlockPos.STREAM_CODEC,Stream::intake,BlockPos.STREAM_CODEC,Stream::mouth,
                BlockPos.STREAM_CODEC,Stream::impact,ByteBufCodecs.FLOAT,Stream::speed,
                ByteBufCodecs.FLOAT,Stream::head,Stream::new);
        @Override public Type<Stream> type(){return TYPE;}
    }

    private static final class Session {
        final ServerLevel level;
        final DrainStore store;
        final DrainChunks chunks;
        private BasinFlow basin;
        BasinFlow basin() {
            if (basin==null) basin=new BasinFlow(level);
            return basin;
        }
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
    private float head;
    private final LongOpenHashSet missing=new LongOpenHashSet();

    private WaterDrain(Session session, DrainStore.Outlet outlet) {
        this.session=session;
        level=session.level;
        saved=outlet;
        intake=outlet.intake();
        mouth=outlet.mouth();
        grid=new NativeDrain(intake.getX(),intake.getZ());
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
            }
        }
    }

    /** Intercept the spread before vanilla places a duplicate waterfall. */
    public static boolean open(ServerLevel level,BlockPos pos,Direction direction) {
        if (!enabled(level) || WaterForces.running(level)) return false;
        BlockPos from=pos.relative(direction.getOpposite());
        var origin=level.getBlockState(from);
        boolean finite=origin.getBlock() instanceof BasinWater;
        if (!finite && !source(origin)) return false;
        var s=sessions.computeIfAbsent(level,Session::new);
        for (var j:s.jobs) {
            if (!j.mouth.equals(pos)) continue;
            if (j.finished && finite) level.scheduleTick(from,PhysicsBruhh.BASIN.get(),1);
            return true;
        }
        if (direction!=Direction.DOWN) {
            var bed=level.getBlockState(pos.below());
            if (source(bed)) return true;
            if (!openCell(bed)) {
                // A side opening can have a sill one block thick. Reject a
                // flat floor but allow a pressure jet over its outer edge.
                BlockPos edge=pos.relative(direction);
                if (!level.hasChunkAt(edge) || !level.getBlockState(edge).isAir()
                        || !openCell(level.getBlockState(edge.below()))) {
                    if (!finite) spreadSinglePour(s,from);
                    return true;
                }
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

    /** The lip belongs to the free jet. A second face transfer through
     * it would turn the same water into a falling column of basin cells.
     * Scheduled ticks also discover a reopened sill after a plug or reload. */
    static boolean sideFace(ServerLevel level,BlockPos p,BlockPos q,Direction d) {
        var s=sessions.get(level);
        if (s==null) return false;
        for (var job:s.jobs) if (!job.finished && job.mouth.equals(q)) return true;
        if (s.jobs.size()>=MAX_OUTLETS || !enabled(level)
                || !level.getBlockState(p.below()).isSolid() || !level.getBlockState(q.below()).isSolid()) return false;
        var edge=q.relative(d);
        if (!level.hasChunkAt(edge) || !level.getBlockState(edge).isAir()
                || !openCell(level.getBlockState(edge.below()))) return false;
        return open(level,q,d);
    }

    /** Resolve an enclosed tank in the same finite-volume grid as the
     * receiving pool. Check all boundaries before changing any blocks.
     * Larger or unloaded reservoirs keep the sparse cross-chunk solver. */
    private void resolveTank() {
        var cells=new ArrayList<BlockPos>();
        var seen=new LongOpenHashSet();
        cells.add(intake);
        seen.add(intake.asLong());
        for (int i=0;i<cells.size();i++) {
            BlockPos p=cells.get(i);
            for (var d:Direction.values()) {
                BlockPos q=p.relative(d);
                if (q.equals(mouth) || !seen.add(q.asLong())) continue;
                if (!level.isInWorldBounds(q) || !level.hasChunkAt(q)
                        || !level.getWorldBorder().isWithinBounds(q)) return;
                var b=level.getBlockState(q);
                if (source(b)) {
                    if (q.getY()<intake.getY() || cells.size()>=BasinFlow.LIMIT/2) return;
                    cells.add(q);
                } else if (b.isAir() ? d!=Direction.UP : !b.getFluidState().isEmpty()) return;
            }
        }
        var water=BasinWater.state(BasinWater.FULL);
        for (var p:cells) {
            level.setBlock(p,water,Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE);
            session.basin().wake(p);
        }
    }

    /** A single bucket on a level floor can spread without a lower outlet.
     * Connected source columns and active intakes belong to the reservoir. */
    private static void spreadSinglePour(Session s,BlockPos from) {
        for (var job:s.jobs) if (job.intake.equals(from)) return;
        var level=s.level;
        if (openCell(level.getBlockState(from.below()))) return;
        for (Direction side:Direction.values()) {
            var next=from.relative(side);
            if (!level.hasChunkAt(next) || source(level.getBlockState(next))) return;
            if (side.getAxis().isHorizontal() && level.getBlockState(next).isAir()
                    && openCell(level.getBlockState(next.below()))) return;
        }
        level.setBlockAndUpdate(from,BasinWater.state(BasinWater.FULL));
    }

    static void wake(ServerLevel level,BlockPos p) {
        if (NativeSim.available()) sessions.computeIfAbsent(level,Session::new).basin().wake(p);
    }

    @SubscribeEvent public static void tick(ServerTickEvent.Post event) {
        for (ServerLevel level:event.getServer().getAllLevels()) {
            var s=sessions.computeIfAbsent(level,Session::new);
            if (s.basin!=null) s.basin.step();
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

    private record Trajectory(BlockPos end,int ticks) {}

    /** Ballistic flight to the first floor or liquid. A wall redirects a
     * lateral jet down its face. Sample at most a quarter block per step. */
    private Trajectory trace(double speed) {
        int dx=mouth.getX()-intake.getX(), dz=mouth.getZ()-intake.getZ();
        double x=mouth.getX()+0.5-0.42*dx,z=mouth.getZ()+0.5-0.42*dz;
        boolean sideOutlet=dx!=0 || dz!=0;
        double y=mouth.getY()+(sideOutlet ? grid.centre() : 0.94);
        boolean sill=sideOutlet && !openCell(level.getBlockState(mouth.below()));
        double vx=dx*speed,vz=dz*speed,vy=dx==0 && dz==0 ? -speed : 0,t=0;
        BlockPos last=mouth;
        while (y>=level.getMinY()) {
            double dt=0.24/(1+Math.abs(vy)+Math.abs(vx)+Math.abs(vz));
            t+=dt;
            if (vx!=0 || vz!=0) {
                probe.set(x+vx*dt,y,z+vz*dt);
                if (!available(probe)) return null;
                var side=level.getBlockState(probe);
                if (!openCell(side) && BasinWater.amount(side)==0) { vx=vz=0; }
                x+=vx*dt; z+=vz*dt;
            }
            y+=vy*dt-4.905*dt*dt;
            vy-=9.81*dt;
            // Shallow water runs along the sill until it clears the edge.
            if (sill && y<mouth.getY()+0.055 && Math.floor(x)==mouth.getX()
                    && Math.floor(z)==mouth.getZ()) {
                // A plug directly against the outer lip leaves no exit.
                if (vx==0 && vz==0) return null;
                y=mouth.getY()+0.055;
                vy=0;
            }
            probe.set(x,y,z);
            if (!level.isInWorldBounds(probe)) break;
            if (!available(probe)) return null;
            var state=level.getBlockState(probe);
            int amount=BasinWater.amount(state);
            if (amount==0 && !openCell(state)) break;
            if (!last.equals(probe)) last=probe.immutable();
            if (source(state) || amount>0 && (y-probe.getY())*BasinWater.FULL<=amount) break;
        }
        return new Trajectory(last,(int)Math.ceil(t*20));
    }

    private void notifyFlow(float speed) {
        if (speed==0 && !emitting) return;
        if (speed>0 && emitting && age%5!=0) return;
        emitting=speed>0;
        PacketDistributor.sendToPlayersNear(level,null,mouth.getX(),mouth.getY(),mouth.getZ(),48,
                new Stream(intake,mouth,impact==null ? mouth : impact,speed,head));
    }

    /** A parcel carries up to a cubic metre. Deposit into the actual
     * impact column, retaining sub-block amounts in flight. All lateral travel
     * happens through wet faces in BasinFlow after landing. */
    private void land() {
        var flights=saved.flight();
        if (flights.isEmpty()) return;
        float speed=flights.getFirst().speed();
        // Keep the unused fraction of this tick when crossing a vertical
        // cell boundary or starting the next parcel. Round up by at most
        // one quantum to keep up with the discharge at the mouth.
        int budget=speed==0 ? BasinWater.FULL :
                (int)Math.ceil(BasinWater.FULL*0.05*0.62*speed);
        while (budget>0 && !flights.isEmpty()) {
            var drop=flights.getFirst();
            if (level.getGameTime()<drop.due() || !available(drop.to())) return;
            BlockPos dest=drop.to();
            int cap=intake.getY();
            while (dest.getY()<cap && full(dest)) dest=dest.above();
            // Return obstructed parcels to the reservoir. Do not lose or
            // duplicate fractional water if the player plugs a landing site.
            boolean refund=!accepts(dest) || dest.getY()>=cap;
            if (refund) {
                if (!available(drop.from())) return;
                dest=drop.from();
                while (dest.getY()<level.getMaxY() && full(dest)) dest=dest.above();
                if (!accepts(dest)) return;
            }
            int old=BasinWater.amount(level.getBlockState(dest));
            int add=Math.min(drop.remaining(),Math.min(refund ? BasinWater.FULL : budget,BasinWater.FULL-old));
            if (add<=0) return;
            BlockState state=refund && old+add==BasinWater.FULL ? Blocks.WATER.defaultBlockState()
                    : BasinWater.state(old+add);
            if (!write(dest,state)) return;
            if (refund) dirty.add(ChunkPos.containing(dest).pack());
            else {
                float vertical=mouth.getY()<intake.getY() ? drop.speed() : 0;
                double fall=Math.max(0,mouth.getY()+0.5-dest.getY()-(double)old/BasinWater.FULL);
                float normal=(float)Math.sqrt(vertical*vertical+19.62*fall);
                session.basin().deposit(dest,mouth.getX()-intake.getX(),mouth.getZ()-intake.getZ(),
                        drop.speed(),normal,add,old+add);
            }
            if (add==drop.remaining()) flights.removeFirst();
            else flights.set(0,new DrainStore.Parcel(drop.from(),drop.to(),drop.due(),drop.remaining()-add,drop.speed()));
            session.store.setDirty();
            budget-=add;
        }
    }

    private boolean accepts(BlockPos p) {
        var state=level.getBlockState(p);
        return state.isAir() || BasinWater.amount(state)>0;
    }

    private boolean full(BlockPos p) {
        var state=level.getBlockState(p);
        return source(state) || BasinWater.amount(state)==BasinWater.FULL;
    }

    private boolean stop() {
        finished=true;
        notifyFlow(0);
        return !saved.flight().isEmpty();
    }

    /** Draw from the free surface directly over the port. Neighbouring
     * columns must refill it through the face solver. No distant donor
     * can maintain pressure after this column becomes shallow. */
    private boolean localStep(int amount) {
        BlockPos top=intake;
        int depth=amount;
        while (amount==BasinWater.FULL && top.getY()<level.getMaxY()) {
            int above=BasinWater.amount(level.getBlockState(top.above()));
            if (above==0) break;
            top=top.above();
            depth+=above;
            amount=above;
        }
        head=(float)depth/BasinWater.FULL;
        int take=Math.min(BasinWater.FULL,grid.sideDischarge(depth));
        float speed=grid.speed();
        if (take==0) {
            if (emitting) notifyFlow(speed);
            return true;
        }
        Trajectory jet=trace(speed);
        if (jet==null || jet.end.getY()>=intake.getY()
                || saved.flight().size()>jet.ticks+2
                || full(jet.end) && jet.end.getY()+1>=intake.getY()) {
            notifyFlow(0);
            return true;
        }
        // The freshly replenished top film can be thinner than one
        // tick's discharge. Continue into the full cell underneath.
        // If a block update intervenes, only book what actually left.
        int first=Math.min(amount,take);
        if (!write(top,BasinWater.state(amount-first))) return true;
        if (first<take) {
            BlockPos below=top.below();
            if (BasinWater.amount(level.getBlockState(below))!=BasinWater.FULL
                    || !write(below,BasinWater.state(BasinWater.FULL-(take-first)))) take=first;
        }
        impact=jet.end;
        saved.flight().add(new DrainStore.Parcel(top,impact,level.getGameTime()+jet.ticks,take,speed));
        session.store.setDirty();
        lastLaunch=age;
        notifyFlow(speed);
        return true;
    }

    private boolean step(boolean enabled) {
        age++;
        land();
        if (finished || !enabled) return stop();
        if (WaterForces.running(level)) {notifyFlow(0);return true;}
        if (!available(intake) || !available(mouth)) {notifyFlow(0);return true;}
        if (!vacant(mouth)) return stop();
        boolean side=intake.getY()==mouth.getY();
        if (side && age==1 && source(level.getBlockState(intake))) resolveTank();
        var state=level.getBlockState(intake);
        if (side && BasinWater.amount(state)>0) return localStep(BasinWater.amount(state));
        if (!source(state)) return stop();
        if (emitting && age-lastLaunch>12) notifyFlow(0);
        if (!dirty.isEmpty()) {
            var it=dirty.iterator();
            if (sample(ChunkPos.unpack(it.nextLong()))) it.remove();
            return true;
        }
        if (side) grid.stepSide();
        else grid.step(true);
        head=grid.inletHeight();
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
        // Back pressure. Do not keep issuing parcels while the impact
        // column cannot accept water or a chunk is waiting to load.
        if (saved.flight().size()>jet.ticks+2 || full(impact) && impact.getY()+1>=intake.getY()) {
            notifyFlow(0);
            return true;
        }
        // A connected column displaces the same volume at the lip. Commit
        // both ends of that pressure transfer in one tick. A temporary air
        // block at the intake would split a one-layer channel on save/plug.
        // The sub-block drawdown and inlet current live in the surface grid.
        if (!write(donor,Blocks.AIR.defaultBlockState())) {
            dirty.add(ChunkPos.containing(donor).pack());
            return true;
        }
        grid.debit();
        saved.flight().add(new DrainStore.Parcel(donor,impact,level.getGameTime()+jet.ticks,BasinWater.FULL,speed));
        session.store.setDirty();
        lastLaunch=age;
        notifyFlow(speed);
        return true;
    }

    @Override public void close() {
        notifyFlow(0);
        grid.close();
    }
}

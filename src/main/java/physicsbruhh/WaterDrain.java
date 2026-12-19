package physicsbruhh;

import static physicsbruhh.sim.NativeDrain.*;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.PriorityQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.level.block.CreateFluidSourceEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import physicsbruhh.sim.NativeDrain;
import physicsbruhh.sim.NativeSim;

/** Opt-in finite reservoirs. Vanilla flowing levels form the visible stream.
 * Only full water sources count towards the transferable volume. */
public final class WaterDrain {
    private static final IdentityHashMap<ServerLevel,ArrayList<WaterDrain>> jobs=new IdentityHashMap<>();
    private static final int MAX_OUTLETS=4, SCAN=64, MAX_RECEIVERS=131072;
    private static final Direction[] LATERAL={Direction.WEST,Direction.NORTH,Direction.EAST,Direction.SOUTH};
    private final ServerLevel level;
    private final BlockPos intake, mouth;
    private final NativeDrain grid=new NativeDrain();
    private final int[] discover=new int[COUNT];
    private final boolean[] seen=new boolean[COUNT];
    private int head,tail,age,travel,highWater;
    private final BlockPos.MutableBlockPos probe=new BlockPos.MutableBlockPos();

    // A receiving site is reached through actual contiguous flooded voxels.
    // Keep its parent so a newly built dam immediately invalidates that route.
    private record Site(BlockPos pos, Site parent, int distance) {}
    private final PriorityQueue<Site> basin=new PriorityQueue<>(Comparator
            .comparingInt((Site s)->s.pos.getY()).thenComparingInt(Site::distance));
    private final LongOpenHashSet visited=new LongOpenHashSet();
    private BlockPos landing;

    private WaterDrain(ServerLevel level,BlockPos from,BlockPos mouth) {
        this.level=level; this.intake=from.immutable(); this.mouth=mouth.immutable();
        enqueue(CENTRE);
    }

    private static boolean enabled(ServerLevel level) {
        return level.getGameRules().get(PhysicsBruhh.DRAIN_WATER.get()) && NativeSim.available();
    }

    @SubscribeEvent public static void conversion(CreateFluidSourceEvent event) {
        if (event.getFluidState().getType().isSame(Fluids.WATER) && enabled(event.getLevel()))
            event.setCanConvert(false);
    }
    @SubscribeEvent public static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) jobs.remove(level);
    }

    /** Called only when the game's own fluid checks have found a spillway. */
    public static void open(ServerLevel level,BlockPos pos,Direction direction) {
        if (!enabled(level) || WaterForces.running(level)) return;
        BlockPos from=pos.relative(direction.getOpposite());
        if (!source(level,from) || !level.hasChunkAt(pos.below())) return;
        // A flat puddle spreading along the floor is not a breach.
        if (direction!=Direction.DOWN && (!openCell(level,pos.below()) || source(level,pos.below()))) return;
        var active=jobs.computeIfAbsent(level,k->new ArrayList<>());
        if (active.size()>=MAX_OUTLETS) return;
        for (var job:active) if (job.mouth.equals(pos)) return;
        active.add(new WaterDrain(level,from,pos));
    }

    @SubscribeEvent public static void tick(ServerTickEvent.Post event) {
        var it=jobs.entrySet().iterator();
        while (it.hasNext()) {
            var entry=it.next();
            ServerLevel level=entry.getKey();
            if (level.getServer()!=event.getServer()) continue;
            if (!enabled(level)) { it.remove(); continue; }
            if (!WaterForces.running(level)) entry.getValue().removeIf(job->!job.step());
            if (entry.getValue().isEmpty()) it.remove();
        }
    }

    private static boolean source(ServerLevel level,BlockPos p) {
        var s=level.getBlockState(p);
        return s.is(Blocks.WATER) && s.getFluidState().isSource();
    }
    private static boolean openCell(ServerLevel level,BlockPos p) {
        var s=level.getBlockState(p);
        return s.isAir() || s.is(Blocks.WATER);
    }
    private boolean loaded(BlockPos p) {
        return level.isInWorldBounds(p) && level.getWorldBorder().isWithinBounds(p) && level.hasChunkAt(p);
    }
    private void enqueue(int k) {
        if (!seen[k]) { seen[k]=true; discover[tail++]=k; }
    }
    private BlockPos.MutableBlockPos column(int k) {
        return probe.set(intake.getX()+k%WIDTH-WIDTH/2,intake.getY(),intake.getZ()+k/WIDTH-WIDTH/2);
    }
    // Relative to the sill, cache the bottom and exclusive top of one
    // uninterrupted run of sources. A shelf may be higher than the outlet.
    private int measure(int k) {
        if (!loaded(column(k))) return 0;
        if (k==CENTRE) {
            int top=0;
            while (probe.getY()<=level.getMaxY() && source(level,probe)) {
                top++;
                probe.move(Direction.UP);
            }
            highWater=Math.max(highWater,top);
            return top;
        }
        int top=highWater;
        column(k).move(Direction.UP,top-1);
        while (top>0 && !source(level,probe)) {
            top--;
            probe.move(Direction.DOWN);
        }
        int bed=top;
        while (bed>0 && source(level,probe)) {
            bed--;
            probe.move(Direction.DOWN);
        }
        grid.bed(k,bed);
        return top;
    }

    private boolean connected(int donor) {
        int entry=grid.depth(donor)-1;
        for (int k=donor;;) {
            int parent=grid.parent(k);
            int exit=k==CENTRE ? 0 : Math.max(grid.bed(k),grid.bed(parent));
            if (!loaded(column(k))) { grid.depth(k,0); return false; }
            // Verify the exact vertical interval between successive overlaps.
            probe.move(Direction.UP,Math.min(entry,exit));
            for (int j=Math.abs(entry-exit); j>=0; j--) {
                if (!source(level,probe)) {
                    grid.depth(k,measure(k));
                    return false;
                }
                probe.move(Direction.UP);
            }
            if (k==CENTRE) return true;
            k=parent;
            entry=exit;
        }
    }

    private void scan() {
        for (int i=0;i<SCAN && head<tail;i++) {
            int k=discover[head++], d=measure(k);
            grid.depth(k,d);
            if (d==0) continue;
            if (k%WIDTH>0) enqueue(k-1);
            if (k%WIDTH+1<WIDTH) enqueue(k+1);
            if (k>=WIDTH) enqueue(k-WIDTH);
            if (k+WIDTH<COUNT) enqueue(k+WIDTH);
        }
    }

    private boolean offer(BlockPos p,Site parent) {
        if (p.getY()>=intake.getY() || visited.size()>=MAX_RECEIVERS || !loaded(p)
                || !visited.add(p.asLong()) || !openCell(level,p)) return false;
        basin.add(new Site(p,parent,parent==null ? 0 : parent.distance+1));
        return true;
    }
    private void expand(Site site) {
        for (var d:LATERAL) offer(site.pos.relative(d),site);
        offer(site.pos.above(),site);
        offer(site.pos.below(),site);
    }

    private boolean step() {
        if (!loaded(intake) || !loaded(mouth) || !source(level,intake) || !openCell(level,mouth)) return false;
        scan();
        if (landing==null) {
            BlockPos p=mouth;
            while (loaded(p.below()) && openCell(level,p.below())) p=p.below();
            if (p.getY()>=intake.getY() || !loaded(p.below())) return false;
            landing=p;
            // Do not fill the bottom the instant a high opening appears.
            travel=(int)Math.ceil(20*Math.sqrt(2.0*(intake.getY()-p.getY())/9.81));
            offer(p,null);
        }
        if (++age<travel) return true;
        if (basin.isEmpty()) return false;
        int donor=grid.plan(0);
        if (donor<0) return false;
        if (!grid.ready()) return true;
        // Recheck the shaft and both ends immediately before each debit.
        for (int y=landing.getY();y<=mouth.getY();y++)
            if (!openCell(level,probe.set(mouth.getX(),y,mouth.getZ()))) return false;
        if (!connected(donor)) return true;
        int d=grid.depth(donor);
        BlockPos take=column(donor).above(d-1).immutable();
        for (int i=0;i<64 && !basin.isEmpty();i++) {
            Site site=basin.remove();
            BlockPos dest=site.pos;
            if (!loaded(dest) || !openCell(level,dest)) continue;
            if (source(level,dest)) {expand(site); continue;}
            if (loaded(dest.below()) && openCell(level,dest.below()) && !source(level,dest.below())) {
                // Step down a ledge before pooling at its lip.
                // Keep the drop in the chain, including the dry lip. If
                // another route already owns this drop it expands back up.
                if (offer(dest.below(),site)) basin.add(site);
                continue;
            }
            boolean valid=true;
            for (Site child=site;child.parent!=null;child=child.parent) {
                BlockPos prev=child.parent.pos;
                boolean falling=prev.getY()>child.pos.getY();
                if (!loaded(prev) || !(falling ? openCell(level,prev) : source(level,prev))) {
                    valid=false;
                    break;
                }
            }
            if (!valid) continue;
            if (!level.setBlockAndUpdate(take,Blocks.AIR.defaultBlockState())) return false;
            if (!openCell(level,dest) || source(level,dest) ||
                    !level.setBlockAndUpdate(dest,Blocks.WATER.defaultBlockState())) {
                level.setBlockAndUpdate(take,Blocks.WATER.defaultBlockState());
                return false;
            }
            grid.depth(donor, d-1 > grid.bed(donor) ? d-1 : 0);
            grid.debit();
            expand(site);
            return donor!=CENTRE || d>1;
        }
        return !basin.isEmpty();
    }
}

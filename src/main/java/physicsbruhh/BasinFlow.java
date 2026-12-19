package physicsbruhh;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import physicsbruhh.sim.NativeBasin;

/** Scheduled block ticks wake the frontier. One JNI call solves all faces
 * from the same world snapshot. Sleeping cells cost no simulation time. */
final class BasinFlow {
    private static final Direction[] FACES={Direction.DOWN,Direction.UP,Direction.WEST,Direction.EAST,
            Direction.NORTH,Direction.SOUTH};
    static final int LIMIT=512;
    private final ServerLevel level;
    private final LongOpenHashSet active=new LongOpenHashSet();
    private final Long2FloatOpenHashMap impulse=new Long2FloatOpenHashMap();
    private final Long2LongOpenHashMap motion=new Long2LongOpenHashMap();
    private final Long2IntOpenHashMap index=new Long2IntOpenHashMap();
    private final NativeBasin grid=new NativeBasin(7*LIMIT);
    private final long[] positions=new long[7*LIMIT];
    private final int[] amounts=new int[7*LIMIT];
    private int count;

    BasinFlow(ServerLevel level) {
        this.level=level;
        index.defaultReturnValue(-1);
    }

    void wake(BlockPos p) {
        if (active.size()<LIMIT) active.add(p.asLong());
        else level.scheduleTick(p,PhysicsBruhh.BASIN.get(),1);
    }

    void deposit(BlockPos p,int dx,int dz,float speed,float normalSpeed,int added,int total) {
        long key=p.asLong(), old=motion.get(key);
        float vx=Float.intBitsToFloat((int)old), vz=Float.intBitsToFloat((int)(old>>>32));
        float mix=(float)added/total;
        // The plunging jet loses horizontal momentum to the splash and bed.
        vx+=(dx*speed*0.48f-vx)*mix;
        vz+=(dz*speed*0.48f-vz)*mix;
        motion.put(key,Integer.toUnsignedLong(Float.floatToIntBits(vx))|((long)Float.floatToIntBits(vz)<<32));
        impulse.addTo(key,added*normalSpeed);
        activate(p);
    }

    private void activate(BlockPos p) {
        // A ticket can keep a distant receiving chunk loaded but outside
        // the block-ticking radius. Wake now and retain a saved tick for reload.
        wake(p);
        level.scheduleTick(p,PhysicsBruhh.BASIN.get(),1);
    }

    private int sample(BlockPos p) {
        long key=p.asLong();
        int i=index.get(key);
        if (i>=0) return i;
        var state=level.getBlockState(p);
        int amount=BasinWater.amount(state);
        if (amount==0 && !state.isAir()) return -1;
        i=count++;
        positions[i]=key;
        amounts[i]=amount;
        index.put(key,i);
        grid.cell(i,amount,motion.get(key));
        grid.impact(i,impulse.get(key));
        return i;
    }

    void step() {
        if (active.isEmpty()) return;
        count=0;
        index.clear();
        var block=PhysicsBruhh.BASIN.get();
        for (var it=active.iterator();it.hasNext();) {
            var p=BlockPos.of(it.nextLong());
            if (!level.hasChunkAt(p) || !level.getBlockState(p).is(block)) continue;
            int i=sample(p);
            for (int d=0;d<6;d++) {
                var q=p.relative(FACES[d]);
                if (!level.isInWorldBounds(q) || !level.getWorldBorder().isWithinBounds(q)) continue;
                if (!level.hasChunkAt(q)) {
                    level.scheduleTick(p,block,20);
                    continue;
                }
                int j=sample(q);
                if (j<0) continue;
                if (d>=2 && amounts[j]==0 && WaterDrain.sideFace(level,p,q,FACES[d])) continue;
                grid.link(i,d,j);
            }
        }
        active.clear();
        impulse.clear();
        if (count==0) return;
        grid.step(count);
        for (int i=0;i<count;i++) {
            long key=positions[i];
            int n=grid.amount(i);
            if (n==amounts[i]) {
                motion.remove(key);
                continue;
            }
            var p=BlockPos.of(key);
            // Suppress recursive fluid updates during the batch. Wake faces
            // explicitly after applying all transfers, including vacated cells.
            level.setBlock(p,BasinWater.state(n),Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE);
            if (grid.motion(i)==0) motion.remove(key);
            else motion.put(key,grid.motion(i));
        }
        for (int i=0;i<count;i++) {
            if (grid.amount(i)==amounts[i]) continue;
            var p=BlockPos.of(positions[i]);
            if (grid.amount(i)>0) activate(p);
            for (Direction face:FACES) {
                var q=p.relative(face);
                if (level.hasChunkAt(q) && level.getBlockState(q).is(block)) activate(q);
            }
        }
    }
}

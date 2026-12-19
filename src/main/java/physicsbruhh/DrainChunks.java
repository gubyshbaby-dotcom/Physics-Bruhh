package physicsbruhh;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/** Per dimension, shared by all outlets. A cold read only inspects the status
 * tag. Never follow a shoreline by requesting generation of missing land. */
final class DrainChunks implements AutoCloseable {
    static final TicketType TICKET=new TicketType(TicketType.NO_TIMEOUT,TicketType.FLAG_LOADING);
    private static final int WINDOW=12;
    private final ServerLevel level;
    private final LinkedHashMap<ChunkPos,Integer> tickets=new LinkedHashMap<>(16,0.75f,true);
    private final LinkedHashMap<ChunkPos,CompletableFuture<Boolean>> scans=new LinkedHashMap<>();
    private final LongOpenHashSet absent=new LongOpenHashSet();
    private int tick, nextLoad;

    DrainChunks(ServerLevel level) { this.level=level; }

    void tick() {
        tick++;
        var it=tickets.entrySet().iterator();
        while (it.hasNext()) {
            var e=it.next();
            if (tick-e.getValue()<60) break;
            level.getChunkSource().removeTicketWithRadius(TICKET,e.getKey(),0);
            it.remove();
        }
    }

    void loaded(long pos) { absent.remove(pos); }
    boolean missing(ChunkPos p) { return absent.contains(p.pack()); }

    LevelChunk request(ChunkPos p) {
        var source=level.getChunkSource();
        LevelChunk chunk=source.getChunkNow(p.x(),p.z());
        if (tickets.containsKey(p)) {
            tickets.put(p,tick);
            return chunk;
        }
        if (chunk!=null) return chunk;
        if (missing(p) || !level.getWorldBorder().isWithinBounds(p)) {
            absent.add(p.pack());
            return null;
        }
        var pending=scans.get(p);
        if (pending==null) {
            if (scans.size()>=WINDOW) scans.remove(scans.keySet().iterator().next());
            var tag=new CollectFields(new FieldSelector(StringTag.TYPE,"Status"));
            pending=source.chunkScanner().scanChunk(p,tag).thenApply(v ->
                tag.getResult() instanceof CompoundTag nbt &&
                    "minecraft:full".equals(nbt.getStringOr("Status","")));
            scans.put(p,pending);
            return null;
        }
        if (!pending.isDone()) return null;
        if (pending.isCompletedExceptionally()) {
            // An I/O error is not proof of an empty chunk.
            scans.remove(p);
            return null;
        }
        if (!pending.getNow(false)) {
            scans.remove(p);
            absent.add(p.pack());
            return null;
        }
        if (tick<nextLoad) return null;
        if (tickets.size()>=WINDOW) {
            ChunkPos oldest=tickets.keySet().iterator().next();
            if (tick-tickets.get(oldest)<2) return null;
            tickets.remove(oldest);
            source.removeTicketWithRadius(TICKET,oldest,0);
        }
        scans.remove(p);
        nextLoad=tick+3;
        source.addTicketWithRadius(TICKET,p,0);
        tickets.put(p,tick);
        return null;
    }

    @Override public void close() {
        for (ChunkPos p:tickets.keySet()) level.getChunkSource().removeTicketWithRadius(TICKET,p,0);
        tickets.clear();
        scans.clear();
        absent.clear();
    }
}

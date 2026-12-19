package physicsbruhh;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/** The sparse connectivity graph can be rebuilt. A unit in flight has already
 * left the reservoir and must survive a save, shutdown or plug at the mouth. */
final class DrainStore extends SavedData {
    record Parcel(BlockPos from, BlockPos to, long due, int remaining, float speed) {
        static final Codec<Parcel> CODEC=RecordCodecBuilder.create(i->i.group(
                BlockPos.CODEC.fieldOf("from").forGetter(Parcel::from),
                BlockPos.CODEC.fieldOf("to").forGetter(Parcel::to),
                Codec.LONG.fieldOf("due").forGetter(Parcel::due),
                Codec.intRange(1,BasinWater.FULL).optionalFieldOf("remaining",BasinWater.FULL).forGetter(Parcel::remaining),
                Codec.floatRange(0,512).optionalFieldOf("speed",0f).forGetter(Parcel::speed)).apply(i,Parcel::new));
    }

    record Outlet(BlockPos intake, BlockPos mouth, int highWater, List<Parcel> flight) {
        static final Codec<Outlet> CODEC=RecordCodecBuilder.create(i->i.group(
                BlockPos.CODEC.fieldOf("intake").forGetter(Outlet::intake),
                BlockPos.CODEC.fieldOf("mouth").forGetter(Outlet::mouth),
                Codec.intRange(1,4096).fieldOf("height").forGetter(Outlet::highWater),
                Parcel.CODEC.listOf().fieldOf("flight").forGetter(Outlet::flight))
                .apply(i,(a,b,h,c)->new Outlet(a,b,h,new ArrayList<>(c))));
    }

    static final SavedDataType<DrainStore> TYPE=new SavedDataType<>(
            Identifier.fromNamespaceAndPath(PhysicsBruhh.MODID,"outlets"),
            ()->new DrainStore(List.of()),Outlet.CODEC.listOf().xmap(DrainStore::new,s->s.outlets));
    final List<Outlet> outlets;
    private DrainStore(List<Outlet> outlets) { this.outlets=new ArrayList<>(outlets); }
}

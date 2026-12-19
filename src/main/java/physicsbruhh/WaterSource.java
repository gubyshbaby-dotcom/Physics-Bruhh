package physicsbruhh;

import net.minecraft.core.BlockPos;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** A persistent nozzle. Only the outlet and its launch velocity (blocks/s) go over the wire. */
public final class WaterSource extends Entity {
    private static final EntityDataAccessor<Vector3fc> JET =
            SynchedEntityData.defineId(WaterSource.class, EntityDataSerializers.VECTOR3);

    public WaterSource(EntityType<? extends WaterSource> type, Level level) {
        super(type, level);
        noPhysics = true;
        setNoGravity(true);
    }

    @Override protected void defineSynchedData(SynchedEntityData.Builder data) {
        data.define(JET, new Vector3f(0, 7, 0));
    }

    public Vector3fc velocity() { return entityData.get(JET); }

    @Override protected void readAdditionalSaveData(ValueInput input) {
        Vector3f v = new Vector3f(input.getFloatOr("Vx", 0), input.getFloatOr("Vy", 7), input.getFloatOr("Vz", 0));
        if (!v.isFinite()) v.set(0, 7, 0);
        if (v.lengthSquared() > 144) v.normalize(12);
        entityData.set(JET, v);
    }

    @Override protected void addAdditionalSaveData(ValueOutput out) {
        Vector3fc v = velocity();
        out.putFloat("Vx", v.x());
        out.putFloat("Vy", v.y());
        out.putFloat("Vz", v.z());
    }

    // The server traces only the uninterrupted core of the jet. It never trusts a client's
    // particles for gameplay and never loads terrain to look for something to push.
    private final Vec3[] path = new Vec3[25];

    @Override public void tick() {
        super.tick();
        if (!(level() instanceof ServerLevel level) || tickCount % 3 != 0) return;
        Vector3fc v = velocity();
        Vec3 start = position();
        path[0] = start;
        AABB bounds = getBoundingBox();
        int n = 0;
        for (int i = 1; i < path.length; i++) {
            double t = Math.min(tickCount * 0.05, i * 0.1);
            Vec3 b = start.add(v.x() * t, v.y() * t - 4.905 * t * t, v.z() * t);
            if (start.distanceToSqr(b) > 16 * 16 || !level.isLoaded(BlockPos.containing(b))) break;
            var hit = level.clip(new ClipContext(path[n], b, ClipContext.Block.COLLIDER, ClipContext.Fluid.SOURCE_ONLY, this));
            Vec3 end = hit.getLocation();
            path[++n] = end;
            bounds = bounds.minmax(new AABB(path[n - 1], end));
            if (hit.getType() != HitResult.Type.MISS || t >= tickCount * 0.05) break;
        }
        for (Entity e : level.getEntities(this, bounds.inflate(1.0),
                other -> (other instanceof LivingEntity || other instanceof ItemEntity) && other.isAlive() && !other.isSpectator())) {
            PlayerJetHit pose = e instanceof Player player ? new PlayerJetHit(player) : null;
            AABB box = e.getBoundingBox().inflate(pose==null ? 0.22 : 1.0);
            for (int i = 1; i <= n; i++) {
                if (!box.contains(path[i - 1]) && box.clip(path[i - 1], path[i]).isEmpty()) continue;
                if (pose!=null && !pose.intersects(path[i-1],path[i])) continue;
                if (e.isOnFire()) e.extinguishFire();
                if (e instanceof ItemEntity || e.isPushable()) {
                    Vec3 impulse = path[i].subtract(path[i - 1]).scale(0.5).subtract(e.getDeltaMovement());
                    if (impulse.lengthSqr()>0.05 && (tickCount+e.getId())%15<3)
                        WaterForces.knock(level,e,impulse.x*20,impulse.y*20,impulse.z*20);
                    e.push(impulse.scale(e instanceof ItemEntity ? 0.56 : 0.28));
                }
                break;
            }
        }
    }

    @Override public boolean hurtServer(ServerLevel level, DamageSource source, float damage) { return false; }
}

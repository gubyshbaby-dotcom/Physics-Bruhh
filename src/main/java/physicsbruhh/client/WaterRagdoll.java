package physicsbruhh.client;

import com.google.common.reflect.TypeToken;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.context.ContextKey;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.renderstate.RegisterRenderStateModifiersEvent;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import physicsbruhh.PhysicsBruhh;
import physicsbruhh.WaterForces;

/** The server moves the entity. A constrained articulated body follows its
 * centre of mass on the client, including during rendering of armour layers. */
public final class WaterRagdoll {
    private static final String[] BIPED = {"right_arm", "left_arm", "right_leg", "left_leg"};
    private static final String[] QUAD = {"right_front_leg", "left_front_leg", "right_hind_leg", "left_hind_leg"};
    private static final Map<Integer,Body> bodies = new HashMap<>();
    private static final ContextKey<Frame> KEY = new ContextKey<>(Identifier.fromNamespaceAndPath(PhysicsBruhh.MODID, "ragdoll"));
    private static final Vec3 UP = new Vec3(0,1,0);
    private record Frame(Quaternionf rotation, Quaternionf[] joints, float blend, float height) {}

    static void register(RegisterRenderStateModifiersEvent event) {
        event.registerEntityModifier(new TypeToken<LivingEntityRenderer<LivingEntity,LivingEntityRenderState,?>>() {},
                (LivingEntity entity, LivingEntityRenderState state) -> {
                    var b = bodies.get(entity.getId());
                    if (state.deathTime > 0 && !entity.isPassenger() && b == null && bodies.size()<48
                            && Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity)
                            instanceof LivingEntityRenderer<?,?,?> renderer && renderer.getModel().root().hasChild("body")) {
                        Vec3 velocity = entity.getDeltaMovement().scale(20);
                        if (velocity.horizontalDistanceSqr()<0.5)
                            velocity = velocity.add(entity.getViewVector(1).scale(-2.2));
                        b = new Body(entity, velocity);
                        bodies.put(entity.getId(), b);
                    }
                    if (b != null && b.entity == entity) {
                        state.setRenderData(KEY,b.frame(state));
                        state.deathTime = 0;
                    }
                });
    }

    static void impact(WaterForces.Knock hit) {
        var level = Minecraft.getInstance().level;
        if (level == null || !(level.getEntity(hit.id()) instanceof LivingEntity e) || e.isPassenger()) return;
        if (bodies.size() >= 48 || bodies.containsKey(hit.id())) return;
        bodies.put(hit.id(), new Body(e, new Vec3(hit.x(),hit.y(),hit.z())));
    }

    static void tick(Minecraft mc) {
        if (mc.level == null) { bodies.clear(); return; }
        if (!mc.isPaused()) bodies.values().removeIf(b -> b.entity.level()!=mc.level || b.step());
    }

    // Called after setupAnim on the actual submitted model. Vanilla resets the
    // pose for each subsequent submit. Store only an immutable frame on state.
    public static void pose(Model<?> model, Object state) {
        if (!(state instanceof LivingEntityRenderState living)) return;
        Frame f = living.getRenderData(KEY);
        if (f == null) return;
        ModelPart root=model.root();
        if (!root.hasChild("body")) return;
        Vector3f pivot = new Vector3f(0,24-8*f.height,0);
        Vector3f shift = new Vector3f(pivot).sub(f.rotation.transform(new Vector3f(pivot)));
        root.x+=shift.x; root.y+=shift.y; root.z+=shift.z;
        root.rotateBy(f.rotation);
        String[] parts = root.hasChild(QUAD[0]) ? QUAD : BIPED;
        for (int i=0;i<4;i++) {
            if (!root.hasChild(parts[i])) continue;
            ModelPart limb=root.getChild(parts[i]);
            Vector3f angles=f.joints[i].getEulerAnglesZYX(new Vector3f());
            float a = f.blend;
            limb.xRot += a*(Math.clamp(angles.x,-1.7f,1.7f)-limb.xRot);
            limb.zRot += a*(Math.clamp(angles.z,-1.25f,1.25f)-limb.zRot);
            limb.yRot *= 1-a;
        }
        if (root.hasChild("head")) {
            ModelPart head=root.getChild("head");
            Vector3f angles=f.joints[4].getEulerAnglesZYX(new Vector3f());
            head.xRot+=f.blend*(Math.clamp(angles.x,-0.65f,0.65f)-head.xRot);
            head.zRot+=f.blend*(Math.clamp(angles.z,-0.5f,0.5f)-head.zRot);
        }
    }

    /** Verlet endpoint attached to a moving pivot. Contact projects the
     * unconstrained endpoint out of the block before enforcing bone length. */
    private static final class Joint {
        Vec3 point, previous, axis, last;
        final double length;
        Joint(Vec3 pivot, Vec3 dir, double length, Vec3 velocity) {
            axis=last=dir;
            this.length=length;
            point=pivot.add(dir.scale(length));
            previous=point.subtract(velocity);
        }
        void integrate(LivingEntity e, Vec3 pivot, double gravity, Vec3 rest, double stiffness) {
            last=axis;
            Vec3 v=point.subtract(previous).scale(e.isInWater()?0.88:0.965);
            previous=point;
            point=point.add(v).add(0,gravity,0).lerp(pivot.add(rest.scale(length)),stiffness);
            for (int j=0;j<3;j++) {
                Vec3 delta=point.subtract(pivot);
                axis=delta.lengthSqr()>1e-8 ? delta.normalize() : rest;
                point=pivot.add(axis.scale(length));
                BlockPos pos=BlockPos.containing(point);
                var shape=e.level().getBlockState(pos).getCollisionShape(e.level(),pos);
                if (shape.isEmpty()) break;
                boolean contact=false;
                for (var box : shape.toAabbs()) {
                    var b=box.move(pos).inflate(0.025);
                    if (!b.contains(point)) continue;
                    Vec3 d=point.subtract(b.getCenter());
                    double x=b.getXsize()*0.5-Math.abs(d.x), y=b.getYsize()*0.5-Math.abs(d.y), z=b.getZsize()*0.5-Math.abs(d.z);
                    if (x<y && x<z) point=point.add(Math.copySign(x,d.x),0,0);
                    else if (z<y) point=point.add(0,0,Math.copySign(z,d.z));
                    else point=point.add(0,Math.copySign(y,d.y),0);
                    contact=true;
                }
                if (!contact) break;
                previous=previous.lerp(point,0.45);
            }
        }
        Vec3 direction(float t) {
            Vec3 v=last.lerp(axis,t);
            return v.lengthSqr()>1e-8 ? v.normalize() : axis;
        }
    }

    private static final class Body {
        final LivingEntity entity;
        final Joint spine;
        final Joint[] tips=new Joint[5];
        final boolean quad;
        final double h;
        Vec3 centre;
        int age;
        Body(LivingEntity e,Vec3 speed) {
            entity=e;
            h=Math.max(0.36,e.getBbHeight());
            quad=e.getBbWidth()>0.65*h;
            centre=e.position().add(0,h*0.5,0);
            Vec3 kick=speed.scale(0.05);
            spine=new Joint(centre,UP,h*0.36,kick.scale(0.35));
            for (int i=0;i<5;i++) {
                Vec3 dir=i==4 ? UP : UP.reverse();
                tips[i]=new Joint(anchor(i),dir,h*(i==4 ? 0.18:0.36),
                        kick.scale(i==4 ? 0.08 : (i%2==0?0.68:0.28)));
            }
        }
        Vec3 anchor(int i) {
            double yaw=Math.toRadians(entity.yBodyRot);
            Vec3 lateral=new Vec3(Math.cos(yaw),0,Math.sin(yaw));
            Vec3 forward=lateral.cross(spine.axis);
            if (i==4) return centre.add(spine.axis.scale(h*0.28));
            return centre.add(lateral.scale((i%2==0 ? -1:1)*entity.getBbWidth()*0.31))
                    .add(quad ? forward.scale(h*(i<2?0.38:-0.38)) : spine.axis.scale(h*(i<2?0.25:-0.1)));
        }
        boolean step() {
            if (++age>42 || entity.isRemoved() || entity.isPassenger()) return true;
            Vec3 now=entity.position().add(0,h*0.5,0);
            if (centre.distanceToSqr(now)>16) return true;
            centre=now;
            double g=entity.isInWater() ? -0.009 : -0.024;
            spine.integrate(entity,centre,g,UP,age>30 && entity.isAlive() ? 0.15:0.0);
            for (int i=0;i<5;i++) {
                tips[i].integrate(entity,anchor(i),g*1.7,spine.axis.scale(i==4?1:-1),i==4 ? 0.32:0.035);
            }
            return false;
        }
        Vector3f local(Vec3 v, float yaw) {
            double a=Math.toRadians(yaw);
            return new Vector3f((float)(v.x*Math.cos(a)+v.z*Math.sin(a)),(float)-v.y,
                    (float)(v.x*Math.sin(a)-v.z*Math.cos(a)));
        }
        Frame frame(LivingEntityRenderState state) {
            float t=state.partialTick;
            float blend=Math.clamp(Math.min((age+t)*0.45f,entity.isAlive() ? (42-age-t)/11f : 1f),0,1);
            Quaternionf rotation=new Quaternionf().rotationTo(new Vector3f(0,-1,0),local(spine.direction(t),state.bodyRot));
            Quaternionf inverse=new Quaternionf(rotation).conjugate();
            Quaternionf[] parts=new Quaternionf[5];
            for(int i=0;i<5;i++) parts[i]=new Quaternionf().rotationTo(new Vector3f(0,i==4?-1:1,0),
                    inverse.transform(local(tips[i].direction(t),state.bodyRot)));
            return new Frame(new Quaternionf().slerp(rotation,blend),parts,blend,(float)h/Math.max(0.1f,state.scale));
        }
    }
}

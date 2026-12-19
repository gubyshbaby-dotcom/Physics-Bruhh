package physicsbruhh.client;

import com.mojang.blaze3d.vertex.PoseStack;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import physicsbruhh.mixin.AvatarPose;
import physicsbruhh.sim.GooSim;

/** Skin geometry in model space after animation. The local player also has
 * a model in first person. Cache one snapshot per client tick for both solvers. */
final class PlayerShape {
    private static final WeakHashMap<AbstractClientPlayer,PlayerShape> cache = new WeakHashMap<>();
    private int tick = Integer.MIN_VALUE;
    private final List<Part> parts = new ArrayList<>(6);
    private final List<AABB> slices = new ArrayList<>(16);

    record Part(AABB bounds, Vector3f x, Vector3f y, Vector3f z) {
        private static Vector3f reciprocal(Vector3f v) { return v.mul(1/v.lengthSquared()); }
        static Vector3f span(Vector3f a,Vector3f b,Vector3f c) {
            return new Vector3f(Math.abs(a.x)+Math.abs(b.x)+Math.abs(c.x),
                    Math.abs(a.y)+Math.abs(b.y)+Math.abs(c.y),Math.abs(a.z)+Math.abs(b.z)+Math.abs(c.z));
        }
        void write(FloatBuffer dst,int i,int j,int k) {
            // Centre relative to the queried voxel, then three inverse axes.
            var mid=bounds.getCenter();
            dst.put((float)(mid.x-i)).put((float)(mid.y-j)).put((float)(mid.z-k));
            dst.put(x.x).put(x.y).put(x.z).put(y.x).put(y.y).put(y.z).put(z.x).put(z.y).put(z.z);
        }
        boolean contains(double a,double b,double c) {
            if (!bounds.contains(a,b,c)) return false;
            var mid=bounds.getCenter();
            float i=(float)(a-mid.x),j=(float)(b-mid.y),k=(float)(c-mid.z);
            return Math.abs(x.dot(i,j,k))<=1 && Math.abs(y.dot(i,j,k))<=1 && Math.abs(z.dot(i,j,k))<=1;
        }
    }

    private static AABB bounds(AbstractClientPlayer e,Vector3f c,Vector3f extent) {
        double x=e.getX()+c.x,y=e.getY()+c.y,z=e.getZ()+c.z;
        return new AABB(x-extent.x,y-extent.y,z-extent.z,x+extent.x,y+extent.y,z+extent.z);
    }

    static PlayerShape of(AbstractClientPlayer e) {
        PlayerShape p=cache.computeIfAbsent(e,k->new PlayerShape());
        if (p.tick!=e.tickCount) { p.tick=e.tickCount; p.capture(e); }
        return p;
    }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void capture(AbstractClientPlayer e) {
        parts.clear(); slices.clear();
        var renderer=Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(e);
        if (!(renderer instanceof AvatarRenderer avatar) || !(renderer instanceof AvatarPose rotations)) return;
        var state=(AvatarRenderState)avatar.createRenderState(e,1);
        var model=avatar.getModel();
        model.setupAnim(state);
        WaterRagdoll.pose(model,state);
        PoseStack stack=new PoseStack();
        var offset=avatar.getRenderOffset(state);
        stack.translate((float)offset.x,(float)offset.y,(float)offset.z);
        stack.scale(state.scale,state.scale,state.scale);
        rotations.physicsbruhh$rotate(state,stack,state.bodyRot,state.scale);
        stack.scale(-0.9375f,-0.9375f,0.9375f);
        stack.translate(0,-1.501f,0);
        model.root().visit(stack,(pose,path,index,box)->{
            if (index!=0 || !switch (path) {
                case "/head","/body","/left_arm","/right_arm","/left_leg","/right_leg" -> true;
                default -> false;
            }) return;
            Matrix4f m=pose.pose();
            var centre=m.transformPosition(new Vector3f(box.minX+box.maxX,box.minY+box.maxY,box.minZ+box.maxZ).div(32));
            var x=m.transformDirection(new Vector3f((box.maxX-box.minX)/32,0,0));
            var y=m.transformDirection(new Vector3f(0,(box.maxY-box.minY)/32,0));
            var z=m.transformDirection(new Vector3f(0,0,(box.maxZ-box.minZ)/32));
            if (Math.min(x.lengthSquared(),Math.min(y.lengthSquared(),z.lengthSquared()))<1e-8) return;
            var aabb=bounds(e,centre,Part.span(x,y,z));
            // The viscous solver accepts moving axis-aligned boxes. Split
            // long limbs along their own axis to keep the spaces between them.
            int n=path.equals("/head") ? 1 : 3;
            var extent=Part.span(x,new Vector3f(y).div(n),z);
            for (int i=0;i<n;i++) slices.add(bounds(e,new Vector3f(centre).fma((2*i+1f)/n-1,y),extent));
            parts.add(new Part(aabb,Part.reciprocal(x),Part.reciprocal(y),Part.reciprocal(z)));
        });
    }

    // Restrict surface disturbances to the parts crossing the waterline.
    // Split the momentum budget between the limbs to avoid a sixfold wake.
    boolean wake(double dx,double dz,float down,float speed) {
        int touching=0;
        for (var part:parts) {
            var b=part.bounds;
            var c=b.getCenter();
            float surface=WaterPlants.level(c.x,c.z);
            if (b.minY<=surface && b.maxY>=surface) touching++;
        }
        if (touching==0) return false;
        for (var part:parts) {
            var b=part.bounds;
            var c=b.getCenter();
            float surface=WaterPlants.level(c.x,c.z);
            if (!(b.minY<=surface && b.maxY>=surface)) continue;
            float radius=0.25f+0.38f*(float)Math.max(b.getXsize(),b.getZsize());
            float push=Math.min(2.4f,3.2f*speed)/touching;
            if (down>0.16f && b.minY+down>=surface) {
                float strength=Math.min(5,3.8f*down)/touching;
                WaterClient.WAVES.push(c.x,c.z,radius,-strength);
                WaterClient.SPRAY.splash(c.x,surface,c.z,radius,strength);
                WaterClient.impacts++;
            } else {
                WaterClient.WAVES.push(c.x+dx,c.z+dz,radius,push);
                WaterClient.WAVES.push(c.x-dx,c.z-dz,radius,-push);
            }
            WaterPlants.impact(c.x,surface,c.z,20*Math.max(speed,down)/(float)Math.sqrt(touching));
        }
        return true;
    }

    void collect(List<Part> out) { out.addAll(parts); }

    int moving(AbstractClientPlayer e,BlockPos o,float[] kin,int n,double dx,double dy,double dz,boolean holds) {
        if ((n+slices.size())*GooSim.KINEMATIC_FLOATS>kin.length) return n;
        for (int j=0;j<slices.size();j++) {
            var a=slices.get(j);
            int i=n++*GooSim.KINEMATIC_FLOATS;
            kin[i]=-8_000_001-(e.getId()&0x7ffff)*16-j;
            kin[i+1]=(float)(a.minX-dx-o.getX()); kin[i+2]=(float)(a.minY-dy-o.getY()); kin[i+3]=(float)(a.minZ-dz-o.getZ());
            kin[i+4]=(float)(a.maxX-dx-o.getX()); kin[i+5]=(float)(a.maxY-dy-o.getY()); kin[i+6]=(float)(a.maxZ-dz-o.getZ());
            kin[i+7]=(float)dx*20; kin[i+8]=(float)dy*20; kin[i+9]=(float)dz*20;
            kin[i+10]=holds?1:0; kin[i+11]=0;
        }
        return n;
    }
}

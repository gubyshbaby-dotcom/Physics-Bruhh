package physicsbruhh;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Authoritative water-jet contact without a client renderer. Reconstruct the
 * six standard skin cuboids in model pixels using the server's pose. */
final class PlayerJetHit {
    private static final double PIXELS = 16 / 0.9375;
    // Allow for the finite radius of the uninterrupted jet core.
    private static final AABB HEAD = new AABB(-4, 0, -4, 4, 8, 4).inflate(0.8);
    private static final AABB BODY = new AABB(-4, -12, -2, 4, 0, 2).inflate(0.8);
    private static final AABB ARM = new AABB(-2, -10, -2, 2, 2, 2).inflate(0.8);
    private static final AABB LEG = new AABB(-2, -12, -2, 2, 0, 2).inflate(0.8);

    private final Vec3 origin;
    private final double scale;
    private final float yaw, neck, pitch, lean, stride, tilt;
    private final boolean swimming, seated, using;
    private final double shoulders;

    PlayerJetHit(Player player) {
        origin=player.position();
        scale=PIXELS/player.getScale();
        yaw=(float)Math.toRadians(player.yBodyRot);
        neck=(float)Math.toRadians(player.getYHeadRot()-player.yBodyRot);
        pitch=(float)Math.toRadians(player.getXRot());
        swimming=player.isVisuallySwimming();
        seated=player.isPassenger();
        using=player.isUsingItem();
        tilt=swimming || player.isFallFlying() ? (float)(Math.PI/2)+pitch : 0;
        lean=player.isCrouching() && !swimming ? 0.5f : 0;
        shoulders=lean>0 ? 18 : 24;
        stride=(float)Math.cos(player.walkAnimation.position()*0.6662)*player.walkAnimation.speed();
    }

    private Vec3 local(Vec3 world) {
        Vec3 v=world.subtract(origin).scale(scale).yRot(yaw);
        if (swimming) v=v.xRot(tilt).add(0,PIXELS,0.3*PIXELS);
        else if (tilt!=0) v=v.xRot(tilt);
        return v;
    }

    private static boolean hit(AABB part, Vec3 a, Vec3 b) {
        return part.contains(a) || part.contains(b) || part.clip(a,b).isPresent();
    }

    boolean intersects(Vec3 from, Vec3 to) {
        Vec3 a=local(from), b=local(to);
        Vec3 u=a.add(0,-shoulders,0), v=b.add(0,-shoulders,0);
        if (hit(HEAD,u.yRot(neck).xRot(pitch-tilt),v.yRot(neck).xRot(pitch-tilt))
                || hit(BODY,u.xRot(lean),v.xRot(lean))) return true;
        for (int side=-1;side<=1;side+=2) {
            float arm=swimming ? -2.7f : using ? -1.2f : -side*stride-lean;
            if (hit(ARM,u.add(-side*6,2,0).xRot(arm),v.add(-side*6,2,0).xRot(arm))) return true;
            float leg=seated ? -1.4f : side*stride*(swimming ? 0.3f : 1.4f);
            double z=lean>0 ? 4 : 0;
            if (hit(LEG,a.add(-side*1.9,-12,z).xRot(leg),b.add(-side*1.9,-12,z).xRot(leg))) return true;
        }
        return false;
    }
}

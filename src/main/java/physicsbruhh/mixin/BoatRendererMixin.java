package physicsbruhh.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.AbstractBoatRenderer;
import net.minecraft.client.renderer.entity.state.BoatRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.context.ContextKey;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import physicsbruhh.SeaWeather;
import physicsbruhh.client.WaterClient;

@Mixin(AbstractBoatRenderer.class)
abstract class BoatRendererMixin {
    @Unique private static final ContextKey<Vector3f> physicsbruhh$hull =
            new ContextKey<>(Identifier.fromNamespaceAndPath("physicsbruhh","hull"));

    @Inject(method="extractRenderState(Lnet/minecraft/world/entity/vehicle/boat/AbstractBoat;Lnet/minecraft/client/renderer/entity/state/BoatRenderState;F)V",at=@At("TAIL"))
    private void physicsbruhh$read(AbstractBoat boat, BoatRenderState state, float partial, CallbackInfo ci) {
        var a=WaterClient.renderingWater() ? SeaWeather.sample(boat,partial) : null;
        state.setRenderData(physicsbruhh$hull, a==null ? null : new Vector3f(a.getFloat(0),a.getFloat(4),a.getFloat(8)));
    }

    @Inject(method="submit(Lnet/minecraft/client/renderer/entity/state/BoatRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
        at=@At(value="INVOKE",target="Lcom/mojang/blaze3d/vertex/PoseStack;rotateDegrees(Lcom/mojang/math/Axis;F)V",ordinal=0,shift=At.Shift.AFTER))
    private void physicsbruhh$tilt(BoatRenderState state, PoseStack stack, SubmitNodeCollector collector, CameraRenderState camera, CallbackInfo ci) {
        var a=state.getRenderData(physicsbruhh$hull);
        if (a==null) return;
        stack.translate(0,a.x*0.32f,0);
        stack.rotateDegrees(Axis.XP,(float)Math.toDegrees(a.y));
        stack.rotateDegrees(Axis.ZP,(float)Math.toDegrees(a.z));
    }
}

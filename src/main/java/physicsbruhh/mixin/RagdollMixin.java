package physicsbruhh.mixin;

import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import physicsbruhh.client.WaterRagdoll;

@Mixin(ModelFeatureRenderer.class)
public abstract class RagdollMixin {
    @Inject(method="prepareModel", at=@At(value="INVOKE",
            target="Lnet/minecraft/client/model/Model;setupAnim(Ljava/lang/Object;)V", shift=At.Shift.AFTER))
    private void physicsbruhh$ragdoll(ModelFeatureRenderer.Submit<?> submit, CallbackInfo info) {
        WaterRagdoll.pose(submit.model(), submit.state());
    }
}

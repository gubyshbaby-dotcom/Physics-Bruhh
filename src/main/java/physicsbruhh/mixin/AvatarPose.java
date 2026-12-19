package physicsbruhh.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(AvatarRenderer.class)
public interface AvatarPose {
    @Invoker("setupRotations")
    void physicsbruhh$rotate(AvatarRenderState state, PoseStack stack, float yaw, float scale);
}

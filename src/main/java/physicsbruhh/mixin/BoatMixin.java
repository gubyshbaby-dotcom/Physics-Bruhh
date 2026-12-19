package physicsbruhh.mixin;

import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import physicsbruhh.SeaWeather;

@Mixin(AbstractBoat.class)
abstract class BoatMixin {
    @Inject(method="floatBoat", at=@At("RETURN"))
    private void physicsbruhh$buoyancy(CallbackInfo ci) {
        SeaWeather.floatHull((AbstractBoat)(Object)this);
    }
}

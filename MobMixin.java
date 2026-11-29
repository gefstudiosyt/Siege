package dev.nightsiege.mixin;

import dev.nightsiege.Config;
import dev.nightsiege.HordeManager;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Stops horde mobs from burning in daylight. */
@Mixin(Mob.class)
public abstract class MobMixin {
    @Inject(method = "isSunBurnTick", at = @At("HEAD"), cancellable = true)
    private void nightsiege$noSunburn(CallbackInfoReturnable<Boolean> cir) {
        if (Config.get().sunlightProtection && ((Mob) (Object) this).getTags().contains(HordeManager.TAG)) {
            cir.setReturnValue(false);
        }
    }
}

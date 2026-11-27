package com.hunter.stockmarkettweaks.mixin.stockmarket;

import com.hunter.stockmarkettweaks.Stagger;
import com.hunter.stockmarkettweaks.TweaksConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * De-synchronises the TargetPriceBot's fixed 5-tick cadence.
 *
 * <p>{@code TargetPriceBot} keeps a per-market {@code tickCounter} that starts at 0 and runs one
 * PID step every 5th tick. Because every market's counter starts at the same value, all markets
 * fire on the same tick - with a few thousand markets that is a CPU spike 4 times per second and
 * nothing in between. Rotating the initial counter 0..4 spreads the same work evenly across the
 * five-tick cycle; the per-market update rate is unchanged.
 */
@Mixin(targets = "net.kroia.stockmarket.pluginsystem.plugins.TargetPriceBot$RuntimeData", remap = false)
public abstract class TargetPriceBotRuntimeDataMixin {

    @Shadow
    public int tickCounter;

    @Inject(method = "<init>", at = @At("TAIL"), remap = false)
    private void stockmarkettweaks$staggerTickCounter(CallbackInfo ci) {
        if (TweaksConfig.get().staggerTargetPriceBot) {
            tickCounter = Stagger.next(5);
        }
    }
}

package com.hunter.stockmarkettweaks.mixin.stockmarket;

import com.hunter.stockmarkettweaks.DepthFadeStagger;
import com.hunter.stockmarkettweaks.TweaksConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Spreads the per-market depth-memory fade step across the 1-second cycle (2.2.0).
 *
 * <p>The field is accessed reflectively inside {@link DepthFadeStagger}; on 2.1.x, which has no
 * depth memory at all, the tweak is a silent no-op. See {@link DepthFadeStagger} for the rationale.
 */
@Mixin(targets = "net.kroia.stockmarket.stockmarket.market.core.VirtualOrderbook", remap = false)
public abstract class VirtualOrderbookMixin {

    @Inject(method = "<init>", at = @At("TAIL"), remap = false)
    private void stockmarkettweaks$staggerDepthFade(CallbackInfo ci) {
        if (TweaksConfig.get().staggerDepthFade) {
            DepthFadeStagger.apply(this);
        }
    }

    /**
     * 2.2.0: {@code initDepthMemory()} resets {@code fadeClockSeconds} to 0 when the depth memory is
     * first initialised (the plugin/provider attaches after construction). Re-apply the phase there,
     * otherwise the constructor phase would be wiped for exactly the markets that do the fade work.
     * {@code require = 0} keeps this injector harmless on 2.1.x, which has no such method.
     */
    @Inject(method = "initDepthMemory", at = @At("RETURN"), require = 0, remap = false)
    private void stockmarkettweaks$staggerDepthFadeAfterInit(CallbackInfo ci) {
        if (TweaksConfig.get().staggerDepthFade) {
            DepthFadeStagger.apply(this);
        }
    }
}

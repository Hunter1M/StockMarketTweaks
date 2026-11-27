package com.hunter.stockmarkettweaks.mixin.stockmarket;

import com.hunter.stockmarkettweaks.PresetRegistrar;
import com.hunter.stockmarkettweaks.StartupTimings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces StockMarket's sequential preset pre-registration and times the whole world-load
 * setup phase.
 */
@Mixin(targets = "net.kroia.stockmarket.StockMarketModBackend", remap = false)
public abstract class StockMarketBackendMixin {

    @Inject(method = "onBankSystemSetupComplete", at = @At("HEAD"), remap = false)
    private static void stockmarkettweaks$setupStart(CallbackInfo ci) {
        StartupTimings.stockMarketSetupStart();
    }

    @Inject(method = "onBankSystemSetupComplete", at = @At("RETURN"), remap = false)
    private static void stockmarkettweaks$setupEnd(CallbackInfo ci) {
        StartupTimings.stockMarketSetupEnd();
    }

    /**
     * The original walks every preset on the server thread, building each ItemStack and doing a
     * linear ItemID lookup per preset. The replacement builds the stacks on a worker pool and
     * registers the whole list in one bulk call; on any failure it returns {@code false} and the
     * original method runs untouched.
     */
    @Inject(method = "preRegisterPresetItemStacks", at = @At("HEAD"), cancellable = true, remap = false)
    private static void stockmarkettweaks$parallelPresets(CallbackInfo ci) {
        long start = System.nanoTime();
        if (PresetRegistrar.run()) {
            StartupTimings.presetRegistrationEnd(System.nanoTime() - start);
            ci.cancel();
        } else {
            StartupTimings.presetRegistrationStart();
        }
    }

    @Inject(method = "preRegisterPresetItemStacks", at = @At("RETURN"), remap = false)
    private static void stockmarkettweaks$presetEnd(CallbackInfo ci) {
        StartupTimings.presetRegistrationEnd(-1L);
    }
}

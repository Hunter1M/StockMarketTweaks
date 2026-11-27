package com.hunter.stockmarkettweaks.mixin.stockmarket;

import com.hunter.stockmarkettweaks.TweaksConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Map;

/**
 * Caches the {@code getAvailableMarketIDs()} snapshot.
 *
 * <p>The method allocates a fresh {@code ArrayList} of every market and walks the whole map. It is
 * called from several periodic paths - {@code ActiveOrdersStream} once per player every 500 ms,
 * the placeholder refresh twice every 2 s, active-order requests, market-list requests - so with a
 * few thousand markets it becomes a steady allocation stream for data that only changes when an
 * admin creates/deletes a market.
 *
 * <p>The cache is invalidated on every market mutation and additionally guarded by the live map
 * size, so a missed invalidation can only serve a stale list until the next size change, never
 * crash. The returned list is immutable; all built-in callers iterate or copy it.
 */
@Mixin(targets = "net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager", remap = false)
public abstract class ServerMarketManagerMixin {

    @Final
    @Shadow
    private Map<Object, Object> markets;

    @Unique
    private volatile List<?> stockmarkettweaks$cachedMarketIds;

    @Inject(method = "getAvailableMarketIDs", at = @At("HEAD"), cancellable = true, remap = false)
    private void stockmarkettweaks$useCachedMarketIds(CallbackInfoReturnable<List<?>> cir) {
        if (!TweaksConfig.get().cacheMarketIdList) {
            return;
        }
        List<?> cached = stockmarkettweaks$cachedMarketIds;
        if (cached != null && cached.size() == markets.size()) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "getAvailableMarketIDs", at = @At("RETURN"), remap = false)
    private void stockmarkettweaks$storeMarketIds(CallbackInfoReturnable<List<?>> cir) {
        if (!TweaksConfig.get().cacheMarketIdList) {
            return;
        }
        List<?> result = cir.getReturnValue();
        if (result != null) {
            stockmarkettweaks$cachedMarketIds = List.copyOf(result);
        }
    }

    @Inject(method = "createMarket", at = @At("RETURN"), remap = false)
    private void stockmarkettweaks$invalidateOnCreate(CallbackInfoReturnable<Object> cir) {
        stockmarkettweaks$invalidate();
    }

    @Inject(method = "createMarketWithConfig", at = @At("RETURN"), remap = false)
    private void stockmarkettweaks$invalidateOnCreateConfigured(CallbackInfoReturnable<Object> cir) {
        stockmarkettweaks$invalidate();
    }

    @Inject(method = "deleteMarket", at = @At("RETURN"), remap = false)
    private void stockmarkettweaks$invalidateOnDelete(CallbackInfoReturnable<Boolean> cir) {
        stockmarkettweaks$invalidate();
    }

    @Inject(method = "consolidateMergedMarkets", at = @At("RETURN"), remap = false)
    private void stockmarkettweaks$invalidateOnConsolidate(CallbackInfo ci) {
        stockmarkettweaks$invalidate();
    }

    @Inject(method = "load", at = @At("RETURN"), remap = false)
    private void stockmarkettweaks$invalidateOnLoad(CallbackInfoReturnable<Boolean> cir) {
        stockmarkettweaks$invalidate();
    }

    @Unique
    private void stockmarkettweaks$invalidate() {
        stockmarkettweaks$cachedMarketIds = null;
    }
}

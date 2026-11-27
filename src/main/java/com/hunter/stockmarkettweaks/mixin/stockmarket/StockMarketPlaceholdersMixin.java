package com.hunter.stockmarkettweaks.mixin.stockmarket;

import com.hunter.stockmarkettweaks.TweaksConfig;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips StockMarket's placeholder refresh when nothing can consume the values.
 *
 * <p>Since 2.2.0 the refresh runs every 2 seconds unconditionally: it walks every market, builds
 * five formatted strings per market, scans every limit order book to count open orders per player,
 * and rebuilds the whole value map. That is pure waste on a server without TAB or PlaceholderAPI -
 * the only consumers of these values - and it scales with the number of markets, not with players.
 *
 * <p>{@code placeholderMode=auto} (default) skips the refresh when neither consumer mod is
 * installed, {@code always} restores StockMarket's behaviour, {@code never} disables it.
 */
@Mixin(targets = "net.kroia.stockmarket.minecraft.compat.StockMarketPlaceholders", remap = false)
public abstract class StockMarketPlaceholdersMixin {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");

    @Inject(method = "init", at = @At("HEAD"), cancellable = true, remap = false)
    private static void stockmarkettweaks$gateRefresh(CallbackInfo ci) {
        String mode = TweaksConfig.get().placeholderMode;
        if ("never".equals(mode)) {
            LOG.info("[StockMarketTweaks] Placeholder refresh disabled by config (placeholderMode=never).");
            ci.cancel();
            return;
        }
        if (!"auto".equals(mode)) {
            return;
        }
        boolean consumer = isLoaded("tab") || isLoaded("placeholderapi");
        if (!consumer) {
            LOG.info("[StockMarketTweaks] Placeholder refresh skipped: neither TAB nor PlaceholderAPI is installed "
                    + "(set placeholderMode=always to force).");
            ci.cancel();
        }
    }

    private static boolean isLoaded(String modId) {
        try {
            return ModList.get().isLoaded(modId);
        } catch (Throwable ignored) {
            return true; // unknown: keep StockMarket's behaviour
        }
    }
}

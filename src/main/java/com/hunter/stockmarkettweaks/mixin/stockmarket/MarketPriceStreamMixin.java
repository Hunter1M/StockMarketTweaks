package com.hunter.stockmarkettweaks.mixin.stockmarket;

import com.hunter.stockmarkettweaks.TweaksConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Makes the per-viewer price stream interval configurable.
 *
 * <p>StockMarket polls the subscribed market every 100 ms per viewer
 * ({@code MarketPriceStream.updateInterval = 100}). The payload is a price/candle/volume/status
 * snapshot; the chart and labels do not need 10 updates per second. The default here is 200 ms
 * (5 Hz), which halves the per-viewer work while remaining visually smooth. Set
 * {@code priceStreamIntervalMs} to {@code 0} to keep StockMarket's own value, or to any value
 * {@code >= 50} to override.
 */
@Mixin(targets = "net.kroia.stockmarket.networking.stream.MarketPriceStream", remap = false)
public abstract class MarketPriceStreamMixin {

    @Shadow
    private long updateInterval;

    @Inject(method = "<init>", at = @At("TAIL"), remap = false)
    private void stockmarkettweaks$priceStreamInterval(CallbackInfo ci) {
        int configured = TweaksConfig.get().priceStreamIntervalMs;
        if (configured >= 50) {
            updateInterval = configured;
        }
    }
}

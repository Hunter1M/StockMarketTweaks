package com.hunter.stockmarkettweaks.mixin.client;

import com.hunter.stockmarkettweaks.TweaksConfig;
import com.hunter.stockmarkettweaks.client.ClientSearchDebouncer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Debounces the Create Markets tab's grid rebuild while typing and caches its "already exists"
 * lookup.
 *
 * <p>Besides rebuilding the grid per keystroke, this tab calls {@code refreshExistingMarkets()}
 * every time, which resolves every existing market's {@code ItemID} back into an {@code ItemStack}
 * (copying every stack) before the per-preset comparison. The market list changes rarely, so the
 * refresh is reused for {@code cacheExistingMarketsMs} as long as the live market-ID list has not
 * changed (newly created or deleted markets always invalidate the cache immediately).
 *
 * <p>Non-search triggers (initial load, category switch, Select All / Deselect All / Clear, market
 * creation) bypass the search debounce and run immediately.
 */
@Mixin(targets = "net.kroia.stockmarket.screen.CreateMarketTab", remap = false)
public abstract class CreateMarketTabMixin {

    @Unique
    private long stockmarkettweaks$lastExistingRefreshMs;

    @Unique
    private List<?> stockmarkettweaks$lastMarketIds;

    @Unique
    private boolean stockmarkettweaks$hasBuiltGrid;

    @Unique
    private String stockmarkettweaks$lastSearchText;

    @Unique
    private String stockmarkettweaks$lastCategory;

    @Inject(method = "rebuildItemGrid", at = @At("HEAD"), cancellable = true, remap = false)
    private void stockmarkettweaks$debounceSearchRebuild(CallbackInfo ci) {
        String searchText = ClientSearchDebouncer.readSearchText(this);
        String category = ClientSearchDebouncer.readSelectedCategory(this);

        if (searchText != null) {
            boolean searchChanged = !Objects.equals(searchText, stockmarkettweaks$lastSearchText);
            boolean categoryChanged = !Objects.equals(category, stockmarkettweaks$lastCategory);
            if (!stockmarkettweaks$hasBuiltGrid || categoryChanged || !searchChanged) {
                ClientSearchDebouncer.cancelPending(this, "rebuildItemGrid");
                stockmarkettweaks$hasBuiltGrid = true;
                stockmarkettweaks$lastSearchText = searchText;
                stockmarkettweaks$lastCategory = category;
                return;
            }
        }

        if (ClientSearchDebouncer.deferRebuild(this)) {
            ci.cancel();
            return;
        }
        stockmarkettweaks$hasBuiltGrid = true;
        if (searchText != null) {
            stockmarkettweaks$lastSearchText = searchText;
        }
        stockmarkettweaks$lastCategory = category;
    }

    @Inject(method = "refreshExistingMarkets", at = @At("HEAD"), cancellable = true, remap = false)
    private void stockmarkettweaks$reuseExistingMarkets(CallbackInfo ci) {
        int ttl = TweaksConfig.get().cacheExistingMarketsMs;
        if (ttl <= 0) {
            stockmarkettweaks$lastExistingRefreshMs = 0L;
            stockmarkettweaks$lastMarketIds = null;
            return;
        }
        List<?> available = ClientSearchDebouncer.readAvailableMarkets(this);
        long now = System.currentTimeMillis();
        boolean unchanged = available != null && available.equals(stockmarkettweaks$lastMarketIds);
        if (stockmarkettweaks$lastExistingRefreshMs != 0L
                && now - stockmarkettweaks$lastExistingRefreshMs < ttl
                && (available == null || unchanged)) {
            ci.cancel();
            return;
        }
        stockmarkettweaks$lastExistingRefreshMs = now;
        stockmarkettweaks$lastMarketIds = available == null ? null : new ArrayList<>(available);
    }
}

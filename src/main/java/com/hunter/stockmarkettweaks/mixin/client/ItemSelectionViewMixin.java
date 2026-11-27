package com.hunter.stockmarkettweaks.mixin.client;

import com.hunter.stockmarkettweaks.client.ClientSearchDebouncer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Objects;

/**
 * Debounces the item picker's filter pass while typing.
 *
 * <p>{@code ItemSelectionView.updateFilter} is invoked from the search box's text-changed callback.
 * It clears the list and rebuilds one button per match; coalescing the passes until typing pauses
 * avoids doing that on every character. Initial population and list mutations (where the search
 * text has not changed) still run immediately.
 */
@Mixin(targets = "net.kroia.modutilities.gui.elements.ItemSelectionView", remap = false)
public abstract class ItemSelectionViewMixin {

    @Shadow
    public abstract String getSearchText();

    @Unique
    private boolean stockmarkettweaks$initialized;

    @Unique
    private String stockmarkettweaks$lastSearchText;

    @Inject(method = "updateFilter", at = @At("HEAD"), cancellable = true, remap = false)
    private void stockmarkettweaks$debounceFilter(CallbackInfo ci) {
        String current = getSearchText();
        if (!stockmarkettweaks$initialized || Objects.equals(current, stockmarkettweaks$lastSearchText)) {
            ClientSearchDebouncer.cancelPending(this, "updateFilter");
            stockmarkettweaks$initialized = true;
            stockmarkettweaks$lastSearchText = current;
            return;
        }
        if (ClientSearchDebouncer.defer(this, "updateFilter")) {
            ci.cancel();
            return;
        }
        stockmarkettweaks$initialized = true;
        stockmarkettweaks$lastSearchText = current;
    }
}

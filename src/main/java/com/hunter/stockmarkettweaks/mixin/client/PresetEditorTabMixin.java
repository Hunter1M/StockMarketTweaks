package com.hunter.stockmarkettweaks.mixin.client;

import com.hunter.stockmarkettweaks.client.ClientSearchDebouncer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Objects;

/**
 * Debounces the Presets tab's grid rebuild while typing.
 *
 * <p>The tab rebuilds its whole grid on every search character: it walks every preset, constructs
 * a full tooltip as the third filter key and recreates one widget per match. Deferring the rebuild
 * until typing pauses keeps the text box responsive; the grid follows ~150 ms later. Non-search
 * updates (initial load, category switches, adding/removing a preset) still run immediately.
 */
@Mixin(targets = "net.kroia.stockmarket.screen.PresetEditorTab", remap = false)
public abstract class PresetEditorTabMixin {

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
}

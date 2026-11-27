package com.hunter.stockmarkettweaks.mixin.client;

import com.hunter.stockmarkettweaks.TweaksConfig;
import com.hunter.stockmarkettweaks.client.PickerSearchIndex;
import com.hunter.stockmarkettweaks.client.PresetSearchCache;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Replaces the expensive item-picker search filter inside StockMarket screens.
 *
 * <p>{@code ItemSelectionView.SearchFilter.apply} builds a full tooltip
 * ({@code ItemStack.getTooltipLines}) for every item whose name does not match, and lowercases
 * every tag of every item, on every keystroke. See {@link PickerSearchIndex} for the cached
 * replacement. Other ModUtilities screens keep the original behaviour.
 */
@Mixin(targets = "net.kroia.modutilities.gui.elements.ItemSelectionView$SearchFilter", remap = false)
public abstract class ItemSelectionSearchFilterMixin {

    @Inject(method = "apply", at = @At("HEAD"), cancellable = true, remap = false)
    private void stockmarkettweaks$fastItemSearch(ItemStack stack, String search,
                                                  CallbackInfoReturnable<Boolean> cir) {
        if (!TweaksConfig.get().fastItemPickerSearch) {
            return;
        }
        if (!PresetSearchCache.isActive()) {
            return; // not one of the StockMarket screens
        }
        cir.setReturnValue(PickerSearchIndex.matches(stack, search));
    }
}

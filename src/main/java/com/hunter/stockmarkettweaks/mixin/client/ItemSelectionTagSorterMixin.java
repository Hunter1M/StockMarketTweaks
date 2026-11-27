package com.hunter.stockmarkettweaks.mixin.client;

import com.hunter.stockmarkettweaks.TweaksConfig;
import com.hunter.stockmarkettweaks.client.PickerSearchIndex;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Replaces ModUtilities' {@code ItemSelectionView.TagSorter.apply} with a cached-key sort.
 *
 * <p>The shipped comparator rebuilds two tag sets, streams, sorts, and comma-joins them on
 * <b>every single comparison</b> during {@code List.sort} (hundreds of thousands of allocations
 * whenever an {@code ItemSelectionView} is constructed, including when opening
 * {@code ManagementScreen}, {@code CreateMarketScreen}, or {@code MarketSelectorPopup}).
 * {@link PickerSearchIndex#sortByTag(List)} produces the exact same ordering while computing each
 * item's tag key once.
 */
@Mixin(targets = "net.kroia.modutilities.gui.elements.ItemSelectionView$TagSorter", remap = false)
public abstract class ItemSelectionTagSorterMixin {

    @Inject(method = "apply", at = @At("HEAD"), cancellable = true, remap = false)
    private void stockmarkettweaks$fastTagSort(List<ItemStack> items, CallbackInfo ci) {
        if (!TweaksConfig.get().fastItemPickerSearch) {
            return;
        }
        PickerSearchIndex.sortByTag(items);
        ci.cancel();
    }
}

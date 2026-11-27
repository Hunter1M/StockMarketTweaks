package com.hunter.stockmarkettweaks.mixin.client;

import com.hunter.stockmarkettweaks.TweaksConfig;
import com.hunter.stockmarkettweaks.client.PresetSearchCache;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Caches the preset screens' tooltip-based search text.
 *
 * <p>{@code ClientPlayerUtilities.getItemDisplayText} calls {@code ItemStack.getTooltipLines},
 * i.e. it builds the entire tooltip (names, enchantments, potion effects, mod lines, translations)
 * and joins it. The preset screens call it for every preset on every rebuild, which is the
 * dominant cost of typing in the search box. The cache is identity-keyed and only active while a
 * StockMarket screen is open.
 */
@Mixin(targets = "net.kroia.modutilities.ClientPlayerUtilities", remap = false)
public abstract class ClientPlayerUtilitiesMixin {

    @Inject(method = "getItemDisplayText", at = @At("HEAD"), cancellable = true, remap = false)
    private static void stockmarkettweaks$useCachedDisplayText(ItemStack stack, CallbackInfoReturnable<String> cir) {
        if (stack == null || !TweaksConfig.get().cacheSearchDisplayText || !PresetSearchCache.isActive()) {
            return;
        }
        // Plain stacks: the tooltip adds nothing searchable beyond the name. Returning the
        // hover name avoids building the full tooltip for the vast majority of registry items.
        if (stack.getComponentsPatch().isEmpty()) {
            cir.setReturnValue(stack.getHoverName().getString());
            return;
        }
        String cached = PresetSearchCache.get(stack);
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "getItemDisplayText", at = @At("RETURN"), remap = false)
    private static void stockmarkettweaks$storeDisplayText(ItemStack stack, CallbackInfoReturnable<String> cir) {
        if (stack == null || !TweaksConfig.get().cacheSearchDisplayText || !PresetSearchCache.isActive()) {
            return;
        }
        PresetSearchCache.put(stack, cir.getReturnValue());
    }
}

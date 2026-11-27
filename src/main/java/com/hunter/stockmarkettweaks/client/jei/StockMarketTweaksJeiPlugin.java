package com.hunter.stockmarkettweaks.client.jei;

import com.hunter.stockmarkettweaks.StockMarketTweaks;
import com.hunter.stockmarkettweaks.client.JeiMarketCreator;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Optional JEI bridge that exposes the item currently under the mouse in JEI's ingredient list
 * or bookmark overlay to {@link JeiMarketCreator}.
 *
 * <p>This is the only class in the mod that references {@code mezz.jei.*}. NeoForge scans
 * {@link JeiPlugin} from bytecode without loading the class, and JEI only instantiates it when JEI
 * is installed on the client - so there is zero runtime dependency on JEI.
 */
@JeiPlugin
public final class StockMarketTweaksJeiPlugin implements IModPlugin {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");
    private static final ResourceLocation PLUGIN_UID =
            ResourceLocation.fromNamespaceAndPath(StockMarketTweaks.MOD_ID, "jei_market_creator");

    @Override
    public ResourceLocation getPluginUid() {
        return PLUGIN_UID;
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        JeiMarketCreator.setHoveredItemSupplier(() -> hoveredItem(jeiRuntime));
        LOG.info("[StockMarketTweaks] JEI bridge active (Shift + Right-Click an item in JEI to create a market).");
    }

    @Override
    public void onRuntimeUnavailable() {
        JeiMarketCreator.setHoveredItemSupplier(null);
    }

    private static ItemStack hoveredItem(IJeiRuntime runtime) {
        try {
            ItemStack fromList = runtime.getIngredientListOverlay().getIngredientUnderMouse(VanillaTypes.ITEM_STACK);
            if (fromList != null && !fromList.isEmpty()) {
                return fromList;
            }
            ItemStack fromBookmarks = runtime.getBookmarkOverlay().getIngredientUnderMouse(VanillaTypes.ITEM_STACK);
            if (fromBookmarks != null && !fromBookmarks.isEmpty()) {
                return fromBookmarks;
            }
        } catch (Throwable ignored) {
            // JEI overlay unavailable or API changed - silently degrade
        }
        return ItemStack.EMPTY;
    }
}

package com.hunter.stockmarkettweaks.mixin;

import net.neoforged.fml.ModList;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Only applies the compat mixins when the mod they patch is actually present.
 * <p>
 * The mixin config itself is {@code required: false}, so a changed BankSystem/StockMarket
 * method name logs an injection failure instead of crashing the game.
 */
public final class TweaksMixinPlugin implements IMixinConfigPlugin {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");

    @Override
    public void onLoad(String mixinPackage) {
        LOG.info("[StockMarketTweaks] Mixin config loaded (package {}).", mixinPackage);
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        // 2.2.0-only integration: 2.1.x shipped a TAB-only class under a different name.
        // Checking the class resource avoids loading (and transforming) the target early.
        if (mixinClassName.endsWith(".StockMarketPlaceholdersMixin")) {
            boolean present = resourceExists("net/kroia/stockmarket/minecraft/compat/StockMarketPlaceholders.class");
            if (!present) {
                return false;
            }
        }
        boolean apply;
        try {
            if (mixinClassName.contains(".mixin.banksystem.")) {
                apply = ModList.get().isLoaded("banksystem");
            } else if (mixinClassName.contains(".mixin.stockmarket.")) {
                apply = ModList.get().isLoaded("stockmarket");
            } else if (mixinClassName.contains(".mixin.client.")) {
                // Client-only config section, but keep the target check explicit.
                if (mixinClassName.endsWith("ClientPlayerUtilitiesMixin")
                        || mixinClassName.endsWith("ItemSelectionSearchFilterMixin")
                        || mixinClassName.endsWith("ItemSelectionTagSorterMixin")
                        || mixinClassName.endsWith("ItemSelectionViewMixin")) {
                    apply = ModList.get().isLoaded("modutilities");
                } else {
                    apply = ModList.get().isLoaded("stockmarket");
                }
            } else {
                apply = true;
            }
        } catch (Throwable ignored) {
            // Mod list not ready yet. Both targets are hard dependencies of this mod, so
            // applying the mixin is safe: an absent target class is simply never loaded.
            apply = true;
        }
        if (!apply) {
            LOG.warn("[StockMarketTweaks] Skipping {} because its target mod is not installed.", mixinClassName);
        }
        return apply;
    }

    private static boolean resourceExists(String path) {
        try {
            ClassLoader loader = TweaksMixinPlugin.class.getClassLoader();
            return loader.getResource(path) != null;
        } catch (Throwable ignored) {
            return true;
        }
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}

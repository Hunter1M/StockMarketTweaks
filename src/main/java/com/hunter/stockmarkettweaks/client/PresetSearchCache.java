package com.hunter.stockmarkettweaks.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.item.ItemStack;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/**
 * Per-stack cache for {@code ClientPlayerUtilities.getItemDisplayText(ItemStack)} while a
 * StockMarket screen is open.
 *
 * <p>The preset screens use that helper as the third search key. It builds the <b>full tooltip</b>
 * ({@code ItemStack.getTooltipLines}) and joins it into a string - far more expensive than the
 * name/registry-id checks. Without a cache it runs for every preset on every rebuild, so typing a
 * character costs thousands of tooltip constructions.
 *
 * <p>The cache is identity-keyed ({@link WeakHashMap} over the stack instances) and only active
 * while a screen from {@code net.kroia.stockmarket.*} is open, so no other UI sees cached text.
 * It clears automatically if the active Minecraft language changes.
 */
public final class PresetSearchCache {

    private static final int MAX_ENTRIES = 20_000;
    private static final Map<ItemStack, String> CACHE = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile String lastLanguage;

    private PresetSearchCache() {
    }

    public static boolean isActive() {
        Screen screen = Minecraft.getInstance().screen;
        return screen != null && screen.getClass().getName().startsWith("net.kroia.stockmarket.");
    }

    public static String get(ItemStack stack) {
        if (stack == null) {
            return null;
        }
        checkLanguage();
        return CACHE.get(stack);
    }

    public static void put(ItemStack stack, String text) {
        if (stack == null || text == null) {
            return;
        }
        checkLanguage();
        if (CACHE.size() > MAX_ENTRIES) {
            CACHE.clear();
        }
        CACHE.put(stack, text);
    }

    static String currentLanguage() {
        try {
            return Minecraft.getInstance().getLanguageManager().getSelected();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void checkLanguage() {
        String lang = currentLanguage();
        if (lang != null && !Objects.equals(lang, lastLanguage)) {
            lastLanguage = lang;
            CACHE.clear();
        }
    }
}

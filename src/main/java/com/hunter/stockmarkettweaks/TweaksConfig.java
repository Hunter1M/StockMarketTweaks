package com.hunter.stockmarkettweaks;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Small JSON config for the tweaks. Loaded once during mod construction.
 * <p>
 * Everything in here is opt-out: the mod must never make a pack unbootable, so every
 * optimisation can be disabled and the tweak then simply does nothing (the original
 * StockMarket/BankSystem code path runs unchanged).
 */
public final class TweaksConfig {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "stockmarkettweaks.json";

    private static volatile TweaksConfig instance = defaults();

    // ---------------------------------------------------------------------
    // Fields (Gson maps them by name; missing fields keep their default)
    // ---------------------------------------------------------------------

    /** Master switch for the O(1) ItemID identity index (the main fix). */
    public boolean enableFastItemIdIndex = true;

    /**
     * On an index miss, run BankSystem's cheap {@code isSameItemSameComponents} scan once
     * before declaring the stack unknown. This is the safety net for exotic component
     * values whose NBT encoding is not stable; it costs a few milliseconds per miss.
     */
    public boolean safeComponentScanOnMiss = true;

    /** Replace StockMarket's sequential preset pre-registration with a parallel + batched one. */
    public boolean enableParallelPresetRegistration = true;

    /** Worker threads for preset ItemStack construction. 0 = auto (half the cores, 2..8). */
    public int presetRegistrationThreads = 0;

    /** Log how long the StockMarket server setup phases take. */
    public boolean logStartupTimings = true;

    /**
     * Hard cap for the identity index. Packs above this many registered ItemIDs fall back to
     * the original linear lookup (memory guard, ~100-200 bytes per entry).
     */
    public int maxIndexedItemIds = 200_000;

    /** Cache the {@code getAvailableMarketIDs()} snapshot (used by streams/placeholders/requests). */
    public boolean cacheMarketIdList = true;

    /** Return a shared empty list from {@code Orderbook.getLimitOrders()} when no orders rest. */
    public boolean emptyOrderBookFastPath = true;

    /**
     * Placeholder refresh policy: {@code auto} skips the 2-second refresh when neither TAB nor
     * PlaceholderAPI is installed, {@code always} keeps StockMarket's behaviour, {@code never}
     * disables the refresh entirely.
     */
    public String placeholderMode = "auto";

    /** Spread the TargetPriceBot's 5-tick cadence over the cycle instead of spiking every 5th tick. */
    public boolean staggerTargetPriceBot = true;

    /** Add covering indexes for the order-history queries (one-time, additive, IF NOT EXISTS). */
    public boolean createHistoryIndexes = true;

    /** Spread the 2.2.0 depth-memory fade step across the 1-second cycle (no-op on 2.1.x). */
    public boolean staggerDepthFade = true;

    /**
     * Per-viewer market price stream interval in milliseconds. {@code 0} keeps StockMarket's own
     * 100 ms; values below 50 are clamped to 50.
     */
    public int priceStreamIntervalMs = 200;

    /**
     * Delay before the preset screens rebuild their item grid after a search keystroke.
     * {@code 0} restores StockMarket's rebuild-on-every-character behaviour.
     */
    public int searchDebounceMs = 150;

    /** Cache the tooltip-based search text of preset stacks while a StockMarket screen is open. */
    public boolean cacheSearchDisplayText = true;

    /**
     * Replace the item picker's search filter with a cached one (no full tooltip per item per
     * keystroke). Covers the "add preset" item list. {@code false} restores ModUtilities' filter.
     */
    public boolean fastItemPickerSearch = true;

    /**
     * Reuse the Create Markets tab's "already exists" market set for this many milliseconds.
     * {@code 0} refreshes it on every rebuild.
     */
    public int cacheExistingMarketsMs = 2000;

    /**
     * Allow {@code Shift + Right-Click} on a hovered item in JEI (ingredient list or bookmarks)
     * to immediately create a StockMarket for it. No-op when JEI is not installed.
     */
    public boolean jeiShiftRightClickCreateMarket = true;

    // ---------------------------------------------------------------------

    public static TweaksConfig get() {
        return instance;
    }

    public static void load() {
        Path path = FMLPaths.CONFIGDIR.get().resolve(FILE_NAME);
        try {
            if (Files.exists(path)) {
                String json = Files.readString(path);
                TweaksConfig parsed = GSON.fromJson(json, TweaksConfig.class);
                if (parsed != null) {
                    instance = parsed.sanitised();
                    if (needsRewrite(json, instance)) {
                        try {
                            Files.writeString(path, GSON.toJson(instance));
                            LOG.info("[StockMarketTweaks] Updated config {} with new default keys.", path);
                        } catch (IOException writeError) {
                            LOG.debug("[StockMarketTweaks] Could not persist updated config {}.", path, writeError);
                        }
                    }
                }
            } else {
                Files.createDirectories(path.getParent());
                Files.writeString(path, GSON.toJson(instance));
                LOG.info("[StockMarketTweaks] Wrote default config to {}", path);
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("[StockMarketTweaks] Could not read config {} - using defaults", path, e);
            instance = defaults();
        }
        LOG.info("[StockMarketTweaks] Config: fastItemIdIndex={}, parallelPresetRegistration={}, threads={}, "
                        + "placeholderMode={}, marketIdCache={}, staggerTargetPriceBot={}, staggerDepthFade={}, "
                        + "priceStreamIntervalMs={}, searchDebounceMs={}, searchTextCache={}, fastPickerSearch={}, "
                        + "existingMarketsMs={}, historyIndexes={}, jeiCreateMarket={}",
                instance.enableFastItemIdIndex,
                instance.enableParallelPresetRegistration,
                instance.effectivePresetThreads(),
                instance.placeholderMode,
                instance.cacheMarketIdList,
                instance.staggerTargetPriceBot,
                instance.staggerDepthFade,
                instance.priceStreamIntervalMs,
                instance.searchDebounceMs,
                instance.cacheSearchDisplayText,
                instance.fastItemPickerSearch,
                instance.cacheExistingMarketsMs,
                instance.createHistoryIndexes,
                instance.jeiShiftRightClickCreateMarket);
    }

    public int effectivePresetThreads() {
        if (presetRegistrationThreads > 0) {
            return Math.min(32, presetRegistrationThreads);
        }
        int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(2, Math.min(8, cores / 2));
    }

    TweaksConfig sanitised() {
        if (maxIndexedItemIds < 1024) {
            maxIndexedItemIds = 1024;
        }
        if (presetRegistrationThreads < 0) {
            presetRegistrationThreads = 0;
        }
        String mode = placeholderMode == null ? "auto" : placeholderMode.trim().toLowerCase(java.util.Locale.ROOT);
        if (!mode.equals("auto") && !mode.equals("always") && !mode.equals("never")) {
            mode = "auto";
        }
        placeholderMode = mode;
        if (priceStreamIntervalMs < 0) {
            priceStreamIntervalMs = 0;
        } else if (priceStreamIntervalMs > 0) {
            priceStreamIntervalMs = Math.max(50, Math.min(60_000, priceStreamIntervalMs));
        }
        searchDebounceMs = Math.max(0, Math.min(2_000, searchDebounceMs));
        cacheExistingMarketsMs = Math.max(0, Math.min(60_000, cacheExistingMarketsMs));
        return this;
    }

    static boolean needsRewrite(String originalJson, TweaksConfig sanitised) {
        try {
            JsonElement parsedOriginal = JsonParser.parseString(originalJson);
            if (!parsedOriginal.isJsonObject()) {
                return true;
            }
            JsonObject originalObj = parsedOriginal.getAsJsonObject();
            JsonObject expectedObj = GSON.toJsonTree(sanitised).getAsJsonObject();
            for (String key : expectedObj.keySet()) {
                if (!originalObj.has(key) || !expectedObj.get(key).equals(originalObj.get(key))) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static TweaksConfig defaults() {
        return new TweaksConfig();
    }
}

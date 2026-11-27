package com.hunter.stockmarkettweaks;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TweaksConfigTest {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    @Test
    void presetThreadsAreClampedToSaneRange() {
        TweaksConfig config = new TweaksConfig();
        config.presetRegistrationThreads = 1000;
        assertTrue(config.effectivePresetThreads() <= 32);

        config.presetRegistrationThreads = -5;
        assertTrue(config.effectivePresetThreads() >= 1);
    }

    @Test
    void autoThreadsAreBetweenTwoAndEight() {
        TweaksConfig config = new TweaksConfig();
        config.presetRegistrationThreads = 0;
        int threads = config.effectivePresetThreads();
        assertTrue(threads >= 2 && threads <= 8, "auto threads was " + threads);
    }

    @Test
    void sanitiserRestoresBoundsAndModes() {
        TweaksConfig config = new TweaksConfig();
        config.maxIndexedItemIds = 1;
        config.presetRegistrationThreads = -10;
        config.placeholderMode = "  ALWAYS ";
        config.priceStreamIntervalMs = 10;
        config.searchDebounceMs = 99_999;
        config.cacheExistingMarketsMs = -50;

        TweaksConfig sanitised = config.sanitised();

        assertEquals(1024, sanitised.maxIndexedItemIds);
        assertEquals(0, sanitised.presetRegistrationThreads);
        assertEquals("always", sanitised.placeholderMode);
        assertEquals(50, sanitised.priceStreamIntervalMs);
        assertEquals(2_000, sanitised.searchDebounceMs);
        assertEquals(0, sanitised.cacheExistingMarketsMs);
    }

    @Test
    void sanitiserHandlesInvalidPlaceholderModeAndZeroPriceStream() {
        TweaksConfig config = new TweaksConfig();
        config.placeholderMode = "bogus";
        config.priceStreamIntervalMs = -1;

        TweaksConfig sanitised = config.sanitised();

        assertEquals("auto", sanitised.placeholderMode);
        assertEquals(0, sanitised.priceStreamIntervalMs);
    }

    @Test
    void needsRewriteDetectsMissingKeysAndSanitisedValues() {
        TweaksConfig defaults = new TweaksConfig().sanitised();
        assertTrue(defaults.jeiShiftRightClickCreateMarket);
        String upToDateJson = GSON.toJson(defaults);
        assertFalse(TweaksConfig.needsRewrite(upToDateJson, defaults));

        // Older config missing newer keys should trigger a rewrite to surface defaults.
        String legacyJson = "{\"enableFastItemIdIndex\": true}";
        assertTrue(TweaksConfig.needsRewrite(legacyJson, defaults));

        // Out-of-range value that sanitised() clamped should also trigger a rewrite.
        String unclampedJson = upToDateJson.replace("\"priceStreamIntervalMs\": 200", "\"priceStreamIntervalMs\": 10");
        TweaksConfig clamped = GSON.fromJson(unclampedJson, TweaksConfig.class).sanitised();
        assertTrue(TweaksConfig.needsRewrite(unclampedJson, clamped));
    }
}

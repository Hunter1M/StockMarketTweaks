package com.hunter.stockmarkettweaks;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Wall-clock timers around the two StockMarket world-load phases that dominate the
 * "Loading world" screen. Purely diagnostic - no behaviour.
 */
public final class StartupTimings {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");

    private static volatile long setupStartNs;
    private static volatile long dataStartNs;
    private static volatile long presetStartNs;

    private StartupTimings() {
    }

    public static void presetRegistrationStart() {
        presetStartNs = System.nanoTime();
    }

    /**
     * @param elapsedNanos measured duration of the parallel replacement, or {@code -1} to measure
     *                     the original sequential method from {@link #presetRegistrationStart()}
     */
    public static void presetRegistrationEnd(long elapsedNanos) {
        long start = presetStartNs;
        presetStartNs = 0L;
        if (!TweaksConfig.get().logStartupTimings) {
            return;
        }
        long nanos = elapsedNanos >= 0
                ? elapsedNanos
                : (start == 0L ? -1L : System.nanoTime() - start);
        if (nanos < 0) {
            return;
        }
        LOG.info("[StockMarketTweaks] Preset pre-registration ({} path) took {} ms.",
                elapsedNanos >= 0 ? "parallel" : "StockMarket",
                String.format("%.1f", nanos / 1_000_000.0));
    }

    public static void stockMarketSetupStart() {
        setupStartNs = System.nanoTime();
    }

    public static void stockMarketSetupEnd() {
        long start = setupStartNs;
        setupStartNs = 0L;
        if (start == 0L || !TweaksConfig.get().logStartupTimings) {
            return;
        }
        LOG.info("[StockMarketTweaks] StockMarket server setup finished in {} ms.",
                String.format("%.1f", (System.nanoTime() - start) / 1_000_000.0));
    }

    public static void dataLoadStart() {
        dataStartNs = System.nanoTime();
    }

    public static void dataLoadEnd() {
        long start = dataStartNs;
        dataStartNs = 0L;
        if (start == 0L || !TweaksConfig.get().logStartupTimings) {
            return;
        }
        LOG.info("[StockMarketTweaks] DataManager.load (markets, plugins, presets, news) took {} ms.",
                String.format("%.1f", (System.nanoTime() - start) / 1_000_000.0));
    }
}

package com.hunter.stockmarkettweaks;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deterministic phase rotation used to de-synchronise periodic work across markets.
 * <p>
 * Several StockMarket loops run on a fixed cadence <b>per market</b> but start their counter at
 * zero, so every market in the world fires on the same tick (all TargetPriceBot markets every
 * 5th tick, all depth-memory fades on the same second). Handing out a rotating phase spreads the
 * same total work evenly over the cycle instead of producing a spike.
 */
public final class Stagger {

    private static final AtomicInteger COUNTER = new AtomicInteger();

    private Stagger() {
    }

    public static int next(int modulo) {
        if (modulo <= 1) {
            return 0;
        }
        return Math.floorMod(COUNTER.getAndIncrement(), modulo);
    }

    /**
     * Low-discrepancy phase in {@code [0, 1)} (golden-ratio sequence). Used where the work is
     * spread over a continuous cycle (e.g. a 1-second fade clock) rather than a small modulo.
     */
    public static double nextFraction() {
        double golden = 0.6180339887498949;
        double value = (COUNTER.getAndIncrement() * golden) % 1.0;
        return value < 0 ? value + 1.0 : value;
    }
}

package com.hunter.stockmarkettweaks;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;

/**
 * Gives every {@code VirtualOrderbook} a different initial depth-fade phase.
 *
 * <p>2.2.0's depth memory accumulates {@code fadeClockSeconds} from 0 in every market and runs its
 * 1-second recovery step when the counter crosses 1. All markets therefore run the step on the
 * same tick - a periodic spike that grows with the number of markets (the code itself carries a
 * TODO for this: "stagger by item id if many busy markets ever line up in the same tick").
 *
 * <p>{@code fadeClockSeconds} does not exist in the 2.1.x jars, so the field is resolved
 * reflectively and the whole tweak quietly becomes a no-op there. No shadow is used, which keeps
 * the mixin itself version-tolerant.
 */
public final class DepthFadeStagger {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");

    private static volatile boolean resolved;
    private static volatile Field field;
    private static volatile boolean warnedMissing;

    private DepthFadeStagger() {
    }

    public static void apply(Object orderbook) {
        Field fadeField = field();
        if (fadeField == null) {
            return;
        }
        try {
            fadeField.setDouble(orderbook, Stagger.nextFraction());
        } catch (Throwable ignored) {
            // never let a cosmetic phase tweak break market construction
        }
    }

    private static Field field() {
        Field cached = field;
        if (resolved) {
            return cached;
        }
        resolved = true;
        try {
            Class<?> type = Class.forName(
                    "net.kroia.stockmarket.stockmarket.market.core.VirtualOrderbook",
                    false,
                    DepthFadeStagger.class.getClassLoader());
            Field fadeClock = type.getDeclaredField("fadeClockSeconds");
            fadeClock.setAccessible(true);
            field = fadeClock;
            cached = fadeClock;
        } catch (Throwable t) {
            if (!warnedMissing) {
                warnedMissing = true;
                LOG.debug("[StockMarketTweaks] Depth-fade stagger not applicable to this StockMarket version ({}).",
                        t.getClass().getSimpleName());
            }
        }
        return cached;
    }
}

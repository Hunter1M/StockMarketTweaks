package com.hunter.stockmarkettweaks.mixin.stockmarket;

import com.hunter.stockmarkettweaks.TweaksConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Adds covering indexes for StockMarket's history queries.
 *
 * <p><b>OrderHistory:</b> the shipped schema has {@code (itemid, accountid)}, but the "My History"
 * tab queries by <b>user</b> ({@code userid_one} / {@code userid_two}) ordered by {@code time},
 * and account views query by {@code accountid} ordered by {@code time}. Those are table scans that
 * grow with every completed player trade.
 *
 * <p><b>MarketPrice:</b> 2.2.0's {@code getWindowStats} filters the outer query by {@code time}
 * only ({@code WHERE m.time >= ?}), so the shipped {@code (marketid, time)} index is not used;
 * {@code getOldestTimestamp} runs {@code MIN(time)}. A {@code (time)} index covers both.
 *
 * <p>All statements are additive ({@code IF NOT EXISTS}), one-time, and run right after
 * StockMarket's own schema file, so the tables are guaranteed to exist. On a very large existing
 * history the first server start may spend a few seconds building them; later starts are instant.
 */
@Mixin(targets = "net.kroia.stockmarket.data.DatabaseManager", remap = false)
public abstract class DatabaseManagerMixin {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");

    private static final String[] ORDER_HISTORY_INDEXES = {
            "CREATE INDEX IF NOT EXISTS idx_orderhistory_user1_time ON OrderHistory (userid_one, time DESC)",
            "CREATE INDEX IF NOT EXISTS idx_orderhistory_user2_time ON OrderHistory (userid_two, time DESC)",
            "CREATE INDEX IF NOT EXISTS idx_orderhistory_account_time ON OrderHistory (accountid, time DESC)"
    };

    private static final String[] MARKET_PRICE_INDEXES = {
            "CREATE INDEX IF NOT EXISTS idx_marketprice_time ON MarketPrice (time)"
    };

    @Shadow
    public abstract Connection getConnection();

    @Inject(method = "executeSqlFile", at = @At("RETURN"), remap = false)
    private void stockmarkettweaks$createIndexes(String resourcePath, CallbackInfo ci) {
        if (!TweaksConfig.get().createHistoryIndexes) {
            return;
        }
        if (resourcePath == null) {
            return;
        }
        if (resourcePath.endsWith("OrderHistory.sql")) {
            stockmarkettweaks$run("order-history", ORDER_HISTORY_INDEXES);
        } else if (resourcePath.endsWith("MarketPrice.sql")) {
            stockmarkettweaks$run("market-price", MARKET_PRICE_INDEXES);
        }
    }

    @Unique
    private void stockmarkettweaks$run(String label, String[] statements) {
        Connection connection = getConnection();
        if (connection == null) {
            return;
        }
        long start = System.nanoTime();
        int created = 0;
        try (Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                try {
                    statement.execute(sql);
                    created++;
                } catch (SQLException e) {
                    LOG.debug("[StockMarketTweaks] Could not create {} index (schema drift?): {}", label, e.getMessage());
                }
            }
        } catch (SQLException e) {
            LOG.warn("[StockMarketTweaks] {} index creation failed.", label, e);
            return;
        }
        if (created > 0) {
            LOG.info("[StockMarketTweaks] {} indexes ready ({} statements, {} ms).",
                    label, created, String.format("%.1f", (System.nanoTime() - start) / 1_000_000.0));
        }
    }
}

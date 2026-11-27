package com.hunter.stockmarkettweaks;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * O(1) identity index over BankSystem's {@code ItemIDManager.itemIDMap}.
 *
 * <h2>Why this exists</h2>
 * BankSystem resolves an {@link ItemStack} to an {@code ItemID} by linearly scanning every
 * registered ItemID in the world (see {@code ItemIDManager#getItemID}). If the cheap
 * {@code isSameItemSameComponents} pass misses - which it always does for stacks whose identity
 * lives in data components (enchanted books, potions, tipped arrows, modded component items) -
 * a <b>second</b> full scan re-serialises every registered ItemStack to NBT and compares tags.
 *
 * <p>StockMarket's world-load path calls that lookup once per market preset
 * ({@code StockMarketModBackend#preRegisterPresetItemStacks}). With a vanilla-sized registry
 * (~1.3k IDs) that is tolerable; with a large pack (5k-30k+ IDs) it turns into
 * {@code presets x itemIDs x NBT-encode} work on the server thread - the multi-minute
 * "Loading world" stall players report.
 *
 * <p>The index is built from the very same templates BankSystem stores and keyed by the very
 * same NBT encoding its fallback uses, so a hit returns exactly the ID the linear scan would
 * have found. Every mutation of the underlying map either updates the index incrementally
 * (registrations) or invalidates it (load/sync/merge/clear). A miss can additionally fall back
 * to the cheap component scan, so exotic component values can never make the result stricter
 * than vanilla BankSystem.
 */
public final class ItemIdFastIndex {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");

    /** Sentinel returned by {@link #lookup(ItemStack)} when the stack is definitely not registered. */
    public static final Object MISS = new Object();

    private static volatile boolean disabled;
    private static volatile Supplier<HolderLookup.Provider> accessSupplier = () -> null;

    /** Templates without a component patch, keyed by item. */
    private static volatile Map<Item, Object> plainIndex;
    /** Templates with a component patch, keyed by their NBT encoding. */
    private static volatile Map<Tag, Object> componentIndex;
    private static volatile int indexedMapSize = Integer.MIN_VALUE;
    private static volatile HolderLookup.Provider indexedAccess;
    /** True when every non-empty entry in itemIDMap was normalised and indexed without error. */
    private static volatile boolean plainIndexComplete;
    /** Monotonic counter bumped on invalidate() so an in-flight rebuild cannot commit stale data. */
    private static volatile long generation;

    /**
     * Registration runs in a loop inside BankSystem; while a batch is in flight the live map
     * grows but the index does not (new shorts are only known at RETURN). Lookups then verify a
     * miss with the cheap component scan instead of trusting the index.
     */
    private static final AtomicInteger batchDepth = new AtomicInteger();
    private static final Object REBUILD_LOCK = new Object();

    private static final AtomicLong hits = new AtomicLong();
    private static final AtomicLong misses = new AtomicLong();
    private static final AtomicLong scanFallbacks = new AtomicLong();
    private static final AtomicLong rebuilds = new AtomicLong();
    private static final AtomicLong invalidations = new AtomicLong();
    private static final AtomicLong encodeFailures = new AtomicLong();
    private static volatile boolean batchTrackingSeen;
    private static volatile long lastRebuildNanos;

    private ItemIdFastIndex() {
    }

    public static void setAccessSupplier(Supplier<HolderLookup.Provider> supplier) {
        accessSupplier = supplier == null ? () -> null : supplier;
    }

    public static void disable() {
        disabled = true;
        invalidate();
    }

    public static boolean isDisabled() {
        return disabled;
    }

    public static void invalidate() {
        synchronized (REBUILD_LOCK) {
            generation++;
            invalidations.incrementAndGet();
            indexedMapSize = Integer.MIN_VALUE;
            indexedAccess = null;
            plainIndexComplete = false;
            plainIndex = null;
            componentIndex = null;
        }
    }

    public static void beginBatch() {
        if (!batchTrackingSeen) {
            batchTrackingSeen = true;
            LOG.info("[StockMarketTweaks] ItemID registration batch tracking active.");
        }
        int depth = batchDepth.incrementAndGet();
        if (depth > 64) {
            // A previous batch leaked its RETURN injector (exception path). Reset to 1 (this
            // active batch) rather than staying permanently in "unverified index" mode.
            batchDepth.set(1);
        }
    }

    public static void endBatch() {
        batchDepth.updateAndGet(v -> v > 0 ? v - 1 : 0);
    }

    /**
     * @return the resolved {@code ItemID}, {@link #MISS} when the stack is definitely unknown,
     *         or {@code null} when this class cannot answer and the caller must run the original
     *         BankSystem lookup.
     */
    public static Object lookup(ItemStack stack) {
        if (disabled || stack == null || stack.isEmpty() || !TweaksConfig.get().enableFastItemIdIndex) {
            return null;
        }
        if (!BankSystemBridge.available()) {
            return null;
        }
        Map<Object, ItemStack> map = BankSystemBridge.itemIdMap();
        if (map == null) {
            return null;
        }
        try {
            ensureIndex(map);
        } catch (Throwable t) {
            disable();
            LOG.warn("[StockMarketTweaks] ItemID index disabled after a build failure.", t);
            return null;
        }

        Map<Item, Object> plain = plainIndex;
        Map<Tag, Object> components = componentIndex;
        if (plain == null || components == null) {
            return null;
        }

        // Fast path: no components means normalisation is a no-op (it only strips component
        // types), so the item itself is the complete identity.
        if (stack.getComponentsPatch().isEmpty()) {
            Object id = plain.get(stack.getItem());
            if (id != null) {
                hits.incrementAndGet();
                return id;
            }
            return verifyPlainMiss(map, stack);
        }

        // Normalise first, exactly like BankSystem: volatile components are stripped before
        // identity is evaluated, so a stack that only carried volatile data is a plain stack.
        ItemStack query = BankSystemBridge.normalize(stack.copy());
        if (query == null) {
            return null;
        }
        query.setCount(1);

        if (query.getComponentsPatch().isEmpty()) {
            Object id = plain.get(query.getItem());
            if (id != null) {
                hits.incrementAndGet();
                return id;
            }
            return verifyPlainMiss(map, query);
        }

        HolderLookup.Provider access = accessSupplier.get();
        if (access == null) {
            return null; // server registry not available yet - let the original run
        }
        if (access != indexedAccess) {
            ensureIndex(map);
            // ensureIndex may have swapped in a fresh map; re-read it.
            components = componentIndex;
            if (components == null || access != indexedAccess) {
                return null;
            }
        }

        Tag key;
        try {
            key = BankSystemBridge.encode(query, access);
        } catch (Throwable t) {
            encodeFailures.incrementAndGet();
            return null;
        }

        Object id = components.get(key);
        if (id != null) {
            hits.incrementAndGet();
            return id;
        }
        return verifyComponentMiss(map, query);
    }

    /**
     * Plain-stack miss: plain items are keyed directly by {@link Item} with no NBT encoding, so
     * when the index is complete and in sync with the live map a miss is guaranteed definitive.
     * That keeps {@code createDefaultItemIDs()} O(M) instead of O(M^2) on brand-new worlds.
     * If a batch has grown the live map ahead of the index (or an entry failed to normalise),
     * fall back to the component scan so duplicate stacks in the same batch never mint twice.
     */
    private static Object verifyPlainMiss(Map<Object, ItemStack> map, ItemStack query) {
        if (plainIndexComplete && map.size() == indexedMapSize) {
            misses.incrementAndGet();
            return MISS;
        }
        return scanLiveMap(map, query);
    }

    /**
     * Component-stack miss: either the stack really is unregistered, a batch has grown the live
     * map ahead of the index, or an exotic component value encoded differently. Always scan when
     * a batch has added unindexed entries (even if {@code safeComponentScanOnMiss} is false) so
     * duplicates within the same batch cannot mint a second ItemID.
     */
    private static Object verifyComponentMiss(Map<Object, ItemStack> map, ItemStack query) {
        boolean batchAhead = batchDepth.get() > 0 && map.size() != indexedMapSize;
        if (!batchAhead && !TweaksConfig.get().safeComponentScanOnMiss) {
            misses.incrementAndGet();
            return MISS;
        }
        return scanLiveMap(map, query);
    }

    private static Object scanLiveMap(Map<Object, ItemStack> map, ItemStack query) {
        scanFallbacks.incrementAndGet();
        for (Map.Entry<Object, ItemStack> entry : map.entrySet()) {
            if (ItemStack.isSameItemSameComponents(query, entry.getValue())) {
                hits.incrementAndGet();
                return entry.getKey();
            }
        }
        misses.incrementAndGet();
        return MISS;
    }

    /** Called from the {@code registerItemStackServerSide_direct(List)} RETURN injector. */
    public static void onRegistered(List<ItemStack> stacks, List<?> ids) {
        try {
            if (stacks == null || ids == null || stacks.size() != ids.size()) {
                invalidate();
                return;
            }
            synchronized (REBUILD_LOCK) {
                Map<Item, Object> plain = plainIndex;
                Map<Tag, Object> components = componentIndex;
                if (plain == null || components == null) {
                    return; // never built or invalidated; the next lookup builds from the full map
                }
                Map<Object, ItemStack> map = BankSystemBridge.itemIdMap();
                if (map == null) {
                    invalidate();
                    return;
                }
                HolderLookup.Provider access = accessSupplier.get();
                // If the index was originally built before the server registry was available (or
                // for a different server), do not advance indexedAccess without rebuilding the
                // component index from the full map.
                if (indexedAccess != access) {
                    invalidate();
                    return;
                }

                for (int i = 0; i < stacks.size(); i++) {
                    ItemStack stack = stacks.get(i);
                    Object id = ids.get(i);
                    if (stack == null || stack.isEmpty() || !BankSystemBridge.isValid(id)) {
                        continue;
                    }
                    ItemStack template = BankSystemBridge.normalize(stack.copy());
                    if (template == null) {
                        invalidate();
                        return;
                    }
                    template.setCount(1);
                    if (template.getComponentsPatch().isEmpty()) {
                        plain.put(template.getItem(), id);
                    } else if (access != null) {
                        try {
                            components.put(BankSystemBridge.encode(template, access), id);
                        } catch (Throwable ignored) {
                            encodeFailures.incrementAndGet();
                            invalidate();
                            return;
                        }
                    } else {
                        // A component stack was registered while access is unavailable; invalidate
                        // so it gets indexed once access exists instead of masking it via map size.
                        invalidate();
                        return;
                    }
                }
                indexedMapSize = map.size();
            }
        } catch (Throwable t) {
            invalidate();
            LOG.debug("[StockMarketTweaks] Incremental ItemID index update failed; will rebuild.", t);
        }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private static void ensureIndex(Map<Object, ItemStack> map) {
        int size = map.size();
        HolderLookup.Provider access = accessSupplier.get();

        boolean sameSize = indexedMapSize == size;
        boolean sameAccess = indexedAccess == access;

        if (sameSize && sameAccess && plainIndex != null && componentIndex != null) {
            return;
        }
        // Mid-batch the live map legitimately grows without the index following it; do not
        // rebuild for every element. A missing index or a newly available RegistryAccess still builds.
        if (indexedMapSize != Integer.MIN_VALUE && sameAccess && batchDepth.get() > 0) {
            return;
        }
        synchronized (REBUILD_LOCK) {
            // Re-read live size/access under the lock in case another thread mutated or rebuilt.
            int liveSize = map.size();
            HolderLookup.Provider liveAccess = accessSupplier.get();
            if (indexedMapSize == liveSize
                    && indexedAccess == liveAccess
                    && plainIndex != null
                    && componentIndex != null) {
                return;
            }
            if (indexedMapSize != Integer.MIN_VALUE && indexedAccess == liveAccess && batchDepth.get() > 0) {
                return;
            }
            rebuild(map, liveAccess);
        }
    }

    private static void rebuild(Map<Object, ItemStack> map, HolderLookup.Provider access) {
        long startGen = generation;
        int size = map.size();
        if (size > TweaksConfig.get().maxIndexedItemIds) {
            disable();
            LOG.warn("[StockMarketTweaks] {} ItemIDs exceed maxIndexedItemIds; using the original lookup.", size);
            return;
        }
        long start = System.nanoTime();

        Map<Item, Object> plain = new ConcurrentHashMap<>(Math.max(64, size));
        Map<Tag, Object> components = new ConcurrentHashMap<>(Math.max(16, size / 4));
        boolean allNormalised = true;

        for (Map.Entry<Object, ItemStack> entry : map.entrySet()) {
            ItemStack template = entry.getValue();
            if (template == null || template.isEmpty()) {
                continue;
            }
            if (template.getComponentsPatch().isEmpty()) {
                plain.put(template.getItem(), entry.getKey());
                continue;
            }
            ItemStack normalized;
            try {
                normalized = BankSystemBridge.normalize(template.copy());
            } catch (Throwable t) {
                allNormalised = false;
                continue;
            }
            if (normalized == null) {
                allNormalised = false;
                continue;
            }
            normalized.setCount(1);
            if (normalized.getComponentsPatch().isEmpty()) {
                plain.put(normalized.getItem(), entry.getKey());
            } else if (access != null) {
                try {
                    components.put(BankSystemBridge.encode(normalized, access), entry.getKey());
                } catch (Throwable t) {
                    encodeFailures.incrementAndGet();
                }
            }
        }

        if (generation != startGen || disabled) {
            return;
        }
        plainIndex = plain;
        componentIndex = components;
        plainIndexComplete = allNormalised;
        indexedMapSize = map.size();
        indexedAccess = access;
        lastRebuildNanos = System.nanoTime() - start;
        rebuilds.incrementAndGet();
    }

    public static String statsLine() {
        long hitCount = hits.get();
        long missCount = misses.get();
        long total = hitCount + missCount;
        double hitRate = total == 0 ? 0.0 : (100.0 * hitCount / total);
        return String.format(
                "ItemID index: %s, %d plain + %d component entries, %d lookups (%.1f%% hits), %d rebuilds, %d invalidations, %d scan fallbacks, batchTracking=%s, last rebuild %.1f ms",
                disabled ? "DISABLED" : "active",
                plainIndex == null ? 0 : plainIndex.size(),
                componentIndex == null ? 0 : componentIndex.size(),
                total, hitRate, rebuilds.get(), invalidations.get(), scanFallbacks.get(),
                batchTrackingSeen, lastRebuildNanos / 1_000_000.0);
    }

    public static void logStats(String when) {
        if (!TweaksConfig.get().logStartupTimings) {
            return;
        }
        LOG.info("[StockMarketTweaks] {} - {}", when, statsLine());
    }
}

package com.hunter.stockmarkettweaks;

import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Drop-in replacement for {@code StockMarketModBackend#preRegisterPresetItemStacks}.
 *
 * <p>The original walks every preset on the server thread and, for each one:
 * <ol>
 *   <li>builds the preset ItemStack (JSON -&gt; data components -&gt; normalisation), then</li>
 *   <li>calls BankSystem's single-stack registration, which performs a linear ItemID lookup.</li>
 * </ol>
 * Both halves are independent per preset, so this version builds the stacks on a small worker
 * pool and then registers the whole list in <b>one</b> bulk call. The registration order is
 * unchanged, so freshly minted shorts are allocated exactly like before.
 *
 * <p>All StockMarket access is reflective: the tweak mod never links against StockMarket.
 * If anything does not resolve, {@link #run()} returns {@code false} and the original method
 * executes untouched.
 */
public final class PresetRegistrar {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");

    private static boolean resolved;
    private static boolean available;

    private static MethodHandle H_GET_SERVER_INSTANCES;
    private static MethodHandle H_GET_CATEGORIES;
    private static MethodHandle H_GET_PRESETS;
    private static MethodHandle H_TO_ITEM_STACK;
    private static MethodHandle H_SET_REGISTERED_SHORT;
    private static Field F_SERVER_INSTANCES;
    private static Field F_PRESET_MANAGER;

    private PresetRegistrar() {
    }

    public static synchronized boolean init() {
        if (resolved) {
            return available;
        }
        resolved = true;
        try {
            ClassLoader cl = PresetRegistrar.class.getClassLoader();
            Class<?> backend = Class.forName("net.kroia.stockmarket.StockMarketModBackend", false, cl);
            Class<?> instances = Class.forName("net.kroia.stockmarket.StockMarketModBackend$ServerInstances", false, cl);
            Class<?> presetManager = Class.forName("net.kroia.stockmarket.stockmarket.market.preset.MarketPresetManager", false, cl);
            Class<?> presetCategory = Class.forName("net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory", false, cl);
            Class<?> preset = Class.forName("net.kroia.stockmarket.stockmarket.market.preset.MarketPreset", false, cl);

            MethodHandles.Lookup lookup = MethodHandles.lookup();
            // 2.2.0 exposes getServerInstances(); 2.1.x only has the private static field.
            try {
                H_GET_SERVER_INSTANCES = lookup.findStatic(backend, "getServerInstances", MethodType.methodType(instances));
            } catch (NoSuchMethodException e) {
                F_SERVER_INSTANCES = backend.getDeclaredField("SERVER_INSTANCES");
                F_SERVER_INSTANCES.setAccessible(true);
            }
            F_PRESET_MANAGER = instances.getField("PRESET_MANAGER");
            H_GET_CATEGORIES = lookup.findVirtual(presetManager, "getCategories", MethodType.methodType(List.class));
            H_GET_PRESETS = lookup.findVirtual(presetCategory, "getPresets", MethodType.methodType(List.class));
            H_TO_ITEM_STACK = lookup.findVirtual(preset, "toItemStack", MethodType.methodType(ItemStack.class));
            H_SET_REGISTERED_SHORT = lookup.findVirtual(preset, "setRegisteredItemIDShort", MethodType.methodType(void.class, short.class));

            available = true;
            LOG.info("[StockMarketTweaks] StockMarket preset bridge resolved.");
        } catch (Throwable t) {
            available = false;
            LOG.warn("[StockMarketTweaks] StockMarket preset bridge unavailable - preset pre-registration stays sequential.", t);
        }
        return available;
    }

    /**
     * Replaces {@code preRegisterPresetItemStacks}.
     *
     * @return {@code true} when the work was done and the original method must be cancelled.
     */
    public static boolean run() {
        TweaksConfig cfg = TweaksConfig.get();
        if (!cfg.enableParallelPresetRegistration || !init() || !BankSystemBridge.available()) {
            return false;
        }
        long start = System.nanoTime();
        try {
            Object serverInstances = serverInstances();
            if (serverInstances == null) {
                return false;
            }
            Object presetManager = F_PRESET_MANAGER.get(serverInstances);
            if (presetManager == null) {
                return false;
            }
            @SuppressWarnings("unchecked")
            List<Object> categories = (List<Object>) H_GET_CATEGORIES.invoke(presetManager);
            if (categories == null || categories.isEmpty()) {
                // Nothing to do; still cancel so the original does not re-walk an empty list.
                log(cfg, 0, 0, 0, System.nanoTime() - start);
                return true;
            }

            List<Object> presets = new ArrayList<>();
            for (Object category : categories) {
                @SuppressWarnings("unchecked")
                List<Object> categoryPresets = (List<Object>) H_GET_PRESETS.invoke(category);
                if (categoryPresets != null && !categoryPresets.isEmpty()) {
                    presets.addAll(categoryPresets);
                }
            }
            if (presets.isEmpty()) {
                log(cfg, 0, 0, 0, System.nanoTime() - start);
                return true;
            }

            ItemStack[] stacks = buildStacks(presets, cfg.effectivePresetThreads());

            // Register in one bulk call, preserving the original category/preset order.
            List<ItemStack> toRegister = new ArrayList<>(stacks.length);
            List<Integer> presetIndex = new ArrayList<>(stacks.length);
            for (int i = 0; i < stacks.length; i++) {
                ItemStack stack = stacks[i];
                if (stack != null && !stack.isEmpty()) {
                    toRegister.add(stack);
                    presetIndex.add(i);
                }
            }

            List<Object> ids = toRegister.isEmpty() ? List.of() : BankSystemBridge.register(toRegister);
            if (ids.size() != toRegister.size()) {
                // BankSystem bailed out (latch, bridge failure, ...). Let the original path run;
                // registration is idempotent, so anything already minted is simply re-used.
                LOG.warn("[StockMarketTweaks] Bulk preset registration returned {} of {} IDs; falling back to the original path.",
                        ids.size(), toRegister.size());
                return false;
            }
            int registered = 0;
            for (int i = 0; i < ids.size() && i < presetIndex.size(); i++) {
                Object id = ids.get(i);
                if (!BankSystemBridge.isValid(id)) {
                    continue;
                }
                short shortId = BankSystemBridge.shortOf(id);
                if (shortId <= 0) {
                    continue;
                }
                try {
                    H_SET_REGISTERED_SHORT.invoke(presets.get(presetIndex.get(i)), shortId);
                    registered++;
                } catch (Throwable t) {
                    LOG.debug("[StockMarketTweaks] Could not assign ItemID short to a preset.", t);
                }
            }

            log(cfg, presets.size(), toRegister.size(), registered, System.nanoTime() - start);
            return true;
        } catch (Throwable t) {
            LOG.warn("[StockMarketTweaks] Parallel preset registration failed; falling back to the original path.", t);
            return false;
        }
    }

    private static Object serverInstances() throws Throwable {
        if (H_GET_SERVER_INSTANCES != null) {
            return H_GET_SERVER_INSTANCES.invoke();
        }
        return F_SERVER_INSTANCES == null ? null : F_SERVER_INSTANCES.get(null);
    }

    private static ItemStack[] buildStacks(List<Object> presets, int threads) {
        int n = presets.size();
        ItemStack[] stacks = new ItemStack[n];
        int workers = Math.max(1, Math.min(threads, n));
        if (workers == 1) {
            for (int i = 0; i < n; i++) {
                stacks[i] = toStack(presets.get(i));
            }
            return stacks;
        }

        ExecutorService pool = Executors.newFixedThreadPool(workers, runnable -> {
            Thread thread = new Thread(runnable, "stockmarkettweaks-presets");
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<Callable<Void>> tasks = new ArrayList<>(workers);
            for (int worker = 0; worker < workers; worker++) {
                final int from = (int) ((long) n * worker / workers);
                final int to = (int) ((long) n * (worker + 1) / workers);
                tasks.add(() -> {
                    for (int i = from; i < to; i++) {
                        stacks[i] = toStack(presets.get(i));
                    }
                    return null;
                });
            }
            for (Future<Void> future : pool.invokeAll(tasks)) {
                future.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warn("[StockMarketTweaks] Parallel preset stack build interrupted; continuing with the stacks already built.", e);
        } catch (Throwable t) {
            LOG.warn("[StockMarketTweaks] Parallel preset stack build failed; continuing with the stacks already built.", t);
        } finally {
            pool.shutdownNow();
        }
        return stacks;
    }

    private static ItemStack toStack(Object preset) {
        try {
            ItemStack stack = (ItemStack) H_TO_ITEM_STACK.invoke(preset);
            return stack == null ? ItemStack.EMPTY : stack;
        } catch (Throwable t) {
            LOG.debug("[StockMarketTweaks] Preset ItemStack build failed; preset skipped.", t);
            return ItemStack.EMPTY;
        }
    }

    private static void log(TweaksConfig cfg, int presets, int stacks, int registered, long nanos) {
        if (!cfg.logStartupTimings) {
            return;
        }
        LOG.info("[StockMarketTweaks] Pre-registered {} preset ItemStacks ({} built, {} shorts assigned) in {} ms using {} threads.",
                presets, stacks, registered, String.format("%.1f", nanos / 1_000_000.0),
                cfg.effectivePresetThreads());
    }
}

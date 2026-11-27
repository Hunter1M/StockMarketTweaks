package com.hunter.stockmarkettweaks.client;

import com.hunter.stockmarkettweaks.TweaksConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coalesces the preset screens' grid rebuilds while the user is typing.
 *
 * <p>Both {@code PresetEditorTab} and {@code CreateMarketTab} rebuild their whole item grid from
 * the search text on every keystroke. The rebuild walks every preset, builds a tooltip for the
 * filter ({@code ItemStack.getTooltipLines}) and recreates one widget per match. With thousands of
 * presets in a large pack that is a visible freeze per character.
 *
 * <p>This debouncer defers the rebuild until the user has stopped typing for
 * {@code searchDebounceMs} (default 150 ms). Multiple keystrokes collapse into one rebuild. The
 * deferred call runs on the client thread via {@link Minecraft#execute(Runnable)} and is skipped if
 * the screen was closed in the meantime.
 */
public final class ClientSearchDebouncer {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");

    private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "stockmarkettweaks-search");
        thread.setDaemon(true);
        return thread;
    });

    /** Per-owner, per-method pending task, weakly keyed by owner so closed widgets can be GC'd. */
    private static final Map<Object, Map<String, PendingEntry>> PENDING = new WeakHashMap<>();
    private static final AtomicLong SEQUENCE = new AtomicLong();

    private static final Map<String, Method> METHODS = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Field> SEARCH_FIELDS = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Field> CATEGORY_FIELDS = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> GET_TEXT_METHODS = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> AVAILABLE_MARKETS_METHODS = new ConcurrentHashMap<>();
    private static final Field MISSING_FIELD;
    private static final Method MISSING_METHOD;

    static {
        try {
            MISSING_FIELD = ClientSearchDebouncer.class.getDeclaredField("LOG");
            MISSING_METHOD = ClientSearchDebouncer.class.getDeclaredMethod("isStockMarketScreen", Screen.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final ThreadLocal<Boolean> DISPATCH = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private record PendingEntry(long seq, ScheduledFuture<?> future) {
    }

    private ClientSearchDebouncer() {
    }

    /** Debounces {@code rebuildItemGrid} on the preset tabs. */
    public static boolean deferRebuild(Object owner) {
        return defer(owner, "rebuildItemGrid");
    }

    /** Cancels any pending deferred invocation for {@code (owner, methodName)}. */
    public static void cancelPending(Object owner, String methodName) {
        if (owner == null || methodName == null) {
            return;
        }
        PendingEntry previous;
        synchronized (PENDING) {
            Map<String, PendingEntry> perMethod = PENDING.get(owner);
            if (perMethod == null) {
                return;
            }
            previous = perMethod.remove(methodName);
            if (perMethod.isEmpty()) {
                PENDING.remove(owner);
            }
        }
        if (previous != null) {
            previous.future().cancel(false);
        }
    }

    /** @return {@code true} when currently executing a debounced callback on this thread. */
    public static boolean isDispatching() {
        return Boolean.TRUE.equals(DISPATCH.get());
    }

    /**
     * @param owner      the widget whose method should run
     * @param methodName the no-arg private method to invoke after the delay
     * @return {@code true} when the call was deferred and the caller should cancel it
     */
    public static boolean defer(Object owner, String methodName) {
        if (Boolean.TRUE.equals(DISPATCH.get())) {
            return false; // this is the deferred invocation itself
        }
        int delay = TweaksConfig.get().searchDebounceMs;
        if (delay <= 0) {
            return false;
        }
        Minecraft minecraft = Minecraft.getInstance();
        Screen screen = minecraft.screen;
        if (!isStockMarketScreen(screen)) {
            return false; // not one of the StockMarket screens: keep the original timing
        }

        long seq = SEQUENCE.incrementAndGet();
        WeakReference<Object> ownerRef = new WeakReference<>(owner);
        WeakReference<Screen> screenRef = new WeakReference<>(screen);

        PendingEntry previous;
        ScheduledFuture<?> scheduled;
        try {
            scheduled = SCHEDULER.schedule(() -> {
                Object target = ownerRef.get();
                if (target == null) {
                    return;
                }
                if (!consumePending(target, methodName, seq)) {
                    return; // superseded by a newer keystroke or an immediate rebuild
                }
                Screen expectedScreen = screenRef.get();
                if (expectedScreen == null) {
                    return;
                }
                try {
                    minecraft.execute(() -> {
                        if (Minecraft.getInstance().screen != expectedScreen) {
                            return; // screen closed or replaced while the task was pending
                        }
                        DISPATCH.set(Boolean.TRUE);
                        try {
                            invoke(target, methodName);
                        } catch (Throwable t) {
                            LOG.debug("[StockMarketTweaks] Deferred {} failed.", methodName, t);
                        } finally {
                            DISPATCH.set(Boolean.FALSE);
                        }
                    });
                } catch (Throwable t) {
                    LOG.debug("[StockMarketTweaks] Could not dispatch deferred search rebuild.", t);
                }
            }, delay, TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            LOG.debug("[StockMarketTweaks] Could not schedule the deferred search rebuild.", t);
            return false;
        }

        synchronized (PENDING) {
            Map<String, PendingEntry> perMethod = PENDING.computeIfAbsent(owner, ignored -> new HashMap<>(2));
            previous = perMethod.put(methodName, new PendingEntry(seq, scheduled));
        }
        if (previous != null) {
            previous.future().cancel(false);
        }
        return true;
    }

    /** Reads {@code owner.searchField.getText()} reflectively, or returns {@code null} if unavailable. */
    public static String readSearchText(Object owner) {
        if (owner == null) {
            return null;
        }
        try {
            Field field = SEARCH_FIELDS.computeIfAbsent(owner.getClass(), type -> findDeclaredField(type, "searchField"));
            if (field == MISSING_FIELD) {
                return null;
            }
            Object searchField = field.get(owner);
            if (searchField == null) {
                return null;
            }
            Method getText = GET_TEXT_METHODS.computeIfAbsent(searchField.getClass(),
                    type -> findMethod(type, "getText"));
            if (getText == MISSING_METHOD) {
                return null;
            }
            Object value = getText.invoke(searchField);
            return value instanceof String text ? text : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Reads {@code owner.selectedCategory} reflectively, or returns {@code null} if unavailable/unset. */
    public static String readSelectedCategory(Object owner) {
        if (owner == null) {
            return null;
        }
        try {
            Field field = CATEGORY_FIELDS.computeIfAbsent(owner.getClass(),
                    type -> findDeclaredField(type, "selectedCategory"));
            if (field == MISSING_FIELD) {
                return null;
            }
            Object value = field.get(owner);
            return value instanceof String category ? category : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Invokes {@code owner.getAvailableMarkets()} reflectively, or returns {@code null} if unavailable. */
    public static List<?> readAvailableMarkets(Object owner) {
        if (owner == null) {
            return null;
        }
        try {
            Method method = AVAILABLE_MARKETS_METHODS.computeIfAbsent(owner.getClass(),
                    type -> findMethod(type, "getAvailableMarkets"));
            if (method == MISSING_METHOD) {
                return null;
            }
            Object value = method.invoke(owner);
            return value instanceof List<?> list ? list : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean consumePending(Object owner, String methodName, long expectedSeq) {
        synchronized (PENDING) {
            Map<String, PendingEntry> perMethod = PENDING.get(owner);
            if (perMethod == null) {
                return false;
            }
            PendingEntry current = perMethod.get(methodName);
            if (current == null || current.seq() != expectedSeq) {
                return false;
            }
            perMethod.remove(methodName);
            if (perMethod.isEmpty()) {
                PENDING.remove(owner);
            }
            return true;
        }
    }

    private static boolean isStockMarketScreen(Screen screen) {
        return screen != null && screen.getClass().getName().startsWith("net.kroia.stockmarket.");
    }

    private static void invoke(Object owner, String methodName) throws Exception {
        String key = owner.getClass().getName() + '#' + methodName;
        Method method = METHODS.computeIfAbsent(key, ignored -> {
            Method found = findMethod(owner.getClass(), methodName);
            if (found == MISSING_METHOD) {
                throw new IllegalStateException("Method not found: " + key);
            }
            return found;
        });
        method.invoke(owner);
    }

    private static Field findDeclaredField(Class<?> type, String name) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                // continue up hierarchy
            }
        }
        return MISSING_FIELD;
    }

    private static Method findMethod(Class<?> type, String name) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod(name);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                // continue up hierarchy
            }
        }
        return MISSING_METHOD;
    }
}

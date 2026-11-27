package com.hunter.stockmarkettweaks;

import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Compile-time-free bridge to BankSystem's {@code ItemIDManager}.
 * <p>
 * The tweak mod deliberately does not compile against BankSystem. That keeps it loadable
 * across BankSystem service releases and means a renamed/removed internal method only
 * disables the optimisation instead of crashing the game with {@code NoSuchMethodError}.
 * All handles below are looked up once, lazily, and every entry point is defensive.
 */
public final class BankSystemBridge {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");

    private static boolean resolved;
    private static boolean available;

    private static MethodHandle H_GET_MAP;
    private static Field F_ITEM_ID_MAP;
    private static MethodHandle H_REGISTER_LIST;
    private static MethodHandle H_NORMALIZE;
    private static MethodHandle H_GET_SHORT;
    private static MethodHandle H_IS_VALID;
    private static Object INVALID_ID;

    private BankSystemBridge() {
    }

    public static synchronized boolean init() {
        if (resolved) {
            return available;
        }
        resolved = true;
        try {
            ClassLoader cl = BankSystemBridge.class.getClassLoader();
            Class<?> manager = Class.forName("net.kroia.banksystem.util.ItemIDManager", false, cl);
            Class<?> itemId = Class.forName("net.kroia.banksystem.util.ItemID", false, cl);
            Class<?> volatileComponents = Class.forName("net.kroia.banksystem.util.VolatileItemComponents", false, cl);

            MethodHandles.Lookup lookup = MethodHandles.lookup();

            // Exact erased descriptors - these mirror BankSystem 1.21.1-2.2.0.
            //
            // IMPORTANT: 2.1.x's getItemIDMap() returns a *copy* (new ConcurrentHashMap<>(itemIDMap)),
            // which would make every indexed lookup O(M) again. Use the live field when possible;
            // the getter stays as a fallback only.
            try {
                F_ITEM_ID_MAP = manager.getDeclaredField("itemIDMap");
                F_ITEM_ID_MAP.setAccessible(true);
            } catch (Throwable ignored) {
                H_GET_MAP = lookup.findStatic(
                        manager, "getItemIDMap",
                        MethodType.methodType(ConcurrentHashMap.class));
            }
            H_REGISTER_LIST = lookup.findStatic(
                    manager, "registerItemStackServerSide_direct",
                    MethodType.methodType(List.class, List.class));
            H_NORMALIZE = lookup.findStatic(
                    volatileComponents, "normalize",
                    MethodType.methodType(ItemStack.class, ItemStack.class));
            H_GET_SHORT = lookup.findVirtual(
                    itemId, "getShort", MethodType.methodType(short.class));
            H_IS_VALID = lookup.findVirtual(
                    itemId, "isValid", MethodType.methodType(boolean.class));
            INVALID_ID = itemId.getField("INVALID_ID").get(null);

            available = true;
            LOG.info("[StockMarketTweaks] BankSystem ItemID bridge resolved.");
        } catch (Throwable t) {
            available = false;
            LOG.warn("[StockMarketTweaks] BankSystem ItemID bridge unavailable - falling back to unmodified behaviour.", t);
        }
        return available;
    }

    public static boolean available() {
        return resolved && available;
    }

    /** @return the live identity map, or {@code null} when BankSystem is not available. */
    @SuppressWarnings("unchecked")
    public static Map<Object, ItemStack> itemIdMap() {
        try {
            if (F_ITEM_ID_MAP != null) {
                return (Map<Object, ItemStack>) F_ITEM_ID_MAP.get(null);
            }
            return (Map<Object, ItemStack>) H_GET_MAP.invoke();
        } catch (Throwable t) {
            disable(t);
            return null;
        }
    }

    /** Normalises a stack exactly like BankSystem's identity boundary does. */
    public static ItemStack normalize(ItemStack stack) {
        try {
            return (ItemStack) H_NORMALIZE.invoke(stack);
        } catch (Throwable t) {
            disable(t);
            return null;
        }
    }

    /** Bulk registration - one lock acquisition instead of one per preset. */
    @SuppressWarnings("unchecked")
    public static List<Object> register(List<ItemStack> stacks) {
        try {
            return (List<Object>) H_REGISTER_LIST.invoke(stacks);
        } catch (Throwable t) {
            disable(t);
            return List.of();
        }
    }

    public static short shortOf(Object itemId) {
        try {
            return (short) H_GET_SHORT.invoke(itemId);
        } catch (Throwable t) {
            disable(t);
            return 0;
        }
    }

    public static boolean isValid(Object itemId) {
        if (itemId == null) {
            return false;
        }
        try {
            return (boolean) H_IS_VALID.invoke(itemId);
        } catch (Throwable t) {
            disable(t);
            return false;
        }
    }

    public static Object invalidId() {
        return INVALID_ID;
    }

    /** Used by the index to encode template stacks the same way BankSystem's fallback does. */
    public static Tag encode(ItemStack stack, net.minecraft.core.HolderLookup.Provider access) {
        return ItemStack.CODEC
                .encodeStart(access.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), stack)
                .getOrThrow();
    }

    private static void disable(Throwable t) {
        if (available) {
            LOG.warn("[StockMarketTweaks] Disabling BankSystem bridge after a reflective failure.", t);
        }
        available = false;
        ItemIdFastIndex.disable();
    }
}

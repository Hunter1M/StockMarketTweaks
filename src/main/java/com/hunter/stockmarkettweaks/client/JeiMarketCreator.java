package com.hunter.stockmarkettweaks.client;

import com.hunter.stockmarkettweaks.TweaksConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Lets admins create a StockMarket for any item directly from JEI via {@code Shift + Right-Click}.
 *
 * <p>Uses the exact same two-step flow as StockMarket's own {@code CreateMarketScreen}:
 * {@code ItemID.getOrRegisterFromItemStackClientSide(stack)} followed by
 * {@code IClientMarketManager.requestCreateMarket(itemID)}. All server-side permission and
 * validation checks run unchanged.
 *
 * <p>Does not import {@code mezz.jei.*} or StockMarket/BankSystem directly: the hovered JEI stack
 * is supplied by {@code StockMarketTweaksJeiPlugin} only when JEI is installed, and StockMarket /
 * BankSystem client methods are resolved reflectively (supporting both 2.1.x and 2.2.0).
 */
public final class JeiMarketCreator {

    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");
    private static final long TOOLTIP_CACHE_TTL_MS = 500L;
    private static final long IN_FLIGHT_TIMEOUT_MS = 10_000L;

    private static volatile Supplier<ItemStack> hoveredItemSupplier;

    private static final ConcurrentHashMap<String, Long> IN_FLIGHT = new ConcurrentHashMap<>();

    // Cached reflective handles into StockMarket / BankSystem client APIs.
    private static volatile boolean bridgeResolved;
    private static volatile boolean bridgeReady;
    private static Method getClientInstancesMethod;
    private static Field clientInstancesField;
    private static Field marketManagerField;
    private static Field settingsField;
    private static Method isMasterServerMethod;
    private static Method isSlaveTrustedMethod;
    private static Method getMarketMethod;
    private static Method getAvailableMarketsMethod;
    private static Method requestCreateMarketMethod;
    private static Method getOrRegisterClientSideMethod;
    private static Method itemIdIsValidMethod;
    private static Method getItemIdMethod;

    // 1-entry cache for the Shift-hover tooltip check so we never repeat lookups per frame.
    private static ItemStack tooltipCachedStack = ItemStack.EMPTY;
    private static int tooltipCachedMarketCount = -1;
    private static long tooltipCachedAtMs;
    private static boolean tooltipCachedHasMarket;

    private JeiMarketCreator() {
    }

    public static void register() {
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, JeiMarketCreator::onMouseButtonPressed);
        NeoForge.EVENT_BUS.addListener(JeiMarketCreator::onItemTooltip);
    }

    public static void setHoveredItemSupplier(Supplier<ItemStack> supplier) {
        hoveredItemSupplier = supplier;
        clearTooltipCache();
    }

    private static void onMouseButtonPressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!TweaksConfig.get().jeiShiftRightClickCreateMarket) {
            return;
        }
        if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_RIGHT || !Screen.hasShiftDown()) {
            return;
        }
        ItemStack hovered = currentHoveredJeiItem();
        if (hovered.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            return;
        }

        // Consume the Shift+Right-Click so JEI does not also open "Show Uses".
        event.setCanceled(true);
        mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        createMarketFor(hovered.copyWithCount(1));
    }

    private static void onItemTooltip(ItemTooltipEvent event) {
        if (!TweaksConfig.get().jeiShiftRightClickCreateMarket || !Screen.hasShiftDown()) {
            return;
        }
        ItemStack hovered = currentHoveredJeiItem();
        if (hovered.isEmpty()) {
            return;
        }
        ItemStack tooltipStack = event.getItemStack();
        if (tooltipStack.isEmpty() || !ItemStack.isSameItemSameComponents(hovered, tooltipStack)) {
            return;
        }
        if (Minecraft.getInstance().level == null || !ensureBridge()) {
            return;
        }
        boolean exists = hasMarketCached(hovered);
        if (exists) {
            event.getToolTip().add(Component.literal("StockMarket: Market already exists")
                    .withStyle(ChatFormatting.GOLD));
        } else {
            event.getToolTip().add(Component.literal("Shift + Right-Click: Create StockMarket")
                    .withStyle(ChatFormatting.AQUA));
        }
    }

    private static ItemStack currentHoveredJeiItem() {
        Supplier<ItemStack> supplier = hoveredItemSupplier;
        if (supplier == null) {
            return ItemStack.EMPTY;
        }
        try {
            ItemStack stack = supplier.get();
            return stack == null ? ItemStack.EMPTY : stack;
        } catch (Throwable ignored) {
            return ItemStack.EMPTY;
        }
    }

    private static void createMarketFor(ItemStack template) {
        String itemName = template.getHoverName().getString();
        if (!ensureBridge()) {
            sendStatus("StockMarket client bridge is unavailable.", ChatFormatting.RED);
            return;
        }

        Object clientInstances = getClientInstances();
        if (clientInstances == null) {
            sendStatus("StockMarket is not ready yet.", ChatFormatting.RED);
            return;
        }
        if (isUntrustedSlave(clientInstances)) {
            sendStatus("Cannot create markets on an untrusted slave server.", ChatFormatting.RED);
            return;
        }

        Object marketManager = getMarketManager(clientInstances);
        if (marketManager == null) {
            sendStatus("StockMarket market manager is not ready yet.", ChatFormatting.RED);
            return;
        }

        // Fast pre-check: avoid a round trip if the client already knows this market exists.
        if (hasMarket(marketManager, template)) {
            sendStatus("Market already exists for " + itemName + ".", ChatFormatting.GOLD);
            return;
        }

        String dedupKey = dedupKey(template);
        long now = System.currentTimeMillis();
        Long existing = IN_FLIGHT.get(dedupKey);
        if (existing != null && (now - existing) < IN_FLIGHT_TIMEOUT_MS) {
            return;
        }
        IN_FLIGHT.put(dedupKey, now);

        try {
            @SuppressWarnings("unchecked")
            CompletableFuture<Object> idFuture =
                    (CompletableFuture<Object>) getOrRegisterClientSideMethod.invoke(null, template);
            if (idFuture == null) {
                IN_FLIGHT.remove(dedupKey);
                sendStatus("Failed to register item ID for " + itemName + ".", ChatFormatting.RED);
                return;
            }

            idFuture.whenComplete((itemId, idError) -> {
                if (idError != null || itemId == null || !isItemIdValid(itemId)) {
                    IN_FLIGHT.remove(dedupKey);
                    if (idError != null) {
                        LOG.warn("[StockMarketTweaks] Failed to register ItemID for JEI item {}", itemName, idError);
                    }
                    sendStatus("Failed to register item ID for " + itemName + ".", ChatFormatting.RED);
                    return;
                }

                if (hasMarketById(marketManager, itemId)) {
                    IN_FLIGHT.remove(dedupKey);
                    clearTooltipCache();
                    sendStatus("Market already exists for " + itemName + ".", ChatFormatting.GOLD);
                    return;
                }

                try {
                    @SuppressWarnings("unchecked")
                    CompletableFuture<Boolean> createFuture =
                            (CompletableFuture<Boolean>) requestCreateMarketMethod.invoke(marketManager, itemId);
                    if (createFuture == null) {
                        IN_FLIGHT.remove(dedupKey);
                        sendStatus("Failed to request market creation for " + itemName + ".", ChatFormatting.RED);
                        return;
                    }
                    createFuture.whenComplete((created, createError) -> {
                        IN_FLIGHT.remove(dedupKey);
                        clearTooltipCache();
                        if (createError != null) {
                            LOG.warn("[StockMarketTweaks] Market creation failed for {}", itemName, createError);
                            sendStatus("Failed to create market for " + itemName + ".", ChatFormatting.RED);
                        } else if (Boolean.TRUE.equals(created)) {
                            sendStatus("Created market for " + itemName + ".", ChatFormatting.GREEN);
                        } else {
                            sendStatus("Could not create market for " + itemName
                                    + " (already exists or no admin permission).", ChatFormatting.RED);
                        }
                    });
                } catch (Throwable t) {
                    IN_FLIGHT.remove(dedupKey);
                    LOG.warn("[StockMarketTweaks] Could not invoke requestCreateMarket for {}", itemName, t);
                    sendStatus("Failed to create market for " + itemName + ".", ChatFormatting.RED);
                }
            });
        } catch (Throwable t) {
            IN_FLIGHT.remove(dedupKey);
            LOG.warn("[StockMarketTweaks] Could not register ItemID for JEI item {}", itemName, t);
            sendStatus("Failed to create market for " + itemName + ".", ChatFormatting.RED);
        }
    }

    private static boolean hasMarketCached(ItemStack stack) {
        Object clientInstances = getClientInstances();
        Object marketManager = clientInstances == null ? null : getMarketManager(clientInstances);
        if (marketManager == null) {
            return false;
        }
        int marketCount = availableMarketCount(marketManager);
        long now = System.currentTimeMillis();
        if (!tooltipCachedStack.isEmpty()
                && marketCount == tooltipCachedMarketCount
                && (now - tooltipCachedAtMs) < TOOLTIP_CACHE_TTL_MS
                && ItemStack.isSameItemSameComponents(tooltipCachedStack, stack)) {
            return tooltipCachedHasMarket;
        }
        boolean exists = hasMarket(marketManager, stack);
        tooltipCachedStack = stack.copyWithCount(1);
        tooltipCachedMarketCount = marketCount;
        tooltipCachedAtMs = now;
        tooltipCachedHasMarket = exists;
        return exists;
    }

    private static void clearTooltipCache() {
        tooltipCachedStack = ItemStack.EMPTY;
        tooltipCachedMarketCount = -1;
        tooltipCachedAtMs = 0L;
        tooltipCachedHasMarket = false;
    }

    private static boolean hasMarket(Object marketManager, ItemStack stack) {
        if (getItemIdMethod == null) {
            return false;
        }
        try {
            Object itemId = getItemIdMethod.invoke(null, stack);
            if (itemId == null || !isItemIdValid(itemId)) {
                return false;
            }
            return hasMarketById(marketManager, itemId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean hasMarketById(Object marketManager, Object itemId) {
        try {
            if (getMarketMethod != null && getMarketMethod.invoke(marketManager, itemId) != null) {
                return true;
            }
            if (getAvailableMarketsMethod != null) {
                Object list = getAvailableMarketsMethod.invoke(marketManager);
                if (list instanceof List<?> markets) {
                    return markets.contains(itemId);
                }
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return false;
    }

    private static int availableMarketCount(Object marketManager) {
        if (getAvailableMarketsMethod == null) {
            return -1;
        }
        try {
            Object list = getAvailableMarketsMethod.invoke(marketManager);
            return list instanceof List<?> markets ? markets.size() : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static boolean isItemIdValid(Object itemId) {
        try {
            return Boolean.TRUE.equals(itemIdIsValidMethod.invoke(itemId));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isUntrustedSlave(Object clientInstances) {
        if (settingsField == null || isMasterServerMethod == null || isSlaveTrustedMethod == null) {
            return false;
        }
        try {
            Object settings = settingsField.get(clientInstances);
            if (settings == null) {
                return false;
            }
            boolean master = Boolean.TRUE.equals(isMasterServerMethod.invoke(settings));
            boolean trusted = Boolean.TRUE.equals(isSlaveTrustedMethod.invoke(settings));
            return !master && !trusted;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object getClientInstances() {
        try {
            if (getClientInstancesMethod != null) {
                return getClientInstancesMethod.invoke(null);
            }
            if (clientInstancesField != null) {
                return clientInstancesField.get(null);
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return null;
    }

    private static Object getMarketManager(Object clientInstances) {
        try {
            return marketManagerField.get(clientInstances);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String dedupKey(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()) + "#" + stack.getComponentsPatch().hashCode();
    }

    private static void sendStatus(String text, ChatFormatting color) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            LocalPlayer player = mc.player;
            if (player != null) {
                player.displayClientMessage(
                        Component.literal("[StockMarket] ").withStyle(ChatFormatting.GRAY)
                                .append(Component.literal(text).withStyle(color)),
                        false);
            }
        });
    }

    private static boolean ensureBridge() {
        if (bridgeResolved) {
            return bridgeReady;
        }
        synchronized (JeiMarketCreator.class) {
            if (bridgeResolved) {
                return bridgeReady;
            }
            try {
                ClassLoader cl = JeiMarketCreator.class.getClassLoader();
                Class<?> backendClass = Class.forName("net.kroia.stockmarket.StockMarketModBackend", false, cl);
                try {
                    getClientInstancesMethod = backendClass.getMethod("getClientInstances");
                } catch (NoSuchMethodException ignored) {
                    clientInstancesField = backendClass.getDeclaredField("CLIENT_INSTANCES");
                    clientInstancesField.setAccessible(true);
                }

                Class<?> clientInstancesClass = Class.forName(
                        "net.kroia.stockmarket.StockMarketModBackend$ClientInstances", false, cl);
                marketManagerField = clientInstancesClass.getField("MARKET_MANAGER");

                try {
                    settingsField = clientInstancesClass.getField("SETTINGS");
                    Class<?> settingsClass = Class.forName("net.kroia.stockmarket.util.ClientSettings", false, cl);
                    isMasterServerMethod = settingsClass.getMethod("isMasterServer");
                    isSlaveTrustedMethod = settingsClass.getMethod("isSlaveTrusted");
                } catch (Throwable ignored) {
                    // 2.1.x has no slaveTrusted field - treat as normal server
                }

                Class<?> itemIdClass = Class.forName("net.kroia.banksystem.util.ItemID", false, cl);
                getOrRegisterClientSideMethod =
                        itemIdClass.getMethod("getOrRegisterFromItemStackClientSide", ItemStack.class);
                itemIdIsValidMethod = itemIdClass.getMethod("isValid");

                Class<?> clientMarketManagerClass =
                        Class.forName("net.kroia.stockmarket.api.marketmanager.IClientMarketManager", false, cl);
                requestCreateMarketMethod = clientMarketManagerClass.getMethod("requestCreateMarket", itemIdClass);
                getAvailableMarketsMethod = clientMarketManagerClass.getMethod("getAvailableMarkets");
                try {
                    getMarketMethod = clientMarketManagerClass.getMethod("getMarket", itemIdClass);
                } catch (NoSuchMethodException ignored) {
                    // optional fast path
                }

                try {
                    Class<?> itemIdManagerClass = Class.forName("net.kroia.banksystem.util.ItemIDManager", false, cl);
                    getItemIdMethod = itemIdManagerClass.getMethod("getItemID", ItemStack.class);
                } catch (Throwable ignored) {
                    // optional pre-check
                }

                bridgeReady = true;
            } catch (Throwable t) {
                LOG.warn("[StockMarketTweaks] Could not resolve StockMarket client bridge for JEI market creation.", t);
                bridgeReady = false;
            } finally {
                bridgeResolved = true;
            }
            return bridgeReady;
        }
    }
}

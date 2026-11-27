package com.hunter.stockmarkettweaks.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Fast replacement for ModUtilities' {@code ItemSelectionView.SearchFilter} and
 * {@code ItemSelectionView.TagSorter}.
 *
 * <p>The shipped filter, for <b>every item in the creative item list</b> and every keystroke:
 * <ol>
 *   <li>builds and lowercases the hover name,</li>
 *   <li>builds the <b>full tooltip</b> via {@code ClientPlayerUtilities.getItemDisplayText}
 *       ({@code ItemStack.getTooltipLines}) unless the name already matched,</li>
 *   <li>collects the item's tag set and lowercases every tag location.</li>
 * </ol>
 *
 * <p>Similarly, the shipped {@code TagSorter} recomputes both items' tag sets, sorts their tag
 * names, and joins them into a comma-separated string on <b>every single comparison</b> inside
 * {@link List#sort} (O(N log N) stream/set/string allocations whenever an {@code ItemSelectionView}
 * is constructed).
 *
 * <p>This class caches everything that is stable per item/stack, skips the tooltip for plain
 * stacks, and invalidates language- or world-dependent caches automatically on language/level
 * switches.
 */
public final class PickerSearchIndex {

    private static final Map<Item, String> IDS = new ConcurrentHashMap<>();
    private static final Map<Item, String> TAGS = new ConcurrentHashMap<>();
    private static final Map<Item, String> SORT_TAGS = new ConcurrentHashMap<>();
    private static final int MAX_STACK_ENTRIES = 50_000;
    private static final Map<ItemStack, String> NAMES = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ItemStack, String> DISPLAY_LOWER = Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile String lastLanguage;
    private static volatile WeakReference<Object> lastLevel = new WeakReference<>(null);
    private static volatile boolean displayTextResolved;
    private static volatile Method displayTextMethod;

    private PickerSearchIndex() {
    }

    public static boolean matches(ItemStack stack, String query) {
        if (query == null || query.isEmpty()) {
            return true;
        }
        if (stack == null) {
            return false;
        }
        checkInvalidation();

        String needle = query.toLowerCase(Locale.ROOT);

        String name = NAMES.get(stack);
        if (name == null) {
            name = stack.getHoverName().getString().toLowerCase(Locale.ROOT);
            if (NAMES.size() > MAX_STACK_ENTRIES) {
                NAMES.clear();
            }
            NAMES.put(stack, name);
        }
        if (name.contains(needle)) {
            return true;
        }

        String id = IDS.computeIfAbsent(stack.getItem(),
                item -> BuiltInRegistries.ITEM.getKey(item).toString().toLowerCase(Locale.ROOT));
        if (id.contains(needle)) {
            return true;
        }

        // Only stacks with a component patch can have tooltip lines beyond the name (enchanted
        // books, potions, lore, custom data). Plain items skip the expensive tooltip entirely.
        if (!stack.getComponentsPatch().isEmpty()) {
            String displayLower = displayTextLower(stack);
            if (displayLower != null && displayLower.contains(needle)) {
                return true;
            }
        }

        return tags(stack.getItem()).contains(needle);
    }

    /**
     * Drop-in replacement for {@code ItemSelectionView.TagSorter.apply(List)}: produces the exact
     * same ordering (descending sorted comma-joined tag locations, tie-broken by ascending
     * {@link Item#getDescriptionId()}) while caching the tag key once per item instead of
     * rebuilding sets and streams on every comparison.
     */
    public static void sortByTag(List<ItemStack> items) {
        if (items == null || items.size() <= 1) {
            return;
        }
        checkLevelInvalidation();
        items.sort((a, b) -> {
            Item itemA = a.getItem();
            Item itemB = b.getItem();
            if (itemA == itemB) {
                return 0;
            }
            int tagCmp = sortTags(itemA).compareTo(sortTags(itemB));
            if (tagCmp != 0) {
                return -tagCmp;
            }
            return itemA.getDescriptionId().compareTo(itemB.getDescriptionId());
        });
    }

    private static String displayTextLower(ItemStack stack) {
        String cached = DISPLAY_LOWER.get(stack);
        if (cached != null) {
            return cached;
        }
        String raw = displayText(stack);
        if (raw == null) {
            return null;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (DISPLAY_LOWER.size() > MAX_STACK_ENTRIES) {
            DISPLAY_LOWER.clear();
        }
        DISPLAY_LOWER.put(stack, lower);
        return lower;
    }

    private static String displayText(ItemStack stack) {
        String cached = PresetSearchCache.get(stack);
        if (cached != null) {
            return cached;
        }
        Method method = displayTextMethod();
        if (method == null) {
            return null;
        }
        try {
            return (String) method.invoke(null, stack);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method displayTextMethod() {
        if (displayTextResolved) {
            return displayTextMethod;
        }
        displayTextResolved = true;
        try {
            Class<?> type = Class.forName("net.kroia.modutilities.ClientPlayerUtilities", false,
                    PickerSearchIndex.class.getClassLoader());
            displayTextMethod = type.getMethod("getItemDisplayText", ItemStack.class);
        } catch (Throwable ignored) {
            displayTextMethod = null;
        }
        return displayTextMethod;
    }

    private static String tags(Item item) {
        return TAGS.computeIfAbsent(item, PickerSearchIndex::buildTags);
    }

    private static String sortTags(Item item) {
        return SORT_TAGS.computeIfAbsent(item, PickerSearchIndex::buildSortTags);
    }

    private static String buildTags(Item item) {
        try {
            var key = BuiltInRegistries.ITEM.getResourceKey(item);
            if (key.isEmpty()) {
                return "";
            }
            return BuiltInRegistries.ITEM.getHolderOrThrow(key.get()).tags()
                    .map(tag -> tag.location().toString().toLowerCase(Locale.ROOT))
                    .collect(Collectors.joining("\n"));
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String buildSortTags(Item item) {
        try {
            var key = BuiltInRegistries.ITEM.getResourceKey(item);
            if (key.isEmpty()) {
                return "";
            }
            return BuiltInRegistries.ITEM.getHolderOrThrow(key.get()).tags()
                    .map(tag -> tag.location().toString())
                    .distinct()
                    .sorted()
                    .collect(Collectors.joining(","));
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void checkInvalidation() {
        String lang = PresetSearchCache.currentLanguage();
        if (lang != null && !Objects.equals(lang, lastLanguage)) {
            lastLanguage = lang;
            NAMES.clear();
            DISPLAY_LOWER.clear();
        }
        checkLevelInvalidation();
    }

    private static void checkLevelInvalidation() {
        try {
            Object currentLevel = Minecraft.getInstance().level;
            if (currentLevel != null && lastLevel.get() != currentLevel) {
                lastLevel = new WeakReference<>(currentLevel);
                TAGS.clear();
                SORT_TAGS.clear();
            }
        } catch (Throwable ignored) {
            // headless / unit test context
        }
    }
}

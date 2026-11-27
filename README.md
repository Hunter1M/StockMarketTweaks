# Stock Market Tweaks

A small **NeoForge 1.21.1 companion mod** for [StockMarket](https://github.com/KROIA/StockMarket) +
[BankSystem](https://github.com/KROIA/BankSystem) that removes the pathological ItemID work from
the world-load path.

> **Short version:** in large mod packs, StockMarket's "pre-register every market preset" pass
> asks BankSystem to resolve each preset against a list of *every item in the pack*. BankSystem
> answers with a linear scan, and for anything carrying data components (enchanted books, potions,
> tipped arrows, modded component items) it falls back to a second full scan that NBT-serialises
> every registered stack. That is `presets × items × NBT-encode` on the server thread — the
> multi-minute "Loading world" stall. This mod turns the lookup into O(1) and runs the preset
> construction in parallel.

See [DIAGNOSIS.md](DIAGNOSIS.md) for the full code walk-through.

---

## What it changes

| # | Change | Where |
|---|--------|-------|
| 1 | Adds an O(1) identity index over `ItemIDManager`'s registry (plain items keyed by `Item`, component stacks keyed by the same NBT encoding BankSystem's fallback uses). Hits return exactly the ID the linear scan would have returned; misses fall back to BankSystem's cheap component scan before declaring a stack unknown. | Mixin on `ItemIDManager#getItemID` |
| 2 | Replaces StockMarket's sequential `preRegisterPresetItemStacks` with a parallel stack build + **one** bulk registration call. Registration order is preserved, so freshly minted shorts are identical. | Mixin on `StockMarketModBackend#preRegisterPresetItemStacks` |
| 3 | Caches `ServerMarketManager#getAvailableMarketIDs()` (rebuilt only when a market is created/deleted/loaded) — it is read twice per placeholder refresh, per player every 500 ms by the active-order stream, and by several request handlers. | Mixin on `ServerMarketManager` |
| 4 | Returns a shared empty list from `Orderbook#getLimitOrders()` when no limit orders rest, removing an allocation per market from the 500 ms active-order stream and the 2 s placeholder refresh. | Mixin on `Orderbook` |
| 5 | Rotates the TargetPriceBot's 5-tick counter per market, so all markets no longer run their PID step on the same tick (4 CPU spikes/second in a large economy, idle in between). | Mixin on `TargetPriceBot$RuntimeData` |
| 6 | Skips StockMarket's 2-second placeholder refresh when neither TAB nor PlaceholderAPI is installed (it walks every market, builds 5 strings per market and scans every order book for nobody). | Mixin on `StockMarketPlaceholders#init` (2.2.0) |
| 7 | Adds covering indexes for the order-history tabs (`userid_one`/`userid_two`/`accountid` + `time`) and for `MarketPrice(time)`, which the shipped `(itemid, accountid)` / `(marketid, time)` indexes do not serve. | Mixin on `DatabaseManager#executeSqlFile` |
| 8 | Rotates the 2.2.0 depth-memory fade clock per market, so the 1-second virtual-depth recalc no longer lands on the same tick for every market. Auto-no-op on 2.1.x (field does not exist there). | Mixin on `VirtualOrderbook` |
| 9 | Makes the per-viewer market price stream interval configurable; the default halves StockMarket's 100 ms poll to 200 ms. | Mixin on `MarketPriceStream` |
| 10 | Debounces the preset screens' and item picker's search rebuild by 150 ms while typing, while keeping non-search actions (category switch, Select All, item edits) instant. | Client mixin on `PresetEditorTab` / `CreateMarketTab` / `ItemSelectionView` |
| 11 | Caches the tooltip-based search text (`ClientPlayerUtilities.getItemDisplayText`, which builds full item tooltips) per preset stack while a StockMarket screen is open, and replaces the item picker's O(N log N) tag-set sort and tooltip filter with cached equivalents. | Client mixin on `ClientPlayerUtilities` / `ItemSelectionView$SearchFilter` / `ItemSelectionView$TagSorter` |
| 12 | Reuses the Create Markets tab's "already exists" market set for 2 s while the live market list is unchanged (invalidating immediately when markets are created or removed). | Client mixin on `CreateMarketTab` |
| 13 | Lets admins create a market directly from JEI (`Shift + Right-Click` on any hovered item in the ingredient list or bookmarks) without opening StockMarket's search picker, with chat status feedback and a Shift-hover tooltip hint. Optional (no-op without JEI). | Optional `@JeiPlugin` + client screen events |
| 14 | Prints per-phase timings (`DataManager.load`, full StockMarket server setup, preset registration) and live index statistics. | Log + `/stockmarkettweaks` |

Nothing is patched or overwritten in the original jars. Every hook degrades back to the original
code path when a target cannot be resolved, so an update to StockMarket/BankSystem can at worst
disable the tweak (with a warning) — never change game behaviour.

See [OPTIMIZATIONS.md](OPTIMIZATIONS.md) for the rest of the performance findings (active-order
player index, plugin open-market lists, order-book histogram scans, depth-fade staggering,
autosave, join sync) with impact/risk notes.

## Requirements

* Minecraft **1.21.1**, NeoForge **21.1.x**
* StockMarket **1.21.1-2.0.0+** and BankSystem **1.21.1-2.0.0+**
  (verified against both **2.1.1** and **2.2.0** jars)
  — ModUtilities is embedded in BankSystem, so no separate download is needed
* Architectury API (StockMarket requirement)

Fabric is not built here; the mixins target mod classes that are identical on both loaders, so a
Fabric port is mostly a packaging exercise (see *Porting* below).

## Install

1. Build: `gradlew build` (JDK 21). The jar lands in `build/libs/`.
2. Drop it in `mods/` next to StockMarket and BankSystem.
3. Start the game/server once. `config/stockmarkettweaks.json` is created.

Typical log after the fix:

```
[StockMarketTweaks] BankSystem ItemID bridge resolved.
[StockMarketTweaks] StockMarket preset bridge resolved.
[StockMarketTweaks] DataManager.load (markets, plugins, presets, news) took 53.0 ms.
[StockMarketTweaks] Pre-registered 873 preset ItemStacks (872 built, 872 shorts assigned) in 13.1 ms using 8 threads.
[StockMarketTweaks] Preset pre-registration (parallel path) took 13.9 ms.
[StockMarketTweaks] StockMarket server setup finished in 306.0 ms.
[StockMarketTweaks] Server started - ItemID index: active, 1370 plain + 213 component entries, 2276 lookups (100.0% hits), 1 rebuilds, 4 invalidations, 0 scan fallbacks, batchTracking=true, last rebuild 22.4 ms
```

Before the fix, the same pack spends seconds to minutes inside
`preRegisterPresetItemStacks`, because each preset scans the whole ItemID map (twice for component
presets).

## Measured effect

Dev dedicated server, NeoForge 21.1.265, StockMarket 2.1.1, BankSystem 2.1.1,
**872 presets / 1,583 registered ItemIDs** (1,370 plain + 213 component):

| Scenario | StockMarket alone | With tweaks |
|---|---:|---:|
| Steady state (every preset resolves through the component fast path) | 12.5 ms | 13.9 ms |
| Component presets not in the registry yet (first boot, new mods, new enchantments/potions) | **397 ms** | **55 ms** |
| Brand-new world (presets generated, all IDs minted) | ~500 ms | 254 ms |
| Full StockMarket server setup (includes `DataManager.load`) | 553 ms | 306 ms |

Index statistics after a normal boot: `2276 lookups (100.0% hits), 1 rebuild, 0 scan fallbacks`.

These are vanilla-sized numbers. Both of the original cost terms are linear in the number of
registered ItemIDs, and the component fallback is the expensive one:

```
work ≈ P x M x (component compare)  +  C x M x (NBT encode)      // original
work ≈ M x (index build) + P x (query encode) + P x (build)      // tweaked
```

P = presets, C = component-bearing presets (enchanted books, potions, tipped arrows, modded
component items), M = item types in the pack. With M in the 10k–30k range the left column grows
by 7–20x *and* the JVM is still cold during world load, which is how a few hundred milliseconds
turns into the multi-minute "Loading world" stall. The tweaked side stays in the low hundreds of
milliseconds.

> In a small pack in steady state the difference is noise — the mod is not slower there, it just
> has nothing to save. The gap opens exactly where the problem is: large registries and
> component presets that miss the fast path.

## Config

`config/stockmarkettweaks.json`:

```json
{
  "enableFastItemIdIndex": true,
  "safeComponentScanOnMiss": true,
  "enableParallelPresetRegistration": true,
  "presetRegistrationThreads": 0,
  "logStartupTimings": true,
  "maxIndexedItemIds": 200000,
  "cacheMarketIdList": true,
  "emptyOrderBookFastPath": true,
  "placeholderMode": "auto",
  "staggerTargetPriceBot": true,
  "staggerDepthFade": true,
  "priceStreamIntervalMs": 200,
  "searchDebounceMs": 150,
  "cacheSearchDisplayText": true,
  "fastItemPickerSearch": true,
  "cacheExistingMarketsMs": 2000,
  "jeiShiftRightClickCreateMarket": true,
  "createHistoryIndexes": true
}
```

| Key | Meaning |
|-----|---------|
| `enableFastItemIdIndex` | Master switch for the O(1) ItemID index. |
| `safeComponentScanOnMiss` | On an index miss, run BankSystem's cheap component scan once before deciding the stack is unknown. Keep this on unless you are chasing a perf issue. |
| `enableParallelPresetRegistration` | Replace StockMarket's sequential preset pass. |
| `presetRegistrationThreads` | Worker threads for building preset `ItemStack`s. `0` = auto (half the cores, 2–8). |
| `logStartupTimings` | Log phase timings and index stats. |
| `maxIndexedItemIds` | Memory guard. Above this many registered ItemIDs the mod falls back to the original lookup. |
| `cacheMarketIdList` | Cache the market-ID snapshot used by streams/placeholders/requests. |
| `emptyOrderBookFastPath` | Return a shared empty list for markets without resting limit orders. |
| `placeholderMode` | `auto` skips the 2 s placeholder refresh when neither TAB nor PlaceholderAPI is installed; `always` keeps StockMarket's behaviour; `never` disables it. |
| `staggerTargetPriceBot` | Spread the bot's 5-tick PID cadence across ticks instead of spiking every 5th tick. |
| `staggerDepthFade` | Spread the 2.2.0 virtual-depth fade step across the 1-second cycle (no-op on 2.1.x). |
| `priceStreamIntervalMs` | Per-viewer price-stream poll interval. `0` keeps StockMarket's 100 ms; values below 50 are clamped to 50. |
| `searchDebounceMs` | Delay before the preset screens rebuild after a search keystroke. `0` = rebuild on every character. |
| `cacheSearchDisplayText` | Cache tooltip-based search text for preset stacks while a StockMarket screen is open; plain items return their name without building a tooltip. |
| `fastItemPickerSearch` | Replace the "add preset" item picker's filter (which builds a full tooltip per item) with a cached filter. |
| `cacheExistingMarketsMs` | Reuse the Create Markets "already exists" set for this long. `0` = refresh on every rebuild. |
| `jeiShiftRightClickCreateMarket` | Allow `Shift + Right-Click` on a hovered item in JEI (ingredient list or bookmarks) to create a StockMarket immediately. No-op when JEI is not installed. |
| `createHistoryIndexes` | Add covering SQLite indexes for the order-history and market-price time queries (one-time, additive). |

Ingame: `/stockmarkettweaks` (permission level 2) prints the current index statistics.

## Why is this safe?

* The index is built from the **same** `ItemStack` templates BankSystem stores, and keyed with the
  **same** encoding (`ItemStack.CODEC` + `NbtOps`, i.e. what `ItemStackNbt.save` does) its fallback
  uses. A hit is by construction the ID the fallback would have found.
* The lookup normalises the query exactly like BankSystem (`VolatileItemComponents.normalize`,
  count forced to 1) before comparing.
* Any miss is verified with BankSystem's own `isSameItemSameComponents` scan (unless you disable
  `safeComponentScanOnMiss`), so the mod can never report "unknown" for a stack the original would
  have matched.
* Registrations update the index incrementally; load / sync / merge / clear invalidate it.
* All cross-mod calls are reflective. A missing method disables the optimisation instead of
  throwing `NoSuchMethodError`.
* Mixins are declared `required: false` and gated on the target mods being loaded.

## Porting to Fabric

`ItemIdFastIndex`, `PresetRegistrar`, `StartupTimings` and `BankSystemBridge` are loader-neutral
(they only touch Minecraft classes and reflection). Only two things are NeoForge-specific:

* `StockMarketTweaks` (mod entry, `ServerLifecycleHooks` registry access, command registration) —
  replace with a `ModInitializer` + `CommandRegistrationCallback` + a server-lifecycle hook.
* `META-INF/neoforge.mods.toml` → `fabric.mod.json` with `"mixins": ["stockmarkettweaks.mixins.json"]`.

One remapping caveat: Loom remaps the mixin class body but **not** the `method = "..."` selector
strings. The two selectors that embed Minecraft descriptors
(`ItemIDManager#load(Lnet/minecraft/nbt/CompoundTag;)Z` and
`DataManager#load(Lnet/minecraft/server/MinecraftServer;)Z`) must be converted to name-only
selectors (where unique) or carry an intermediary refmap before a Fabric build will inject.
All other selectors reference mod types or plain JDK types and are remap-safe.

## License

MIT

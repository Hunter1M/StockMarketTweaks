# Stock Market Tweaks — CurseForge text

## Short description (summary line)

Removes StockMarket's world-load stall and smooths its runtime cost in large mod packs — without
changing trading behaviour.

## Description

A companion mod for **StockMarket** + **BankSystem** (NeoForge 1.21.1). It fixes the long
"Loading world" freeze caused by StockMarket's market-preset setup, and removes several background
costs that grow with the number of markets in large economies.

No game rules, prices, or trades are changed. Every optimisation falls back to StockMarket's
original code when it cannot apply, and each one can be switched off in
`config/stockmarkettweaks.json`.

**Why it works:** BankSystem resolves an item to its internal ID by scanning every registered item
in the pack, and for enchanted books/potions it re-serialises every item to NBT. StockMarket calls
that lookup for every market preset on every world load. With a few hundred presets and tens of
thousands of items that becomes minutes of server-thread work. This mod replaces it with an O(1)
index and registers the presets in parallel.

## Changelog

### 1.3.2
- **Create markets directly from JEI (`Shift + Right-Click`).** Admins can now `Shift + Right-Click`
  any hovered item in JEI's ingredient list or bookmarks to create a StockMarket immediately without
  using the built-in search picker, while keeping normal Right-Click ("Show Uses") intact. Shows a
  Shift-hover tooltip status (`Create StockMarket` / `Market already exists`) and prints creation
  status to chat so you can create multiple markets in a row. Completely optional (no dependency on
  JEI; toggleable via `jeiShiftRightClickCreateMarket`).
- **Fixed 2.2.0 depth-memory fade staggering (`VirtualOrderbookMixin`).** `fadeDepthMemory()` calls
  `initDepthMemory()` on every tick and relies on its early-return guard once initialised; injecting
  at `RETURN` overwrote `fadeClockSeconds` on every tick and broke fade accumulation. It now injects
  right after `fadeClockSeconds = 0.0` (`PUTFIELD`) so the phase is applied only on initialisation.
- **Added 2.2.0 ItemID sync invalidation hooks (`ItemIDManagerMixin`).** `ItemIdFastIndex` now also
  invalidates on BankSystem 2.2.0's `adoptMasterItem` and `dropShortsMissingFromFullSync` mutators
  (`require = 0` so 2.1.x stays unaffected).
- **Eliminated the item picker sort freeze on screen open.** ModUtilities' `TagSorter` rebuilt two
  tag sets and sorted/joined tag strings on every comparison when opening Management, Create
  Market, or Market Selector screens. It now caches each item's tag key once (identical sort order).
- **Eliminated O(M²) plain-item miss scans on new worlds.** `ItemIdFastIndex` now treats plain-item
  misses as definitive when the index is complete and in sync, turning BankSystem's initial
  `createDefaultItemIDs` pass from O(M²) to O(M).
- **Fixed Create Markets showing newly created markets as still creatable** for up to 2 s — the
  existing-markets cache now checks the live market-ID list and invalidates immediately when markets
  are created or removed.
- **Fixed UI lag on non-search actions & debouncer race.** Category switches, initial loads,
  Select All / Deselect All / Clear, and preset edits now run immediately instead of waiting for the
  150 ms search debounce; fixed a pending-task cancellation race and weak-referenced closed widgets.
- **Hardened `ItemIdFastIndex` and `ServerMarketManager` caching** against concurrent invalidation,
  mid-batch duplicate registration when `safeComponentScanOnMiss=false`, registry-access transitions,
  and torn reads from background threads.
- **Fixed stale client search caches** on language changes and world/server switches, normalised
  queries with `Locale.ROOT`, cached lowercased component tooltips, cleared `StartupTimings` across
  world reloads, and persisted newly added config keys when upgrading `config/stockmarkettweaks.json`.

### 1.3.1
- **Fixed the "Add preset" item picker hang.** Searching the item list rebuilt a full tooltip for
  every item in the game on each keystroke. The picker now uses a cached filter (name, registry id,
  tags, and tooltips only for items that actually carry components) and debounces the search pass.
  This is the multi-minute freeze when adding a preset in large packs.

### 1.3.0
- **Preset search no longer freezes while typing.** The preset and Create Markets screens rebuilt
  their whole item grid on every keystroke and built a full tooltip for each preset as a search
  key. The rebuild is now debounced (150 ms) and the tooltip text is cached per preset while a
  StockMarket screen is open.
- Create Markets also reuses its "already exists" market set for 2 s instead of re-resolving every
  market item on each keystroke.

### 1.2.0
- Spread the 2.2.0 virtual-depth recalculation across ticks instead of running it for every market
  on the same tick (no-op on 2.1.x, which has no depth memory).
- Market price stream now polls 5×/second instead of 10×/second (`priceStreamIntervalMs`,
  default 200; set `0` for the original 100 ms).
- Added a `MarketPrice(time)` database index for the 24 h statistics query.

### 1.1.0
- Cached the market-ID list used by the active-orders stream, placeholders and requests (rebuilt
  only when a market is created/deleted/loaded).
- Markets without resting limit orders now return a shared empty list instead of allocating one
  per read (hit by the 500 ms active-orders stream and the 2 s placeholder refresh).
- Spread the TargetPriceBot's 5-tick PID step across ticks instead of spiking every 5th tick.
- Skipped StockMarket's 2-second placeholder refresh when neither TAB nor PlaceholderAPI is
  installed (it walked every market and every order book for nobody).
- Added covering indexes for the order-history tabs (user/account + time).

### 1.0.0
- **Fixed the long world-load stall:** replaced BankSystem's linear ItemID lookup with an O(1)
  index (plain items by item, component items by the same NBT key BankSystem compares). Verified
  to return exactly the same IDs as the original scan.
- Replaced StockMarket's sequential preset registration with a parallel build + one bulk
  registration call.
- Added startup timings and `/stockmarkettweaks` index statistics.

## Notes for server admins

- Works on existing worlds; no migration.
- Recommended for any pack with more than a few thousand item types.
- Config file: `config/stockmarkettweaks.json` (all options documented in the README).
- If you update StockMarket/BankSystem internals later, the affected tweak simply disables itself
  with a log warning instead of crashing.

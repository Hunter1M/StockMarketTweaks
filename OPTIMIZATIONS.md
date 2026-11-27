# Other performance work in StockMarket (beyond the world-load stall)

Findings from a second pass over the `mc_1.21.1` branch (2.2.0) and the published 2.1.x jars.
Each item lists the code path, why it scales badly, and whether this mod addresses it.

Legend: **✅ shipped in 1.0.0 – 1.3.2** · **⚠️ recommended (not shipped)** — changes behaviour or could not
be verified against the published jars.

---

## ✅ 1. `getAvailableMarketIDs()` rebuilt on every periodic read

`ServerMarketManager#getAvailableMarketIDs()` allocates a new `ArrayList` of **every market** and
walks the map. Callers:

| Caller | Cadence |
|---|---|
| `ActiveOrdersStream#updateOnServer` | once per player, every 500 ms |
| `StockMarketPlaceholders#refreshMaster` | **twice**, every 2 s |
| `ActiveOrdersRequest`, `MarketsRequest` | per request |
| `VillagerTradeManager#recomputeTable` | every price refresh |
| `ServerPluginManager` migration | once |

With 20 players and 5,000 markets that is ~200,000 `ItemID` references copied per second for a
list that only changes when an admin creates/deletes a market.

**Fix:** `ServerMarketManagerMixin` caches an immutable snapshot, invalidates it on
create/delete/consolidate/load, and additionally compares the live map size so a missed hook can
never serve a deleted market forever. Config: `cacheMarketIdList`.

---

## ✅ 2. `Orderbook.getLimitOrders()` allocates for empty books

```java
public List<Order> getLimitOrders() {
    List<Order> orders = new ArrayList<>(buyLimitOrders);
    orders.addAll(sellLimitOrders);
    return orders;
}
```

The active-order stream calls this for **every market of every player every 500 ms**, and the
placeholder refresh calls it for every market every 2 s. In a bot-driven economy most markets have
no resting limit orders at all (bots trade through market orders), so this allocates an empty list
per market per read.

**Fix:** `OrderbookMixin` returns the shared immutable `List.of()` when both queues are empty.
Config: `emptyOrderBookFastPath`.

---

## ✅ 3. TargetPriceBot phase-locks every market

`TargetPriceBot.RuntimeData.tickCounter` starts at `0` for every market and the bot runs one PID
step every 5th tick:

```java
data.tickCounter++;
if (data.tickCounter < 5) return;
data.tickCounter = 0;
```

Every market therefore fires on the **same** tick: with 3,000 markets, four CPU spikes per second
and idle ticks in between. (The same phase-locking exists for the volume-distribution plugin,
which was already fixed upstream with round-robin refresh.)

**Fix:** `TargetPriceBotRuntimeDataMixin` rotates the initial counter 0..4 in subscription order.
The per-market update rate is unchanged; only the phase moves. Config: `staggerTargetPriceBot`.

---

## ✅ 4. Placeholder refresh runs without a consumer

Since 2.2.0, `StockMarketPlaceholders.refreshMaster` runs every 2 s unconditionally:

* iterates every market twice (prices + open-order counts),
* builds **five formatted strings per market** (`price_`, `price__raw`, `change_`, `change__raw`,
  `volume_`, `volume__raw`) and copies the whole map,
* scans every limit-order book to count orders per player,
* rebuilds per-player maps for every online player.

The only consumers are TAB and PlaceholderAPI. A server without either still pays the full cost.

**Fix:** `StockMarketPlaceholdersMixin` skips `init()` when neither mod is loaded
(`placeholderMode=auto`). `always` restores the original behaviour, `never` disables it.

---

## ✅ 5. Order-history queries have no covering index

Shipped schema:

```sql
CREATE INDEX idx_itemid_userid_time ON OrderHistory (itemid, accountid);
```

But the history tabs query by **user** (`userid_one` / `userid_two`) or **account**
(`accountid`), ordered by `time`. Those are table scans that grow with every player trade.

**Fix:** `DatabaseManagerMixin` adds, after StockMarket's own `OrderHistory.sql` runs:

```sql
CREATE INDEX IF NOT EXISTS idx_orderhistory_user1_time   ON OrderHistory (userid_one, time DESC);
CREATE INDEX IF NOT EXISTS idx_orderhistory_user2_time   ON OrderHistory (userid_two, time DESC);
CREATE INDEX IF NOT EXISTS idx_orderhistory_account_time ON OrderHistory (accountid, time DESC);
```

Additive, idempotent, one-time. Config: `createHistoryIndexes`.

---

## ⚠️ 6. `ActiveOrdersStream` scans every market of every player

`networking/stream/ActiveOrdersStream#updateOnServer` (every 500 ms per subscribed player):

```java
for (ItemID marketID : mgr.getAvailableMarketIDs()) {
    IServerMarket market = mgr.getMarket(marketID);
    for (Order order : market.getLimitOrders()) {          // full copy per market
        if (playerUUID.equals(order.getExecutorPlayerUUID())) { ... }
    }
}
```

Cost per player: `markets` lookups + `all limit orders` scans, at 2 Hz. The v1.1.0 cache + empty
fast path remove the allocations, but the scan itself remains.

**Recommended:** maintain a `Map<UUID, Set<Order>>` side index updated from
`Orderbook.putOrder` / `removeOrder` (player orders only, skip bots), with a periodic full rescan
(e.g. every 30 s) as a self-heal. That turns the stream into O(the player's orders). Touches order
lifecycle, so it needs careful testing.

---

## ⚠️ 7. `PluginCache.getOpenInterfaces()` per plugin, twice per tick

`ServerPlugin#update_internal()` and `finalize_internal()` both call
`cache.getOpenInterfaces()`, which allocates a list of all open markets and does a `HashMap`
lookup per market. With P plugins and M open markets that is `2 x P x M` lookups and `2 x P` lists
per tick.

**Recommended:** compute the open set once per tick and share it (all plugins in a manager see the
same market set, but each plugin's cache holds only its subscriptions, so cache per `PluginCache`
keyed by a tick counter), or store the `MarketCache` reference in the `MarketInterface` so the
lookup disappears. Low risk, moderate win on large economies.

---

## ⚠️ 8. Order-book histogram requests scan every order per bucket

`OrderbookVolumeRequest` fills up to `chunkCount` (client asks for **50**) buckets and calls
`market.getRawVolume(p1, p2)` per bucket. Each call scans **all** buy and sell limit orders:

```java
for (Order order : buyLimitOrders)  if (in range) volume += remaining;
for (Order order : sellLimitOrders) if (in range) volume += remaining;
```

`OrderbookVolumeHistogram` re-requests every 21 render frames (~0.35 s at 60 fps), per viewer.

**Recommended:** maintain a price -> remaining-volume aggregate (`TreeMap<Long, Long>` with prefix
sums, invalidated on order add/remove and refreshed per tick for partial fills), or cache the
response for the same `(market, start, end, chunks)` for a few hundred ms. Worth it when several
players watch the same chart.

---

## ✅ 9. Depth-memory fade phase-locks (2.2.0)

`VirtualOrderbook.fadeDepthMemory` accumulates `fadeClockSeconds` from 0 in every market and runs
a full `DepthMemory.fade` step on the same tick for all markets once per second. The code itself
has a TODO for this: *"stagger by item id if many busy markets ever line up in the same tick"*.

**Fix:** `VirtualOrderbookMixin` + `DepthFadeStagger` give every order book a golden-ratio phase
in `[0, 1)`, so the 1 s steps are spread over the 20-tick cycle. The field is accessed reflectively,
so on 2.1.x (no depth memory) the tweak is a silent no-op. Config: `staggerDepthFade`.

---

## ⚠️ 10. Periodic full autosave on the server thread

`DataManager.save` runs every `SAVE_INTERVAL_MINUTES` (default **5**) and serialises **all**
markets, plugins and the news registry to NBT on the server thread before writing. With a large
market set this is a periodic frame-time spike; it grows with the number of markets and resting
orders.

**Recommended:** track a dirty flag per market (or per save unit), skip unchanged markets, and/or
serialize the snapshot on the thread but move compression/writes to a worker with an immutable
payload. An admin can already raise `SAVE_INTERVAL_MINUTES`; a tweak should not change save
semantics silently.

---

## ⚠️ 11. `MarketPriceManager.getWindowStats` cannot use the market index (index shipped, query rewrite pending)

```sql
SELECT m.marketid, SUM(m.traded_volume), (SELECT o.open ... WHERE o.marketid = m.marketid AND o.time >= ? ORDER BY o.time LIMIT 1)
FROM MarketPrice m WHERE m.time >= ?
```

The outer filter is on `time` only, so the shipped `(marketid, time)` index is not used. It runs
on the DB thread every 60 s (placeholder 24h window), so the impact is a background core, not the
server tick.

**Partially shipped:** the `(time)` index was added in 1.2.0
(`idx_marketprice_time`), which covers the outer filter and `MIN(time)`. **Still recommended:** rewrite the
open-price subquery as a `GROUP BY` / window function so it uses the index instead of running per
market.

---

## ✅ 12. Smaller items

* **`MarketPriceStream`** polled at **100 ms** per viewer (`updateInterval = 100`). **Shipped:** the
  interval is configurable and defaults to **200 ms** (5 Hz), which halves the per-viewer work and
  is visually indistinguishable for a price label. Config: `priceStreamIntervalMs` (`0` = 100 ms).
* **`getLimitOrders()` contract** — every non-empty call still copies both queues. An immutable
  snapshot invalidated on `putOrder`/`removeOrder`/`clear`/`load` would make repeated readers O(1),
  but changes the returned list from mutable to immutable (third-party plugins could notice).
  **Not shipped** for that reason.
* **Player join sync (BankSystem)** — `SyncItemIDsPacket` sends every registered stack's NBT to
  each joining client. In a large pack this is the *join* stall (different from the world-load
  stall fixed in 1.0.0). A delta sync or a filter to referenced IDs would help.
* **Plugin budget** — `ServerPluginManager` measures plugin time against a 50 ms budget and shows
  it in the profiler, but does not throttle or defer plugin passes. A real budget needs care so
  price dynamics do not change.

---

## ✅ 13. Preset screen search rebuilds the whole grid on every keystroke (client)

Both preset screens rebuild their entire item grid from the search text on every character:

```java
searchField.setOnTextChanged(s -> rebuildItemGrid());   // CreateMarketTab
searchField.setOnTextChanged(s -> itemGridDirty = true); // PresetEditorTab, rebuilt in render()
```

Each rebuild walks every preset in the category, and the filter's third key is
`ClientPlayerUtilities.getItemDisplayText(stack)`, which calls `ItemStack.getTooltipLines(...)` -
the **full tooltip** (names, enchantments, potion effects, mod lines, translations). With modded
packs that is thousands of tooltip constructions per character typed. `CreateMarketTab` also
re-resolves every existing market's `ItemID` to an `ItemStack` on every rebuild and runs an
`O(presets x markets)` comparison loop.

**Shipped in 1.3.0 (client-only mixins):**

* **Debounce** (`PresetEditorTabMixin`, `CreateMarketTabMixin`): rebuild once, 150 ms after the
  last keystroke, on the client thread; coalesced per tab and skipped if the screen closes.
* **Tooltip search-text cache** (`ClientPlayerUtilitiesMixin`, `PresetSearchCache`): identity-keyed
  cache of `getItemDisplayText` for preset stacks, active only while a StockMarket screen is open,
  so the expensive tooltip construction happens once per preset instead of once per keystroke.
* **Existing-market cache** (`CreateMarketTabMixin`): reuse the resolved market set for 2 s.

Config: `searchDebounceMs`, `cacheSearchDisplayText`, `cacheExistingMarketsMs`.

**Still recommended upstream:** replace the `existingMarketStacks.stream().anyMatch(...)` loop
with a component-keyed set (e.g. `ItemStack.hashItemAndComponents`) so the "already exists" check
is O(presets) instead of O(presets x markets).

---

## ✅ 14. "Add preset" item picker hangs for minutes (client) — 1.3.1

`/stockmarket manage → Presets → Add item` opens `ItemSelectionView` (ModUtilities) with **every
creative item** in the pack. Its search callback runs `updateFilter()` on every keystroke, and for
each item `SearchFilter.apply`:

1. builds and lowercases the hover name,
2. builds the **full tooltip** (`ItemStack.getTooltipLines` via
   `ClientPlayerUtilities.getItemDisplayText`) whenever the name does not match,
3. collects the item's tag set and lowercases every tag location.

With tens of thousands of creative entries, step 2 alone is a multi-minute freeze per search
character. The item *list* is fine; the search filter is the problem.

**Shipped in 1.3.1 (client-only):**

* `ItemSelectionSearchFilterMixin` replaces the filter (inside StockMarket screens only) with
  `PickerSearchIndex`: cached lowercased name per stack, cached registry id per item, cached joined
  tag string per item, and **no tooltip call for plain stacks** (no component patch). Tooltips are
  only built for enchanted books/potions/lore items, and those are cached (already lowercased).
* `ItemSelectionTagSorterMixin` *(1.3.2)* replaces `ItemSelectionView.TagSorter.apply`, which previously
  rebuilt two tag `HashSet`s, streamed, sorted and comma-joined them on **every comparison** inside
  `List.sort` whenever `ManagementScreen`, `CreateMarketScreen` or `MarketSelectorPopup` opened.
  The cached sort produces the exact same ordering while computing each item's tag key once.
* `ItemSelectionViewMixin` debounces `updateFilter` only when the search text changes (same 150 ms
  as the preset grids), so typing no longer triggers a full pass per character while initial loads
  and list updates stay immediate.
* `ClientPlayerUtilitiesMixin` now returns the hover name for plain stacks, which also removes
  tooltip building from the preset-grid search.

Config: `fastItemPickerSearch`, `searchDebounceMs`, `cacheSearchDisplayText`.

Behaviour note: for plain items the search no longer matches generic tooltip lines such as
"Durability" or "Attack Damage"; name, registry id, tags and (for component items) the real
tooltip are still matched. Set `fastItemPickerSearch=false` to restore the original filter.

---

## How to measure on your own server

1. Install the mod with `logStartupTimings=true`.
2. `/stockmarkettweaks` prints the ItemID index statistics.
3. Watch the log for:
   * `Order-history indexes ready (...)`
   * `Placeholder refresh skipped ...` (if no TAB/PlaceholderAPI)
   * `Pre-registered ... in X ms`
4. For per-plugin cost, open **Plugin Management → performance bar** in game; it is built into
   StockMarket and now benefits from the staggered TargetPriceBot cadence.

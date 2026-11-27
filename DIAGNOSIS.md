# Why StockMarket stalls on world load in large mod packs

This is a code-level write-up of the problem, based on
`KROIA/StockMarket@mc_1.21.1` (2.2.0) and `KROIA/BankSystem@mc_1.21.1` (2.2.0).

Everything below happens **synchronously on the server thread while the world is loading**. In
single-player the client is staring at "Loading world"; on a dedicated server, the server is not
ticking yet. That is the visible symptom.

---

## 1. The trigger: StockMarket re-registers every market preset on every world load

`StockMarketModBackend#onBankSystemSetupComplete()` (`common/.../StockMarketModBackend.java`) runs
when BankSystem signals that its data is loaded. Among other work it calls:

```java
loadDataFromFiles(UtilitiesPlatform.getServer());
preRegisterPresetItemStacks();   // <-- here
...
SERVER_INSTANCES.VILLAGER_TRADE_MANAGER.recomputeTable();
```

`preRegisterPresetItemStacks()` does, for **every** preset in every preset category:

```java
for (var category : SERVER_INSTANCES.PRESET_MANAGER.getCategories()) {
    for (MarketPreset preset : category.getPresets()) {
        ItemStack stack = preset.toItemStack();                 // JSON -> components -> ItemStack
        ItemID id = ItemIDManager.registerItemStackServerSide_direct(stack);   // <-- line
        if (id.isValid()) preset.setRegisteredItemIDShort(id.getShort());
    }
}
```

There is no persisted "already registered" cache: `cachedItemStack` and `registeredItemIDShort`
are both `transient` on `MarketPreset`, so the whole pass repeats on **every** server start / world
load.

How many presets? `DefaultPresets.generate()` builds the vanilla catalogue (all coloured variants,
wood sets, tool/armour matrices, potions ×4 item types, one enchanted book per enchantment,
…). That is roughly **~1.2k entries** in a vanilla setup, and more if the pack ships or an admin
created preset files. The exact number is logged by the tweak mod.

### Why this is pack-size dependent

The preset list itself barely grows with mods. What grows is the registry each preset is resolved
**against**.

---

## 2. The amplifier: BankSystem resolves an ItemStack by scanning every registered ItemID

`BankSystem`'s `ItemIDManager#getItemID(ItemStack)`:

```java
public static ItemID getItemID(ItemStack itemStack) {
    ItemStack query = VolatileItemComponents.normalize(itemStack);
    query.setCount(1);

    // (1) cheap component comparison over EVERY registered ID
    for (Map.Entry<ItemID, ItemStack> entry : itemIDMap.entrySet()) {
        if (ItemStack.isSameItemSameComponents(query, entry.getValue())) return entry.getKey();
    }

    // (2) fallback: NBT-serialize the query, then NBT-serialize EVERY registered stack
    RegistryAccess access = UtilitiesPlatform.getRegistryAccessServerSide();
    if (access != null) {
        Tag searchTag = ItemStackNbt.save(query, access);
        for (Map.Entry<ItemID, ItemStack> entry : itemIDMap.entrySet()) {
            Tag existingTag = ItemStackNbt.save(entry.getValue(), access);   // <-- encodes M stacks
            if (searchTag.equals(existingTag)) return entry.getKey();
        }
    }
    return ItemID.INVALID_ID;
}
```

And `itemIDMap` is **every item in the pack**: `ItemIDManager#createDefaultItemIDs()` runs during
world load and registers `Registries.ITEM` wholesale:

```java
access.lookupOrThrow(Registries.ITEM).listElements().forEach(listElement ->
        registerItemStackServerSide_direct(listElement.value().getDefaultInstance()));
```

So `M = number of item types in the pack` (BankSystem's own comments mention ~1300 for vanilla;
large packs are commonly 5k–30k+, GregTech-style packs higher).

### The component-preset trap

Pass (1) is fast but only matches when the component maps are equal. The default-instance
registration has **no** components, so for any preset whose identity is carried in components —
`minecraft:enchanted_book` + `stored_enchantments`, potions/splash/lingering/tipped arrows, and
every modded item captured with components — pass (1) misses on every entry and the code enters
pass (2).

Pass (2) then **NBT-encodes every registered stack** for that one lookup:

```
M encodes per component preset
```

Component presets are a meaningful fraction of the vanilla catalogue alone: one per enchantment
(tens to a few hundred in modded packs, since `DefaultPresets.enchantedBooks` iterates the whole
enchantment registry) plus four potion categories over the whole potion registry.

### The resulting cost

For `P` presets (`C` of them component-bearing) and `M` registered ItemIDs:

```
work ≈ P × M × (cheap compare)  +  C × M × (ItemStack.CODEC encode)
```

The first term is linear-scan overhead; the second is the killer. `ItemStack.CODEC` encoding with
`RegistryOps` is on the order of microseconds per stack even when warm, and the JVM is still cold
during world load (interpreted/JIT-warming code), which makes it substantially worse.

Illustrative numbers:

| Pack | M | C | Rough pass-2 encodes | Effect |
|------|---|---|----------------------|--------|
| Vanilla-ish | ~1.3k | ~200 | ~260k | noticeable but seconds |
| Large pack | ~10k | ~500 | ~5M | tens of seconds |
| Huge pack | ~30k | ~800 | ~24M | minutes |

Plus the first term for *all* presets (`P × M`): at `P=1200, M=30k` that is 36M map iterations with
a component comparison each, even for plain items.

---

## 3. BankSystem's own startup has the same shape

`createDefaultItemIDs()` is itself `M` calls to `registerItemStackServerSide_direct`, each of which
calls `getItemID` first. That is an O(M²) prefix before StockMarket even starts:

```
register item 1   -> 1 compare
register item 2   -> 2 compares
...
register item M   -> M compares
```

At `M = 20k` that is ~200M comparisons (a few seconds to tens of seconds depending on CPU and on
how many registry items carry components). The tweak mod fixes this as a side effect, because both
passes go through the same `getItemID`.

> Note: the mod is a *StockMarket* tweak because that is where the user-visible stall comes from
> (the preset pass is pure StockMarket work), but the underlying lookup is shared with BankSystem.

---

## 4. What is *not* the problem

Verified while investigating, so they can be ruled out:

* **Preset JSON generation** — only runs when the preset directory is empty.
* **`DataManager.load`** — NBT/JSON files are small; the DB opens lazily and price history is queried
  on demand, not loaded wholesale.
* **Villager trade table** — `recomputeTable()` iterates markets, not registry items; the trade
  rewriter runs at interaction time.
* **Plugin runtime** — plugins subscribe per market; world load only constructs per-market caches.
* **Network sync** — `SyncItemIDsPacket` is sent per player join, not during world load.
* **`AsyncPresetManager`** — presets are pulled by the management UI on demand, not pushed at join.

The tweak mod logs `DataManager.load` duration explicitly so the remaining time can be attributed.

> If the symptom is specifically a stall *after* joining a multiplayer server (rather than the
> "Loading world" screen), the likely cost is BankSystem's full ItemID sync packet
> (`SyncItemIDsPacket`, which carries every registered stack's NBT to each joining client). That is
> a different path and is not addressed by this tweak.

---

## 5. The fix implemented here

### 5.1 O(1) identity index (`ItemIdFastIndex` + `ItemIDManagerMixin`)

* Built lazily from `itemIDMap`.
* Plain templates (empty component patch) go into `Map<Item, ItemID>`.
* Component templates go into `Map<Tag, ItemID>` keyed by the same encoding
  (`ItemStack.CODEC.encodeStart(RegistryOps[NbtOps], stack)`) that `ItemStackNbt.save` uses in the
  fallback — the exact bytes BankSystem would compare.
* Query is normalised exactly like BankSystem (`VolatileItemComponents.normalize`, count 1) before
  the lookup.
* Registrations are folded into the index at the RETURN of
  `registerItemStackServerSide_direct(List)`; `load`, `receiveSyncPacket`, `clear` and
  `renormalizeAndMerge` invalidate it.
* A miss is confirmed with BankSystem's own `isSameItemSameComponents` scan, so the shortcut can
  never be *stricter* than vanilla.
* During a registration batch the live map grows faster than the index; misses in that window are
  confirmed by the scan, which keeps duplicate stacks from minting a second ID.
* The live map is read through the private `itemIDMap` field. BankSystem **2.1.x**
  `getItemIDMap()` returns `new ConcurrentHashMap<>(itemIDMap)` (a full copy) — using the getter
  would have made the "fast" path O(M) again.
* Plain stacks (no component patch) are resolved with a single `Map<Item, ItemID>` hit and skip
  normalisation and NBT encoding entirely.

Result: a plain lookup is a hash map hit; a component lookup costs one normalisation + one NBT
encode instead of `M` of them.

### Measured (vanilla-sized dev server)

872 presets, 1,583 ItemIDs (1,370 plain + 213 component):

| Case | Original | Tweak |
|---|---:|---:|
| All presets resolve via the component fast path | 12.5 ms | 13.9 ms |
| Component presets not registered yet | 397 ms | 55 ms |
| Fresh world (presets generated) | ~500 ms | 254 ms |

The steady-state row is the price of correctness: our component lookup pays one NBT encode per
preset (213 x ~60 µs) where the original pays 872 x 1,583 component comparisons. Both are fine at
this size. The moment the fast path misses - first boot, a pack update that adds enchantments or
potions, or any component stack whose holders do not compare equal across a restart - the original
drops into `C x M` NBT encodes, while the tweak still pays one encode per query. That is the
difference between 397 ms and 55 ms above, and it is the term that explodes with M.

The index build itself is the only M-dependent cost in the tweak (~22 ms at 1,583 entries,
dominated by the 213 component templates).

### 5.2 Parallel + batched preset registration (`PresetRegistrar` + `StockMarketBackendMixin`)

`PresetRegistrar` reimplements the original loop without touching StockMarket's classes:

1. Flatten categories/presets (order preserved).
2. Build every preset `ItemStack` on a bounded worker pool (the JSON/component parse is independent
   per preset).
3. Register the non-empty stacks in **one** `registerItemStackServerSide_direct(List)` call.
4. Assign the returned shorts back to the presets.

The mixed list is processed inside BankSystem's single synchronized block, which also removes
per-preset lock churn.

### 5.3 What remains

If the pack has a huge number of *markets* (not presets), `DataManager.load` and the per-market
orderbook construction still take time. Those are StockMarket's own serialization costs and are out
of scope for a lookup tweak; the timing log tells you whether they matter in your pack.

package com.hunter.stockmarkettweaks.mixin.banksystem;

import com.hunter.stockmarkettweaks.ItemIdFastIndex;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Replaces BankSystem's linear {@code getItemID} scan with the O(1) index.
 *
 * <p>{@code remap = false} because the target is mod code, not Minecraft code. The target is
 * referenced by name so this class never links against BankSystem.
 *
 * <h2>Injection contract</h2>
 * <ul>
 *   <li>{@code getItemID}: a hit returns the exact ID the original would return. A definite miss
 *       returns {@code ItemID.INVALID_ID} (the original's own "unknown" value). Anything the
 *       index cannot answer returns {@code null} from the helper, which does not cancel and lets
 *       BankSystem run unchanged.</li>
 *   <li>{@code registerItemStackServerSide_direct(List)}: the index learns every freshly minted
 *       short at RETURN, so the next lookup is a hit without a rebuild.</li>
 *   <li>All other entry points that mutate the map invalidate the index.</li>
 * </ul>
 */
@Mixin(targets = "net.kroia.banksystem.util.ItemIDManager", remap = false)
public abstract class ItemIDManagerMixin {

    @Inject(method = "getItemID", at = @At("HEAD"), cancellable = true, remap = false)
    private static void stockmarkettweaks$fastLookup(ItemStack stack, CallbackInfoReturnable<Object> cir) {
        Object result = ItemIdFastIndex.lookup(stack);
        if (result == ItemIdFastIndex.MISS) {
            cir.setReturnValue(com.hunter.stockmarkettweaks.BankSystemBridge.invalidId());
        } else if (result != null) {
            cir.setReturnValue(result);
        }
    }

    @Inject(method = "registerItemStackServerSide_direct(Ljava/util/List;)Ljava/util/List;",
            at = @At("HEAD"), remap = false)
    private static void stockmarkettweaks$beginRegistration(List<ItemStack> stacks, CallbackInfoReturnable<List<?>> cir) {
        ItemIdFastIndex.beginBatch();
    }

    @Inject(method = "registerItemStackServerSide_direct(Ljava/util/List;)Ljava/util/List;",
            at = @At("RETURN"), remap = false)
    private static void stockmarkettweaks$endRegistration(List<ItemStack> stacks, CallbackInfoReturnable<List<?>> cir) {
        try {
            ItemIdFastIndex.onRegistered(stacks, cir.getReturnValue());
        } finally {
            ItemIdFastIndex.endBatch();
        }
    }

    @Inject(method = "clear()V", at = @At("TAIL"), remap = false)
    private static void stockmarkettweaks$clear(CallbackInfo ci) {
        ItemIdFastIndex.invalidate();
    }

    @Inject(method = "load(Lnet/minecraft/nbt/CompoundTag;)Z", at = @At("RETURN"), remap = false)
    private static void stockmarkettweaks$load(CallbackInfoReturnable<Boolean> cir) {
        ItemIdFastIndex.invalidate();
    }

    @Inject(method = "receiveSyncPacket(Lnet/kroia/banksystem/networking/general/SyncItemIDsPacket;Z)V",
            at = @At("RETURN"), remap = false)
    private static void stockmarkettweaks$receiveSync(CallbackInfo ci) {
        ItemIdFastIndex.invalidate();
    }

    @Inject(method = "renormalizeAndMerge()V", at = @At("RETURN"), remap = false)
    private static void stockmarkettweaks$renormalize(CallbackInfo ci) {
        ItemIdFastIndex.invalidate();
    }

    @Inject(method = "renormalizeAndMerge(Ljava/util/Collection;)V", at = @At("RETURN"), remap = false)
    private static void stockmarkettweaks$renormalizeComponentIds(CallbackInfo ci) {
        ItemIdFastIndex.invalidate();
    }

    /**
     * 2.2.0: slave/master sync can adopt or overwrite an ItemID mapping directly via
     * {@code adoptMasterItem}; invalidate the index whenever it mutates {@code itemIDMap}.
     */
    @Inject(method = "adoptMasterItem(Lnet/kroia/banksystem/util/ItemID;Lnet/minecraft/world/item/ItemStack;)Z",
            at = @At("RETURN"), require = 0, remap = false)
    private static void stockmarkettweaks$adoptMasterItem(CallbackInfoReturnable<Boolean> cir) {
        if (Boolean.TRUE.equals(cir.getReturnValue())) {
            ItemIdFastIndex.invalidate();
        }
    }

    /**
     * 2.2.0: full syncs can drop stale shorts from {@code itemIDMap}; invalidate if any were removed.
     */
    @Inject(method = "dropShortsMissingFromFullSync(Lnet/kroia/banksystem/networking/general/SyncItemIDsPacket;)I",
            at = @At("RETURN"), require = 0, remap = false)
    private static void stockmarkettweaks$dropShortsMissingFromFullSync(CallbackInfoReturnable<Integer> cir) {
        if (cir.getReturnValueI() > 0) {
            ItemIdFastIndex.invalidate();
        }
    }
}

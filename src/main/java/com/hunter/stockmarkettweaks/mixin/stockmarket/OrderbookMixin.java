package com.hunter.stockmarkettweaks.mixin.stockmarket;

import com.hunter.stockmarkettweaks.TweaksConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.PriorityQueue;

/**
 * Empty-book fast path for {@code Orderbook.getLimitOrders()}.
 *
 * <p>The original always allocates a new list and copies both priority queues, even when no limit
 * order exists. That method is hit for <b>every market</b> by the per-player active-order stream
 * and by the placeholder refresh. In a large economy most markets carry no resting limit orders
 * (the bots trade through market orders), so returning a shared immutable empty list removes the
 * allocation from the hot path without changing any observable behaviour.
 */
@Mixin(targets = "net.kroia.stockmarket.stockmarket.market.core.Orderbook", remap = false)
public abstract class OrderbookMixin {

    @Final
    @Shadow
    private PriorityQueue<Object> buyLimitOrders;

    @Final
    @Shadow
    private PriorityQueue<Object> sellLimitOrders;

    @Inject(method = "getLimitOrders", at = @At("HEAD"), cancellable = true, remap = false)
    private void stockmarkettweaks$emptyFastPath(CallbackInfoReturnable<List<Object>> cir) {
        if (!TweaksConfig.get().emptyOrderBookFastPath) {
            return;
        }
        if (buyLimitOrders.isEmpty() && sellLimitOrders.isEmpty()) {
            cir.setReturnValue(List.of());
        }
    }
}

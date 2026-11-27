package com.hunter.stockmarkettweaks.mixin.stockmarket;

import com.hunter.stockmarkettweaks.StartupTimings;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Diagnostic only: times StockMarket's NBT/JSON world-load phase so admins can see where the
 * remaining loading time goes.
 */
@Mixin(targets = "net.kroia.stockmarket.data.DataManager", remap = false)
public abstract class DataManagerMixin {

    @Inject(method = "load(Lnet/minecraft/server/MinecraftServer;)Z", at = @At("HEAD"), remap = false)
    private static void stockmarkettweaks$dataLoadStart(MinecraftServer server, CallbackInfoReturnable<Boolean> cir) {
        StartupTimings.dataLoadStart();
    }

    @Inject(method = "load(Lnet/minecraft/server/MinecraftServer;)Z", at = @At("RETURN"), remap = false)
    private static void stockmarkettweaks$dataLoadEnd(MinecraftServer server, CallbackInfoReturnable<Boolean> cir) {
        StartupTimings.dataLoadEnd();
    }
}

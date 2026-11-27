package com.hunter.stockmarkettweaks;

import com.hunter.stockmarkettweaks.client.ClientHooks;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * StockMarket Tweaks - a companion mod that removes the pathological ItemID lookups from
 * StockMarket's world-load path.
 *
 * <p>It does not patch or replace StockMarket: every hook is a Mixin that either speeds up a
 * lookup or replaces a sequential loop with a parallel one, and every hook degrades back to the
 * original code when its target cannot be resolved.
 */
@Mod(StockMarketTweaks.MOD_ID)
public final class StockMarketTweaks {

    public static final String MOD_ID = "stockmarkettweaks";
    private static final Logger LOG = LoggerFactory.getLogger("StockMarketTweaks");

    public StockMarketTweaks(IEventBus modBus) {
        TweaksConfig.load();

        boolean bankBridge = BankSystemBridge.init();
        boolean presetBridge = PresetRegistrar.init();
        ItemIdFastIndex.setAccessSupplier(StockMarketTweaks::serverRegistryAccess);

        NeoForge.EVENT_BUS.addListener(StockMarketTweaks::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(StockMarketTweaks::onServerStarted);
        if (FMLEnvironment.dist.isClient()) {
            ClientHooks.init();
        }

        LOG.info("[StockMarketTweaks] Loaded (stockmarket {}, banksystem {}). Bridges: itemIDs={}, presets={}",
                modVersion("stockmarket"), modVersion("banksystem"), bankBridge, presetBridge);
    }

    private static String modVersion(String modId) {
        return ModList.get().getModContainerById(modId)
                .map(container -> container.getModInfo().getVersion().toString())
                .orElse("not installed");
    }

    /** Server-side registry access, read live so restarts/world reloads are handled. */
    private static HolderLookup.Provider serverRegistryAccess() {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        return server == null ? null : server.registryAccess();
    }

    private static void onServerStarted(ServerStartedEvent event) {
        ItemIdFastIndex.logStats("Server started");
    }

    private static void onRegisterCommands(RegisterCommandsEvent event) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("stockmarkettweaks")
                .requires(source -> source.hasPermission(2))
                .executes(context -> {
                    context.getSource().sendSuccess(
                            () -> Component.literal("[StockMarketTweaks] " + ItemIdFastIndex.statsLine()),
                            false);
                    return 1;
                });
        event.getDispatcher().register(root);
    }
}

package com.hunter.stockmarkettweaks.client;

/**
 * Client-only entrypoint invoked only when {@code FMLEnvironment.dist.isClient()} is true,
 * keeping client event and GUI classes out of the dedicated server classloader.
 */
public final class ClientHooks {

    private ClientHooks() {
    }

    public static void init() {
        JeiMarketCreator.register();
    }
}

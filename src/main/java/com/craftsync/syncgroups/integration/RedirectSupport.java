package com.craftsync.syncgroups.integration;

import net.fabricmc.loader.api.FabricLoader;

import java.util.Map;

/** Only enable hooks on versions whose storage lookups we have checked. */
public final class RedirectSupport {
    private static final Map<String, String> VERIFIED = Map.of(
            "bobby", "5.2.16+mc26.3",
            "xaerominimap", "26.6.2",
            "xaeroworldmap", "1.47.2",
            "litematica", "0.29.1",
            "malilib", "0.30.2",
            "voxy", "0.2.21-beta",
            "distanthorizons", "3.4.1");

    private RedirectSupport() {}

    public static boolean available(String modId) {
        return verified(modId) && (!"litematica".equals(modId) || verified("malilib"));
    }

    private static boolean verified(String modId) {
        return FabricLoader.getInstance().getModContainer(modId).map(mod ->
                mod.getMetadata().getVersion().getFriendlyString().equals(VERIFIED.get(modId))).orElse(false);
    }
}
